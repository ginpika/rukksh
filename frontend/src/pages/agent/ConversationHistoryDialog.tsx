import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { ChevronDown, Pin, X } from 'lucide-react'
import type { SessionItem } from '../../api/client'
import { conversationHistory, type HistoryHit, type HistoryState } from '../../api/conversationHistory'
import { Switch } from '../../components/Switch'
import { Select } from '../../components/Select'
import type { ConfirmChatAction } from './useChatConfirmation'
import './sessionPanel.css'
import './conversationHistory.css'

type Props = {
  session?: SessionItem
  sessions: SessionItem[]
  initialQuery: string
  confirmAction: ConfirmChatAction
  onClose: () => void
  onOpen: (source: string, message: number) => void
  scopeName: (session: SessionItem) => string
}

const timestamp = (value: number) => new Date(value).toLocaleString('zh-CN', { hour12: false })
const title = (item: SessionItem) => item.title || '未命名对话'

export default function ConversationHistoryDialog({ session, sessions, initialQuery, confirmAction, onClose, onOpen, scopeName }: Props) {
  const dialog = useRef<HTMLDialogElement>(null)
  const backdropPress = useRef(false)
  const api = useMemo(() => conversationHistory(session), [session])
  const [data, setData] = useState<HistoryState>()
  const [query, setQuery] = useState(initialQuery)
  const [results, setResults] = useState<HistoryHit[]>()
  const [cursor, setCursor] = useState<number | null>(null)
  const [preview, setPreview] = useState<{ id: number; messages: HistoryHit[] }>()
  const [sourceId, setSourceId] = useState('')
  const [permissionsOpen, setPermissionsOpen] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [revision, setRevision] = useState(0)
  const pins = data?.visits.filter(hit => hit.pinned) ?? []
  const recent = data?.visits.filter(hit => !hit.pinned) ?? []
  const sources = sessions.filter(item => session && item.id !== session.id && !item.memoryOff && !item.generating &&
    ((item.agentId || 'builtin') !== (session.agentId || 'builtin') || (item.projectId ?? null) !== (session.projectId ?? null)))
  const source = sources.find(s => s.id === sourceId)
  const available = !!session && data?.available && data.enabled && data.included
  const showPermissions = permissionsOpen || !available
  useLayoutEffect(() => {
    const node = dialog.current!
    node.showModal()
    return () => node.close()
  }, [])
  useEffect(() => {
    const ctl = new AbortController()
    void api.state(ctl.signal).then(state => {
      if (ctl.signal.aborted) return
      setData(state)
      if (!state.available) { setPreview(undefined); setResults(undefined) }
    }).catch(() => { if (!ctl.signal.aborted) setError('无法读取设置，请重试。') })
    return () => ctl.abort()
  }, [api, revision])

  async function run(action: () => Promise<void>) {
    if (busy) return
    setBusy(true)
    setError('')
    try { await action() } catch {
      setError('操作未完成。请核对会话是否可用，或重新查找原文。')
      dialog.current?.querySelector('.session-scroll')?.scrollTo(0, 0)
    } finally { setBusy(false) }
  }

  function update(action: () => Promise<HistoryState>, clear = false) {
    void run(async () => {
      const state = await action()
      setData(state)
      if (clear || !state.available) { setResults(undefined); setPreview(undefined) }
    })
  }

  function search(before?: number) {
    void run(async () => {
      const page = await api.search(query.trim(), before)
      setPermissionsOpen(false)
      setResults(previous => before ? [...previous ?? [], ...page.messages] : page.messages)
      setCursor(page.nextBeforeId)
      setPreview(undefined)
    })
  }

  function read(hit: HistoryHit, offset = hit.offset) {
    void run(async () => {
      const page = await api.read(hit, offset)
      setPreview({ id: hit.messageId, messages: page.messages })
      dialog.current?.querySelector('.session-scroll')?.scrollTo(0, 0)
    })
  }

  async function grant(item: SessionItem) {
    if (!session || !await confirmAction({
      title: '授权跨范围查阅',
      description: '允许「' + title(session) + '」查阅「' + title(item) + '」中已有的普通对话原文？',
      note: scopeName(item) + ' · ' + item.id.slice(0, 8) + '。不包含后续消息，撤销后已生成的回答仍保留。',
      confirmLabel: '确认授权',
    })) return
    update(() => api.grant(item), true)
    setSourceId('')
  }

  function card(hit: HistoryHit, expanded = false) {
    const pinned = pins.some(h => h.messageId === hit.messageId)
    const end = hit.offset + Array.from(hit.content).length
    return <div className={'conversation-hit' + (preview?.id === hit.messageId ? ' is-current' : '')} key={hit.messageId}>
      <div className="conversation-meta">
        <strong title={hit.sourceId}>{hit.title}{hit.narrative && ' · 创作'}</strong>
        <small title={'消息 #' + hit.messageId}>{hit.role === 'user' ? '用户' : '助手'} · {timestamp(hit.createdAt)}</small>
      </div>
      <div className={expanded ? 'conversation-original scrollbar-slim' : 'conversation-snippet'}>
        {hit.offset > 0 && '…'}{hit.content}{end < hit.totalChars && '…'}
      </div>
      <div className="session-row">
        {!expanded ? <button onClick={() => read(hit)}>查看原文</button> : <>
          {hit.offset > 0 && <button onClick={() => read(hit, Math.max(0, hit.offset - 6000))}>上一段</button>}
          {end < hit.totalChars && <button onClick={() => read(hit, end)}>下一段</button>}
          <button onClick={() => onOpen(hit.sourceId, hit.messageId)}>打开原对话</button>
        </>}
        {pinned ? <button title="移除后保留历史回复" onClick={() => update(() => api.remove(hit))}>移除引用</button>
          : <button disabled={pins.length >= 6} aria-label="引用到当前对话" title={pins.length >= 6 ? '最多引用 6 条' : '将摘录带入后续对话'}
              onClick={() => update(() => api.pin(hit))}><Pin size={13} />引用</button>}
      </div>
    </div>
  }

  function back() {
    if (preview) setPreview(undefined)
    else onClose()
  }

  return <dialog ref={dialog} className="session-panel rukksh-surface conversation-history" aria-label="跨会话查阅"
    onCancel={e => { e.preventDefault(); back() }}
    onPointerDown={e => { backdropPress.current = e.target === dialog.current }}
    onClick={e => { if (backdropPress.current && e.target === dialog.current && !busy) onClose() }}>
    <div>
      <header>
        <div><h2>跨会话查阅</h2><p title={session?.title ?? undefined}>{session ? title(session) : '新对话'}</p></div>
        {!preview && available && <button type="button" aria-expanded={showPermissions}
          className="conversation-permissions" onClick={() => {
            setPermissionsOpen(!permissionsOpen)
            dialog.current?.querySelector('.session-scroll')?.scrollTo(0, 0)
          }}>查阅权限<ChevronDown size={14} /></button>}
        <button className="sl-chat__icon" aria-label="关闭跨会话查阅" onClick={onClose}><X size={18} /></button>
      </header>
      <div className="session-scroll scrollbar-slim" aria-busy={busy}>
        {error && <div role="alert">{error} {!data && <button onClick={() => { setError(''); setRevision(n => n + 1) }}>重试</button>}</div>}
        {!data && !error && <p>正在读取…</p>}
        <fieldset disabled={busy}>
          {preview && available ? <section>
            <div className="session-row session-row--split"><h3>原文与前后文</h3><button onClick={back}>返回列表</button></div>
            {preview.messages.map(hit => card(hit, true))}
          </section> : data && <>
            {showPermissions && <section className="session-content conversation-access">
              <div className="session-row session-row--split"><h3>允许智能体自主查阅</h3>
                <Switch ariaLabel="允许智能体自主查阅" checked={data.enabled} onChange={v => update(() => api.enable(true, v), true)} /></div>
              <p>所有单聊生效。默认只查同一智能体、同一项目的普通问答。未绑定项目的对话视为同一范围。</p>
              {session && data.enabled && <div className="session-row session-row--split">本对话参与查阅
                <Switch ariaLabel="本对话参与查阅" checked={data.included} onChange={async v => {
                  if (v || await confirmAction({ title: '排除此对话？', description: '将停止本对话查阅和被查阅，并清除相关原文引用和跨范围授权。', confirmLabel: '排除对话' }))
                    update(() => api.enable(false, v), true)
                }} /></div>}
              {!session && <p>发送第一条消息后，可在这里查找、引用原文和管理授权。</p>}
              {session && data.enabled && data.included && !available && <p>当前记忆或任务段设置不允许查阅。</p>}
              {available && <details>
                <summary>跨范围授权（{data.grants.length}）<ChevronDown size={15} /></summary>
                {data.grants.map(g => <div className="session-row" key={g.id}><span>{g.title} · {g.id.slice(0, 8)}</span>
                  <button onClick={() => update(() => api.revoke(g.id), true)}>撤销授权</button></div>)}
                {sources.length ? <div className="session-row">
                  <Select size="sm" className="session-select" label="跨范围来源" searchable value={sourceId} onChange={setSourceId}
                    options={[{ value: '', label: '选择来源对话' }, ...sources.map(s => ({ value: s.id, label: title(s) + ' · ' + s.id.slice(0, 8), description: scopeName(s) }))]} />
                  <button disabled={!source} onClick={() => source && void grant(source)}>授权查阅</button>
                </div> : <p>没有其他范围的可选对话。</p>}
              </details>}
            </section>}
            {available && <section className="conversation-list">
              <form role="search" onSubmit={e => { e.preventDefault(); search() }}>
                <input type="search" aria-label="搜索标题和正文" placeholder="搜索标题或正文" maxLength={160}
                  value={query} onChange={e => { setQuery(e.target.value); setResults(undefined) }} />
                <button className="primary">查找</button>
              </form>
              <div className="session-row session-row--split conversation-list-head">
                <h3>{results ? (query.trim() ? '匹配消息' : '最近对话') : '查阅记录'}</h3>
                <small title="引用的摘录会带入后续对话">已引用 {pins.length} / 6</small>
                {results && <button onClick={() => setResults(undefined)}>收起结果</button>}
              </div>
              {results ? <>
                {!results.length && <p>没有找到相关记录。</p>}
                {results.map(hit => card(hit))}
                {cursor && <button onClick={() => search(cursor)}>更多结果</button>}
              </> : <>
                {!pins.length && !recent.length && <p>暂无记录。留空查找最近对话。</p>}
                {pins.map(hit => card(hit))}
                {recent.map(hit => card(hit))}
              </>}
            </section>}
          </>}
        </fieldset>
      </div>
    </div>
  </dialog>
}
