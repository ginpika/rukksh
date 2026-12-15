import { useCallback, useEffect, useMemo, useRef, useState, type FormEvent } from 'react'
import {
  graphAnchors,
  graphCreateEntity,
  graphCreateRelation,
  graphEntities,
  graphNeighbors,
  graphUpdateEntityProps,
  graphUpdateRelationProps,
  loginUrlOf,
  type GraphEdge,
  type GraphNode,
  type Prop,
  type SearchGraph,
} from '../api/client'
import { AppIcon } from '../components/AppIcon'
import { Select } from '../components/Select'
import { edgeKey, type GraphSel } from '../components/graphRendering'
import { useDashboardRoute } from './dashboard/dashboardContext'
import CreateEntityModal from './graph/CreateEntityModal'
import GraphInspector from './graph/GraphInspector'
import KnowledgeGraphCanvas from './graph/KnowledgeGraphCanvas'
import {
  buildTypePalette,
  filterKnowledgeGraph,
  graphErrorText,
  NO_GRAPH_FILTERS,
  normalizeType,
  relationsOfNode,
  type ColorScheme,
  type GraphFilters,
} from './graph/graphModel'
import './graph/knowledgeGraph.css'

const PAGE_SIZE = 20

function redirectIf401(err: unknown): boolean {
  const loginUrl = loginUrlOf(err)
  if (loginUrl) {
    window.location.assign(loginUrl)
    return true
  }
  return false
}

function readColorScheme(): ColorScheme {
  return document.documentElement.getAttribute('data-scheme') === 'dark' ? 'dark' : 'light'
}

