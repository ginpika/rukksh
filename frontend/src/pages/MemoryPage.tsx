import { useEffect, useMemo, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import {
  listMaPeers, listProjects, listSessions, memoryItems, memoryShared,
  type MemoryShare, type Project, type SessionItem,
} from '../api/client'
import { galaxyWork, memoryTopology } from '../api/memoryObservation'
import { AppIcon } from '../components/AppIcon'
import { Select } from '../components/Select'
import { useDashboardWindow } from './dashboard/dashboardContext'
import MemoryGalaxy from './memory/MemoryGalaxy'
import MemoryInspector from './memory/MemoryInspector'
import { errorText, ownerNames, time } from './memory/model'
import {
  buildGalaxy, filterGalaxy, noFilters, types, workStates, type Entry, type Filters,
  type Galaxy, type GalaxyData, type GalaxyNode, type Kind,
} from './memory/galaxyModel'
import './memory/memory.css'
import './memory/memoryGalaxy.css'

const PAGE_SIZE = 20
const empty: GalaxyData = { items: [], peers: [], work: [], topology: { nodes: [], edges: [] }, now: 0 }
const dateLabel = new Intl.DateTimeFormat('zh-CN', { month: 'numeric', day: 'numeric' })
type Details = { shares?: MemoryShare[]; projects?: Project[]; sessions?: SessionItem[] }
const entityHref = (id: string) => '#/graph?entity=' + encodeURIComponent(id)
const nameOf = (n: GalaxyNode) => 'state' in n ? types[n.kind] : n.kind === 'agent' ? '智能体' : n.kind === 'task' ? '任务' : '会话'

function Preview({ node, galaxy, choose, inspect }: {
  node: GalaxyNode; galaxy: Galaxy; choose: (n: GalaxyNode | null) => void; inspect: (id: number) => void
}) {
  const neighbors = galaxy.links.flatMap((l, i) => {
    const forward = l.from === node.id
    if (!forward && l.to !== node.id) return []
    const id = forward ? l.to : l.from
    const other = galaxy.lookup.get(id) ?? galaxy.hubs.get(id)
    if (!other || other.kind === 'agent' && node.kind === 'agent') return []
    return [{ other, label: (forward ? '→ ' : '← ') + l.label, key: i }]
  })
  return <div className="mg-preview scrollbar-slim">
    <header><i data-kind={node.kind} />{nameOf(node)}
      <button aria-label="关闭记忆预览" onClick={() => choose(null)}><AppIcon name="close" /></button>
    </header>
    <h3>{node.title}</h3>
    {'state' in node && <small>{[node.subtitle, node.state, node.due && '即将到期'].filter(Boolean).join(' · ')}</small>}
    {'item' in node && <>
      <p>{node.item.body}</p>
      <small>记住于 {time(node.date)}</small>
      <button className="mg-action" onClick={() => inspect(node.item.id)}>查看详情<AppIcon name="arrow-right" size={14} /></button>
    </>}
    {node.kind === 'short' && <>
      <p>{node.work.body}</p>
      <dl>{[
        ['工作项', '#' + node.work.id], ['会话', node.work.sessionId], ['任务', node.work.taskId],
        ['项目', node.work.projectId], ['创建', time(node.date)], ['更新', time(node.work.updatedAt)],
        ['到期', time(node.work.expiresAt)],
      ].map(([key, value]) => value != null && <div key={key}><dt>{key}</dt><dd>{value}</dd></div>)}</dl>
      <a className="mg-action" href={'#/memory/ops?tab=working&session=' + encodeURIComponent(node.work.sessionId ?? '')}>管理工作集<AppIcon name="arrow-right" size={14} /></a>
    </>}
    {node.kind === 'entity' && <>
      <p>{node.entity.namespace}</p>
      <small>创建于 {time(node.date)}</small>
      <a className="mg-action" href={entityHref(node.entity.id)}>在知识图谱中打开<AppIcon name="arrow-right" size={14} /></a>
    </>}
    {neighbors.length > 0 && <section><h4>关联节点 · {neighbors.length}</h4>
      {neighbors.map(({ other, label, key }) => <button key={key} onClick={() => choose(other)} title={other.title}>
        <i data-kind={other.kind} /><span>{other.title}</span><small>{label}</small>
      </button>)}</section>}
  </div>
}

export default function MemoryPage() {
  const [data, setData] = useState(empty)
  const [details, setDetails] = useState<Details>({})
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [tick, setTick] = useState(0)
  const [filters, setFilters] = useState(noFilters)
  const [page, setPage] = useState(1)
  const [selectedId, setSelectedId] = useState<number | null>(null)
  const dashboard = useDashboardWindow()
  const entity = new URLSearchParams(dashboard?.activeHref.split('?')[1]).get('entity')
  const [previewId, setPreviewId] = useState(entity ? 'e:' + entity : '')
  const [hover, setHover] = useState<string | null>(null)
  const [wide, setWide] = useState(false)
  const list = useRef<HTMLDivElement>(null)
  const index = useRef<HTMLElement>(null)
  const help = useRef<HTMLDetailsElement>(null)
  const selected = data.items.find(item => item.id === selectedId)
  const hasSelection = selected != null
  const refresh = () => { setLoading(true); setTick(value => value + 1) }

  useEffect(() => {
    const reset = () => {
      setData(empty); setDetails({}); setSelectedId(null); setPreviewId(''); setHover(null)
      setFilters(noFilters); setPage(1); setError(''); refresh()
    }
    window.addEventListener('rukksh:memory-reset', reset)
    return () => window.removeEventListener('rukksh:memory-reset', reset)
  }, [])

  useEffect(() => {
    const controller = new AbortController()
    const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(20000)])
    const titles = ['会话与长期记忆', '短期记忆', '知识图谱', '智能体']
    Promise.allSettled([
      memoryItems(undefined, signal), galaxyWork(signal), memoryTopology(signal).then(graph => {
        if (!Array.isArray(graph?.nodes) || !Array.isArray(graph?.edges)) throw new Error('未取得图谱数据，请检查后端版本')
        return graph
      }), listMaPeers(signal),
    ]).then(results => {
      if (controller.signal.aborted) return
      const [items, work, topology, peers] = results
      setError(results.flatMap((r, i) => r.status === 'rejected' ? [titles[i] + '读取失败 · ' + errorText(r.reason)] : []).join(' / '))
      setData({
        items: items.status === 'fulfilled' ? items.value : [],
        work: work.status === 'fulfilled' ? work.value : [],
        topology: topology.status === 'fulfilled' ? topology.value : empty.topology,
        peers: peers.status === 'fulfilled' ? peers.value : [],
        now: Date.now(),
      })
      setLoading(false)
    })
    return () => controller.abort()
  }, [tick])

  useEffect(() => {
    if (!hasSelection) return
    let live = true
    Promise.allSettled([memoryShared(), listProjects(), listSessions()]).then(([shares, projects, sessions]) => {
      if (live) setDetails({
        shares: shares.status === 'fulfilled' ? shares.value : undefined,
        projects: projects.status === 'fulfilled' ? projects.value : undefined,
        sessions: sessions.status === 'fulfilled' ? sessions.value : undefined,
      })
    })
    return () => { live = false }
  }, [hasSelection, tick])

  const galaxy = useMemo(() => buildGalaxy(data), [data])
  const { graph, visible, dueCount, counts } = useMemo(() => filterGalaxy(galaxy, filters), [galaxy, filters])
  const preview = galaxy.lookup.get(previewId) ?? galaxy.hubs.get(previewId)
  useEffect(() => {
    if (preview) index.current?.scrollIntoView({ block: 'nearest', inline: 'nearest' })
  }, [preview])
  const pages = Math.max(1, Math.ceil(visible.length / PAGE_SIZE))
  const current = Math.min(page, pages)
  const filtering = Object.values(filters).some(Boolean)
  const kinds = Object.keys(types) as Kind[]
  const workStatus = [...new Set([...Object.values(workStates), ...galaxy.entries.filter(n => n.kind === 'short').map(n => n.state)])]
  const changePage = (n: number) => { setPage(n); setHover(null); list.current?.scrollTo(0, 0) }
  function change(patch: Partial<Filters>) {
    setFilters(old => ({ ...old, ...patch })); setPreviewId(''); changePage(1)
  }
  function choose(node: GalaxyNode | null) {
    setHover(null)
    if (node?.kind === 'agent') {
      change({ agent: node.ref === filters.agent ? '' : node.ref })
      return
    }
    if (node && !graph.nodes.includes(node)) change(noFilters)
    setPreviewId(node?.id ?? '')
    if (node) setWide(false)
  }
  const rowMeta = (n: Entry) => {
    if (n.kind === 'entity') return n.subtitle
    if (n.kind === 'short') return n.subtitle + ' · ' + n.state
    const owner = galaxy.names.get(n.item.agentId ?? '') ?? ownerNames[n.item.owner ?? ''] ?? '未绑定 Agent'
    return types[n.kind] + ' · ' + owner
  }

  useEffect(() => {
    if (hasSelection) return
    const escape = (event: KeyboardEvent) => {
      if (event.key !== 'Escape' || event.isComposing || event.defaultPrevented) return
      if (help.current?.open) {
        event.preventDefault()
        help.current.open = false
        return
      }
      if (!previewId && !wide) return
      event.preventDefault()
      if (previewId) setPreviewId('')
      else setWide(false)
    }
    document.addEventListener('keydown', escape)
    return () => document.removeEventListener('keydown', escape)
  }, [previewId, hasSelection, wide])

  return <main className="mem-galaxy-page">
    <header className="memory-heading">
      <div><h2>记忆星云</h2>
        <small>{data.now ? `${galaxy.agents.size} 个星系 · ${galaxy.itemCount} 条有效记忆 · 近 7 天新增 ${galaxy.recent} 条` : loading ? '正在读取记忆…' : '记忆暂不可用'}</small>
      </div>
      <nav>
        <button onClick={refresh} disabled={loading} aria-label="刷新星云" title="刷新星云"><AppIcon name={loading ? 'loading' : 'refresh'} /></button>
        <a href="#/memory/profile"><AppIcon name="table" />用户画像</a>
        <a href="#/graph"><AppIcon name="graph" />知识图谱</a>
        <a href="#/memory/ops" className="mg-action"><AppIcon name="analyze" />运行时观察</a>
      </nav>
    </header>
    {error && <div className="mg-error" role="alert"><span className="scrollbar-slim">{error}</span><button disabled={loading} onClick={refresh}>重试</button></div>}
    <section className="mg-bar" aria-label="星云筛选">
      <label className="mg-search"><AppIcon name="search" /><input type="search" aria-label="搜索记忆" placeholder="搜索记忆或实体" value={filters.query} onChange={e => change({ query: e.target.value })} />
        {filters.query && <button aria-label="清除搜索" onClick={() => change({ query: '' })}><AppIcon name="close" size={14} /></button>}
      </label>
      <Select
        label="筛选 Agent"
        size="xs"
        variant="subtle"
        className="mg-bar-select"
        searchable={galaxy.agents.size > 6}
        searchPlaceholder="搜索智能体…"
        value={filters.agent}
        onChange={agent => change({ agent })}
        options={[
          { value: '', label: '全部智能体' },
          ...[...galaxy.agents].map(id => ({ value: id, label: galaxy.names.get(id) ?? id })),
        ]}
      />
      <Select
        label="短期记忆状态"
        size="xs"
        variant="subtle"
        className="mg-bar-select"
        value={filters.state}
        onChange={state => change({ state, kind: state ? 'short' : '', due: false })}
        options={[
          { value: '', label: '短期状态' },
          ...workStatus.map(s => ({ value: s, label: s })),
        ]}
      />
      <button aria-pressed={filters.due} onClick={() => change({ due: !filters.due, state: '' })}><AppIcon name="clock" size={14} />7 天内到期 {dueCount}</button>
    </section>
    <div className={'mg-layout' + (wide ? ' is-wide' : '')}>
      <section className="mg-map" aria-label="星云图" onPointerDown={e => {
        if (help.current && !help.current.contains(e.target as Node)) help.current.open = false
      }}>
        <details ref={help} className="mg-help">
          <summary aria-label="如何阅读星云" title="如何阅读星云"><AppIcon name="about" size={15} /></summary>
          <div>
            <strong>阅读星云</strong>
            <p>短期记忆包含近期输入和工作项。会话记忆限来源会话或任务。长期记忆可在授权范围内跨会话使用。</p>
            <p>实线连接知识关系和记忆来源，虚线表示归属同一智能体、会话或任务。</p>
            <p>近期输入最多保留 3 条，最长 24 小时。空心蓝点是历史工作项，不计入有效记忆。橙色外圈表示 7 天内到期。</p>
            <p>点击节点查看关联，点击智能体筛选。拖动旋转，滚轮或双指缩放，放大后拖动平移。</p>
          </div>
        </details>
        <div className="mg-legend" role="group" aria-label="节点类型">
          {kinds.map(kind => <button key={kind} aria-pressed={filters.kind === kind}
            onClick={() => change({ kind: filters.kind === kind ? '' : kind, state: '', due: false })}>
            <i data-kind={kind} />{types[kind]}<b>{counts[kind]}</b>
          </button>)}
        </div>
        {graph.nodes.length ? <MemoryGalaxy graph={graph} active={hover ?? preview?.id ?? null} onPick={choose} />
          : <div className="mg-empty" role="status"><AppIcon name={loading ? 'loading' : 'search'} size={22} />
            {loading ? '正在读取星云…' : filtering ? '没有匹配的节点' : error ? '暂时无法绘制星云' : '还没有记忆或知识实体'}
            {!loading && (filtering ? <button onClick={() => change(noFilters)}>清除筛选</button> : <a href="#/memory/ops?tab=items">添加记忆</a>)}
          </div>}
        <footer>
          <span>{graph.nodes.length} 节点 · {graph.links.length} 连线</span>
          <button onClick={() => { setWide(v => !v); setPreviewId('') }} title={wide ? '显示索引' : '展开星云'} aria-label={wide ? '显示索引' : '展开星云'}>
            <AppIcon name={wide ? 'exit-fullscreen' : 'fullscreen'} size={15} /></button>
        </footer>
      </section>
      {!wide && <aside ref={index} className="mg-index" aria-label="条目索引" aria-busy={loading}>
        {preview ? <Preview key={preview.id} node={preview} galaxy={galaxy} choose={choose} inspect={setSelectedId} /> : <>
          <header>条目索引<span>{visible.length}</span>{filtering && <button onClick={() => change(noFilters)}>清除筛选</button>}</header>
          <div ref={list} className="mg-list scrollbar-slim">
            {visible.slice((current - 1) * PAGE_SIZE, current * PAGE_SIZE).map(n =>
              <div className="mg-row" key={n.id}>
              <button className="mem-galaxy-result" data-kind={n.kind}
                onPointerEnter={() => setHover(n.id)} onPointerLeave={() => setHover(null)}
                onFocus={() => setHover(n.id)} onBlur={() => setHover(null)}
                onClick={() => 'item' in n ? setSelectedId(n.item.id) : choose(n)}>
                <i data-kind={n.kind} /><div>
                  <strong title={n.title}>{n.title}</strong>
                  {'item' in n && n.item.title && <p>{n.item.body}</p>}
                  <div><span>{rowMeta(n)}</span>{'item' in n && n.item.pinned && <b>已固定</b>}{n.due && <em>即将到期</em>}
                    <time title={time(n.date)}>{n.date ? dateLabel.format(n.date) : ''}</time></div>
                </div>
              </button>
              {'item' in n && <button className="mg-locate" aria-label={'查看关联 · ' + n.title} title="查看关联" onClick={() => choose(n)}><AppIcon name="graph" size={14} /></button>}
              </div>)}
            {!visible.length && <p>{loading ? '读取中…' : filtering ? '没有匹配的条目' : '暂无条目'}</p>}
          </div>
          {pages > 1 && <nav aria-label="记忆分页">
            <span>第 {current} / {pages} 页</span>
            <button disabled={current === 1} onClick={() => changePage(current - 1)} aria-label="上一页"><AppIcon name="chevron-left" /></button>
            <button disabled={current === pages} onClick={() => changePage(current + 1)} aria-label="下一页"><AppIcon name="chevron-right" /></button>
          </nav>}
        </>}
      </aside>}
    </div>
    {selected && createPortal(<div className="mem-observatory rukksh-surface mem-detail-overlay"
      onClick={event => { if (event.target === event.currentTarget) setSelectedId(null) }}>
      <MemoryInspector key={selected.id} item={selected} shares={details.shares ?? []} sharesAvailable={details.shares != null}
        showDiagnostics={false} agentNames={galaxy.names}
        projectNames={new Map(details.projects?.map(p => [p.id, p.name]))}
        sessionNames={new Map(details.sessions?.map(s => [s.id, s.title || s.id]))}
        changed={refresh} close={() => setSelectedId(null)} />
    </div>, document.body)}
  </main>
}