export default function Graph() {
  const { params } = useDashboardRoute()
  const focusId = params.get('entity')?.trim() || ''

  const [scheme, setScheme] = useState<ColorScheme>(readColorScheme)
  const [viewMode, setViewMode] = useState<'center' | 'anchors'>('center')
  const [center, setCenter] = useState<GraphNode | null>(null)
  const [nodes, setNodes] = useState<GraphNode[]>([])
  const [edges, setEdges] = useState<GraphEdge[]>([])
  const [hubs, setHubs] = useState<GraphNode[]>([])
  const [depth, setDepth] = useState(2)
  const [busy, setBusy] = useState(true)
  const [error, setError] = useState('')
  const [fitNext, setFitNext] = useState(true)

  const [filters, setFilters] = useState<GraphFilters>(NO_GRAPH_FILTERS)
  const [sel, setSel] = useState<GraphSel | null>(null)
  const [hoverNodeId, setHoverNodeId] = useState<string | null>(null)
  const [indexTab, setIndexTab] = useState<'nodes' | 'edges'>('nodes')
  const [page, setPage] = useState(1)
  const [wide, setWide] = useState(false)
  const [physics, setPhysics] = useState(
    () => !window.matchMedia('(prefers-reduced-motion: reduce)').matches,
  )

  const [query, setQuery] = useState('')
  const [suggestionsState, setSuggestionsState] = useState<{ forQuery: string; list: GraphNode[] } | null>(null)
  const [sugOpen, setSugOpen] = useState(false)
  const [createOpen, setCreateOpen] = useState(false)
  const [relFormNodeId, setRelFormNodeId] = useState<string | null>(null)

  const listRef = useRef<HTMLDivElement>(null)
  const indexRef = useRef<HTMLElement>(null)
  const helpRef = useRef<HTMLDetailsElement>(null)
  const searchWrapRef = useRef<HTMLDivElement>(null)
  const requestSeqRef = useRef(0)

  // Keep entity type color palette synced with light/dark theme switches.
  useEffect(() => {
    const sync = () => setScheme(readColorScheme())
    sync()
    const observer = new MutationObserver(sync)
    observer.observe(document.documentElement, {
      attributes: true,
      attributeFilter: ['data-scheme'],
    })
    return () => observer.disconnect()
  }, [])

  const loadGraph = useCallback(async (
    entity: GraphNode,
    hops: number,
    options: { selectCenter?: boolean } = {},
  ) => {
    const seq = ++requestSeqRef.current
    setBusy(true)
    setError('')
    setFitNext(true)
    setViewMode('center')
    try {
      const g: SearchGraph = await graphNeighbors(entity.id, hops)
      if (seq !== requestSeqRef.current) return
      const resolvedCenter = g.nodes.find(n => n.id === entity.id) ?? entity
      setCenter(resolvedCenter)
      setNodes(g.nodes)
      setEdges(g.edges)
      setFilters(NO_GRAPH_FILTERS)
      setPage(1)
      setHoverNodeId(null)
      if (options.selectCenter) {
        setSel({ kind: 'node', id: entity.id })
        setWide(false)
      } else {
        setSel(null)
      }
    } catch (e: unknown) {
      if (seq !== requestSeqRef.current) return
      if (!redirectIf401(e)) {
        setError(`图谱加载失败 · ${graphErrorText(e)}`)
      }
    } finally {
      if (seq === requestSeqRef.current) setBusy(false)
    }
  }, [])

  const showAnchors = useCallback(async () => {
    const seq = ++requestSeqRef.current
    setBusy(true)
    setError('')
    setFitNext(true)
    setViewMode('anchors')
    try {
      const g: SearchGraph = await graphAnchors()
      if (seq !== requestSeqRef.current) return
      setCenter(g.nodes[0] ?? null)
      setNodes(g.nodes)
      setEdges(g.edges)
      setFilters(NO_GRAPH_FILTERS)
      setSel(null)
      setHoverNodeId(null)
      setPage(1)
    } catch (e: unknown) {
      if (seq !== requestSeqRef.current) return
      if (!redirectIf401(e)) {
        setError(`锚点加载失败 · ${graphErrorText(e)}`)
      }
    } finally {
      if (seq === requestSeqRef.current) setBusy(false)
    }
  }, [])

  // Initial load & deep link (?entity=...) handling.
  useEffect(() => {
    let alive = true
    graphEntities('')
      .then(hs => {
        if (!alive) return
        setHubs(hs)
        if (focusId) {
          const found = hs.find(h => h.id === focusId)
          setDepth(1)
          void loadGraph(found ?? { id: focusId, name: focusId, type: '' }, 1, { selectCenter: true })
          return
        }
        if (hs.length > 0) {
          setDepth(2)
          void loadGraph(hs[0], 2, { selectCenter: false })
        } else {
          setCenter(null)
          setNodes([])
          setEdges([])
          setSel(null)
          setBusy(false)
        }
      })
      .catch((e: unknown) => {
        if (!alive) return
        setBusy(false)
        if (!redirectIf401(e)) {
          setError(`图谱加载失败 · ${e instanceof Error ? e.message : String(e)}`)
        }
      })
    return () => {
      alive = false
    }
  }, [focusId, loadGraph])

  // Debounced entity search across the full knowledge graph.
  const trimmedQuery = query.trim()
  useEffect(() => {
    if (!trimmedQuery) return
    let alive = true
    const timer = window.setTimeout(() => {
      graphEntities(trimmedQuery)
        .then(list => {
          if (!alive) return
          setSuggestionsState({ forQuery: trimmedQuery, list })
          setSugOpen(true)
        })
        .catch(() => {
          if (alive) setSuggestionsState({ forQuery: trimmedQuery, list: [] })
        })
    }, 180)
    return () => {
      alive = false
      window.clearTimeout(timer)
    }
  }, [trimmedQuery])

  const suggestions =
    trimmedQuery && suggestionsState?.forQuery === trimmedQuery ? suggestionsState.list : null

  // Close search popover when clicking outside.
  useEffect(() => {
    if (!sugOpen) return
    const onPointerDown = (event: PointerEvent) => {
      if (searchWrapRef.current && !searchWrapRef.current.contains(event.target as Node)) {
        setSugOpen(false)
      }
    }
    document.addEventListener('pointerdown', onPointerDown)
    return () => document.removeEventListener('pointerdown', onPointerDown)
  }, [sugOpen])

  const chooseCenter = useCallback((entity: GraphNode) => {
    setSugOpen(false)
    setQuery('')
    void loadGraph(entity, depth, { selectCenter: true })
  }, [depth, loadGraph])

  const expandFrom = useCallback(async (id: string) => {
    if (busy) return
    setBusy(true)
    setError('')
    setFitNext(false)
    try {
      const g = await graphNeighbors(id, 1)
      setNodes(prev => {
        const map = new Map(prev.map(n => [n.id, n]))
        for (const n of g.nodes) map.set(n.id, n)
        return [...map.values()]
      })
      setEdges(prev => {
        const map = new Map(prev.map(e => [edgeKey(e), e]))
        for (const e of g.edges) map.set(edgeKey(e), e)
        return [...map.values()]
      })
      setSel({ kind: 'node', id })
      setWide(false)
    } catch (e: unknown) {
      if (!redirectIf401(e)) {
        setError(`图谱展开失败 · ${graphErrorText(e)}`)
      }
    } finally {
      setBusy(false)
    }
  }, [busy])

  const refresh = useCallback(() => {
    if (viewMode === 'anchors') {
      void showAnchors()
      return
    }
    if (center) {
      void loadGraph(center, depth, { selectCenter: sel?.kind === 'node' && sel.id === center.id })
      return
    }
    setBusy(true)
    setError('')
    graphEntities('')
      .then(hs => {
        setHubs(hs)
        if (hs.length > 0) void loadGraph(hs[0], depth, { selectCenter: false })
        else setBusy(false)
      })
      .catch((e: unknown) => {
        setBusy(false)
        if (!redirectIf401(e)) {
          setError(`图谱刷新失败 · ${graphErrorText(e)}`)
        }
      })
  }, [viewMode, center, depth, sel, showAnchors, loadGraph])

  const handleDepthChange = (nextDepth: number) => {
    setDepth(nextDepth)
    if (viewMode === 'center' && center) {
      void loadGraph(center, nextDepth, { selectCenter: sel !== null })
    }
  }

  const handleCreateEntity = async (name: string, type: string) => {
    try {
      const created = await graphCreateEntity(name, type)
      setHubs(prev => (prev.some(h => h.id === created.id) ? prev : [created, ...prev]))
      await loadGraph(created, depth, { selectCenter: true })
    } catch (e: unknown) {
      if (redirectIf401(e)) return
      throw e
    }
  }

  const handleCreateRelation = async (subjectId: string, targetName: string, predicate: string) => {
    try {
      await graphCreateRelation(subjectId, targetName, predicate)
      await expandFrom(subjectId)
    } catch (e: unknown) {
      if (redirectIf401(e)) return
      throw e
    }
  }

  const saveNodeProps = async (id: string, next: Prop[]): Promise<Prop[]> => {
    const clean = await graphUpdateEntityProps(id, next)
    setNodes(prev => prev.map(n => (n.id === id ? { ...n, props: clean } : n)))
    return clean
  }

  const saveEdgeProps = async (id: string, next: Prop[]): Promise<Prop[]> => {
    const clean = await graphUpdateRelationProps(id, next)
    setEdges(prev => prev.map(e => (e.id === id ? { ...e, props: clean } : e)))
    return clean
  }

  const derived = useMemo(
    () => filterKnowledgeGraph(nodes, edges, filters, center?.id ?? null),
    [nodes, edges, filters, center],
  )

  const typeColors = useMemo(
    () => buildTypePalette([...nodes.map(n => n.type), ...(suggestions ?? []).map(s => s.type)], scheme),
    [nodes, suggestions, scheme],
  )

  const filtering = Boolean(filters.type || filters.predicate)

  const updateFilters = (patch: Partial<GraphFilters>) => {
    setFilters(prev => ({ ...prev, ...patch }))
    setPage(1)
    setHoverNodeId(null)
    listRef.current?.scrollTo(0, 0)
  }

  const clearFilters = () => {
    setFilters(NO_GRAPH_FILTERS)
    setPage(1)
    setHoverNodeId(null)
  }

  const selectItem = useCallback((next: GraphSel | null) => {
    setHoverNodeId(null)
    setSel(next)
    if (next) setWide(false)
  }, [])

  const selectedNode = sel?.kind === 'node' ? (derived.byId.get(sel.id) ?? null) : null
  const selectedEdge = sel?.kind === 'edge' ? (derived.edgeByKey.get(sel.key) ?? null) : null
  const relFormOpen = selectedNode !== null && relFormNodeId === selectedNode.id
  const setRelFormOpen = useCallback(
    (open: boolean) => setRelFormNodeId(open && selectedNode ? selectedNode.id : null),
    [selectedNode],
  )
  const selectedRelations = useMemo(
    () => (selectedNode ? relationsOfNode(selectedNode.id, derived.visibleEdges, derived.byId) : []),
    [selectedNode, derived.visibleEdges, derived.byId],
  )

  // Scroll inspector into view on narrow stacked layouts when selecting a node/edge.
  useEffect(() => {
    if (selectedNode || selectedEdge) {
      indexRef.current?.scrollIntoView({ block: 'nearest', inline: 'nearest' })
    }
  }, [selectedNode, selectedEdge])

  // Escape cascade aligned with MemoryPage so InternalWindow stays open until local overlays close.
  useEffect(() => {
    if (createOpen) return
    const onEscape = (event: KeyboardEvent) => {
      if (event.key !== 'Escape' || event.isComposing || event.defaultPrevented) return
      if (sugOpen) {
        event.preventDefault()
        setSugOpen(false)
        return
      }
      if (helpRef.current?.open) {
        event.preventDefault()
        helpRef.current.open = false
        return
      }
      if (relFormOpen) {
        event.preventDefault()
        setRelFormNodeId(null)
        return
      }
      if (sel) {
        event.preventDefault()
        setSel(null)
        return
      }
      if (wide) {
        event.preventDefault()
        setWide(false)
      }
    }
    document.addEventListener('keydown', onEscape)
    return () => document.removeEventListener('keydown', onEscape)
  }, [createOpen, sugOpen, relFormOpen, sel, wide])

  // Merge local matches with backend suggestions so searching already-loaded entities feels instant.
  const mergedSuggestions = useMemo(() => {
    const trimmed = query.trim().toLowerCase()
    if (!trimmed) return []
    const local = nodes.filter(
      n => n.name.toLowerCase().includes(trimmed) || normalizeType(n.type).toLowerCase().includes(trimmed),
    )
    const map = new Map<string, GraphNode>()
    for (const item of local) map.set(item.id, item)
    for (const item of suggestions ?? []) map.set(item.id, item)
    return [...map.values()]
  }, [query, nodes, suggestions])

  const submitSearch = (ev: FormEvent) => {
    ev.preventDefault()
    if (mergedSuggestions.length > 0) {
      chooseCenter(mergedSuggestions[0])
    } else {
      setSugOpen(false)
    }
  }

  const activeListLength = indexTab === 'nodes' ? derived.sortedNodes.length : derived.sortedEdges.length
  const totalPages = Math.max(1, Math.ceil(activeListLength / PAGE_SIZE))
  const currentPage = Math.min(page, totalPages)

  const changePage = (nextPage: number) => {
    setPage(nextPage)
    setHoverNodeId(null)
    listRef.current?.scrollTo(0, 0)
  }

  const subtitle = busy && nodes.length === 0
    ? '正在读取知识图谱…'
    : viewMode === 'anchors'
      ? `全部锚点 · ${nodes.length} 个实体 · ${edges.length} 条关系`
      : center
        ? `中心：${center.name} · ${nodes.length} 个实体 · ${edges.length} 条关系 · ${derived.typeStats.length} 类`
        : `${nodes.length} 个实体 · ${edges.length} 条关系`

  const visibleIdSet = useMemo(() => new Set(nodes.map(n => n.id)), [nodes])

  return (
    <main className="kg-page">
      <header className="kg-heading">
        <div>
          <h2>知识图谱</h2>
          <small>{subtitle}</small>
        </div>
        <nav>
          <button
            type="button"
            onClick={refresh}
            disabled={busy}
            aria-label="刷新图谱"
            title="刷新图谱"
          >
            <AppIcon name={busy ? 'loading' : 'refresh'} />
          </button>
          <button
            type="button"
            onClick={() => void showAnchors()}
            disabled={busy}
            aria-pressed={viewMode === 'anchors'}
            title="在画布中渲染系统中全部锚点及关系"
          >
            <AppIcon name="center" />
            全部锚点
          </button>
          <a href="#/memory">
            <AppIcon name="memory" />
            记忆星云
          </a>
          <button type="button" className="kg-action" onClick={() => setCreateOpen(true)}>
            <AppIcon name="plus" />
            新增实体
          </button>
        </nav>
      </header>

      {error && (
        <div className="kg-error" role="alert">
          <span className="scrollbar-slim">{error}</span>
          <button type="button" disabled={busy} onClick={refresh}>
            重试
          </button>
        </div>
      )}

      <section className="kg-bar" aria-label="图谱筛选与检索">
        <div ref={searchWrapRef} className="kg-search-wrap">
          <form onSubmit={submitSearch} className="kg-search-box">
            <AppIcon name="search" size={15} />
            <input
              type="search"
              aria-label="搜索实体"
              placeholder="搜索实体或切换图谱中心"
              value={query}
              onFocus={() => {
                if (query.trim()) setSugOpen(true)
              }}
              onChange={e => {
                setQuery(e.target.value)
                setSugOpen(Boolean(e.target.value.trim()))
              }}
            />
            {query && (
              <button
                type="button"
                className="kg-search-clear"
                aria-label="清除搜索"
                onClick={() => {
                  setQuery('')
                  setSugOpen(false)
                }}
              >
                <AppIcon name="close" size={14} />
              </button>
            )}
          </form>

          {sugOpen && query.trim() && (
            <div className="kg-search-pop scrollbar-slim" role="listbox" aria-label="实体搜索结果">
              {mergedSuggestions.length === 0 ? (
                <p>{suggestions === null ? '搜索中…' : '没有匹配的实体'}</p>
              ) : (
                mergedSuggestions.map(item => {
                  const tp = normalizeType(item.type)
                  const inView = visibleIdSet.has(item.id)
                  return (
                    <button
                      key={item.id}
                      type="button"
                      role="option"
                      aria-selected={center?.id === item.id}
                      className="kg-search-item"
                      onMouseDown={e => e.preventDefault()}
                      onClick={() => chooseCenter(item)}
                    >
                      <i style={{ background: typeColors.get(tp) ?? 'var(--kg-entity)' }} />
                      <strong>{item.name}</strong>
                      <small>{inView ? `${tp} · 当前视图` : tp}</small>
                    </button>
                  )
                })
              )}
            </div>
          )}
        </div>

        <Select
          label="筛选关系谓词"
          size="xs"
          variant="subtle"
          className="kg-bar-select"
          searchable={derived.predicateStats.length > 8}
          searchPlaceholder="搜索关系…"
          value={filters.predicate}
          onChange={predicate => updateFilters({ predicate })}
          options={[
            { value: '', label: '全部关系' },
            ...derived.predicateStats.map(({ predicate, count }) => ({
              value: predicate,
              label: `${predicate} (${count})`,
            })),
          ]}
        />

        <Select
          label="展开跳数"
          size="xs"
          variant="subtle"
          className="kg-bar-select kg-bar-select--depth"
          value={String(depth)}
          disabled={busy || viewMode === 'anchors'}
          onChange={value => handleDepthChange(Number(value))}
          options={[
            { value: '1', label: '1 跳邻域' },
            { value: '2', label: '2 跳邻域' },
          ]}
        />

        <button
          type="button"
          aria-pressed={physics}
          onClick={() => setPhysics(v => !v)}
          title="开启后节点受力弹性排布，关闭则冻结当前坐标"
        >
          <AppIcon name="sparkles" size={14} />
          物理布局
        </button>
      </section>

      <div className={`kg-layout${wide ? ' is-wide' : ''}`}>
        <section
          className="kg-map"
          aria-label="知识图谱画布"
          onPointerDown={e => {
            if (helpRef.current && !helpRef.current.contains(e.target as Node)) {
              helpRef.current.open = false
            }
          }}
        >
          <details ref={helpRef} className="kg-help">
            <summary aria-label="如何阅读图谱" title="如何阅读图谱">
              <AppIcon name="about" size={15} />
            </summary>
            <div>
              <strong>阅读知识图谱</strong>
              <p>实线箭头表示实体间的有向关系，不同颜色区分实体类型，外圈标记当前中心实体，空心环标记锚点。</p>
              <p>点击节点或连线查看并编辑属性，双击节点可向外增量展开一层邻域。</p>
              <p>拖动节点调整布局，拖动空白处平移，滚轮或双指缩放。</p>
            </div>
          </details>

          {derived.typeStats.length > 0 && (
            <div className="kg-legend" role="group" aria-label="实体类型筛选">
              {derived.typeStats.map(({ type, count }) => (
                <button
                  key={type}
                  type="button"
                  aria-pressed={filters.type === type}
                  onClick={() => updateFilters({ type: filters.type === type ? '' : type })}
                >
                  <i style={{ background: typeColors.get(type) ?? 'var(--kg-entity)' }} />
                  {type}
                  <b>{count}</b>
                </button>
              ))}
            </div>
          )}

          {derived.visibleNodes.length > 0 ? (
            <KnowledgeGraphCanvas
              nodes={derived.visibleNodes}
              edges={derived.visibleEdges}
              centerId={center?.id ?? null}
              selected={sel}
              hoveredNodeId={hoverNodeId}
              typeColors={typeColors}
              physics={physics}
              fitOnUpdate={fitNext}
              onTogglePhysics={() => setPhysics(v => !v)}
              onSelect={selectItem}
              onExpand={id => void expandFrom(id)}
            />
          ) : (
            <div className="kg-empty" role="status">
              <AppIcon name={busy ? 'loading' : filtering ? 'search' : 'graph'} size={22} />
              <span>
                {busy
                  ? '正在读取知识图谱…'
                  : filtering
                    ? '没有匹配的实体或关系'
                    : viewMode === 'anchors'
                      ? '系统中暂无锚点实体'
                      : error
                        ? '暂时无法绘制知识图谱'
                        : '知识库还没有实体'}
              </span>
              {!busy && (
                <div className="kg-empty-actions">
                  {filtering ? (
                    <button type="button" onClick={clearFilters}>
                      清除筛选
                    </button>
                  ) : error ? (
                    <button type="button" onClick={refresh}>
                      重新加载
                    </button>
                  ) : viewMode === 'anchors' && hubs.length > 0 ? (
                    <button type="button" onClick={() => chooseCenter(hubs[0])}>
                      返回中心图谱
                    </button>
                  ) : (
                    <>
                      <button type="button" onClick={() => setCreateOpen(true)}>
                        <AppIcon name="plus" size={14} />
                        新增实体
                      </button>
                      <a href="#/analyze">文档分析</a>
                    </>
                  )}
                </div>
              )}
              {!busy && !filtering && !error && hubs.length > 0 && nodes.length === 0 && viewMode !== 'anchors' && (
                <div className="kg-empty-hubs">
                  {hubs.map(h => (
                    <button key={h.id} type="button" onClick={() => chooseCenter(h)}>
                      {h.name}
                    </button>
                  ))}
                </div>
              )}
            </div>
          )}

          <footer>
            <span>
              {busy
                ? '同步中…'
                : `${derived.visibleNodes.length} 节点 · ${derived.visibleEdges.length} 关系`}
            </span>
            <button
              type="button"
              onClick={() => {
                setWide(v => !v)
                setSel(null)
              }}
              title={wide ? '显示索引' : '展开图谱'}
              aria-label={wide ? '显示索引' : '展开图谱'}
            >
              <AppIcon name={wide ? 'exit-fullscreen' : 'fullscreen'} size={15} />
            </button>
          </footer>
        </section>

        {!wide && (
          <aside ref={indexRef} className="kg-index" aria-label="图谱索引与详情" aria-busy={busy}>
            {selectedNode || selectedEdge ? (
              <GraphInspector
                node={selectedNode}
                edge={selectedEdge}
                centerId={center?.id ?? null}
                degree={selectedNode ? (derived.degreeOf.get(selectedNode.id) ?? 0) : 0}
                relations={selectedRelations}
                byId={derived.byId}
                typeColors={typeColors}
                busy={busy}
                relFormOpen={relFormOpen}
                onToggleRelForm={setRelFormOpen}
                onClose={() => setSel(null)}
                onSelect={selectItem}
                onHoverNode={setHoverNodeId}
                onChooseCenter={chooseCenter}
                onExpand={id => void expandFrom(id)}
                onCreateRelation={handleCreateRelation}
                onSaveNodeProps={saveNodeProps}
                onSaveEdgeProps={saveEdgeProps}
              />
            ) : (
              <>
                <header>
                  {derived.sortedEdges.length > 0 ? (
                    <div className="kg-index-tabs" role="group" aria-label="索引视图切换">
                      <button
                        type="button"
                        aria-pressed={indexTab === 'nodes'}
                        onClick={() => {
                          setIndexTab('nodes')
                          setPage(1)
                        }}
                      >
                        实体索引 <b>{derived.sortedNodes.length}</b>
                      </button>
                      <button
                        type="button"
                        aria-pressed={indexTab === 'edges'}
                        onClick={() => {
                          setIndexTab('edges')
                          setPage(1)
                        }}
                      >
                        关系 <b>{derived.sortedEdges.length}</b>
                      </button>
                    </div>
                  ) : (
                    <span className="kg-index-title">
                      实体索引<b>{derived.sortedNodes.length}</b>
                    </span>
                  )}
                  {filtering && (
                    <button type="button" onClick={clearFilters}>
                      清除筛选
                    </button>
                  )}
                </header>

                <div ref={listRef} className="kg-list scrollbar-slim">
                  {indexTab === 'nodes' ? (
                    derived.sortedNodes.length > 0 ? (
                      derived.sortedNodes
                        .slice((currentPage - 1) * PAGE_SIZE, currentPage * PAGE_SIZE)
                        .map(node => {
                          const tp = normalizeType(node.type)
                          const deg = derived.degreeOf.get(node.id) ?? 0
                          const isCenter = node.id === center?.id
                          return (
                            <div className="kg-row" key={node.id}>
                              <button
                                type="button"
                                className="kg-result"
                                onPointerEnter={() => setHoverNodeId(node.id)}
                                onPointerLeave={() => setHoverNodeId(null)}
                                onFocus={() => setHoverNodeId(node.id)}
                                onBlur={() => setHoverNodeId(null)}
                                onClick={() => selectItem({ kind: 'node', id: node.id })}
                              >
                                <i style={{ background: typeColors.get(tp) ?? 'var(--kg-entity)' }} />
                                <div>
                                  <strong title={node.name}>{node.name}</strong>
                                  <div>
                                    <span>{tp}</span>
                                    {isCenter && <b>中心</b>}
                                    <time>{deg} 条关系</time>
                                  </div>
                                </div>
                              </button>
                              <button
                                type="button"
                                className="kg-locate"
                                aria-label={`以此为中心 · ${node.name}`}
                                title="以此为中心"
                                onClick={() => chooseCenter(node)}
                              >
                                <AppIcon name="center" size={14} />
                              </button>
                            </div>
                          )
                        })
                    ) : (
                      <p>{busy ? '读取中…' : filtering ? '没有匹配的实体' : '暂无实体'}</p>
                    )
                  ) : derived.sortedEdges.length > 0 ? (
                    derived.sortedEdges
                      .slice((currentPage - 1) * PAGE_SIZE, currentPage * PAGE_SIZE)
                      .map(edge => {
                        const key = edgeKey(edge)
                        const fromName = derived.byId.get(edge.from)?.name ?? edge.from
                        const toName = derived.byId.get(edge.to)?.name ?? edge.to
                        return (
                          <div className="kg-row" key={key}>
                            <button
                              type="button"
                              className="kg-result"
                              onPointerEnter={() => setHoverNodeId(edge.from)}
                              onPointerLeave={() => setHoverNodeId(null)}
                              onFocus={() => setHoverNodeId(edge.from)}
                              onBlur={() => setHoverNodeId(null)}
                              onClick={() => selectItem({ kind: 'edge', key })}
                            >
                              <i className="is-relation" />
                              <div>
                                <strong title={edge.predicate}>{edge.predicate}</strong>
                                <div>
                                  <span>{`${fromName} → ${toName}`}</span>
                                </div>
                              </div>
                            </button>
                          </div>
                        )
                      })
                  ) : (
                    <p>{busy ? '读取中…' : '暂无关系'}</p>
                  )}
                </div>

                {totalPages > 1 && (
                  <nav aria-label="图谱分页">
                    <span>
                      第 {currentPage} / {totalPages} 页
                    </span>
                    <button
                      type="button"
                      disabled={currentPage === 1}
                      onClick={() => changePage(currentPage - 1)}
                      aria-label="上一页"
                    >
                      <AppIcon name="chevron-left" />
                    </button>
                    <button
                      type="button"
                      disabled={currentPage === totalPages}
                      onClick={() => changePage(currentPage + 1)}
                      aria-label="下一页"
                    >
                      <AppIcon name="chevron-right" />
                    </button>
                  </nav>
                )}
              </>
            )}
          </aside>
        )}
      </div>

      <CreateEntityModal
        open={createOpen}
        suggestedTypes={derived.typeStats.map(t => t.type)}
        onClose={() => setCreateOpen(false)}
        onCreate={handleCreateEntity}
      />
    </main>
  )
}
