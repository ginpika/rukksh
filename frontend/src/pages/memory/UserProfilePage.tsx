import { useCallback, useEffect, useRef, useState } from 'react'
import {
  ApiError, approveCandidate, memoryCandidates, memoryRevisions, pinMemoryItem, rejectCandidate,
  type MemoryCandidate, type MemoryRevision,
} from '../../api/client'
import { excludeProfile, readProfile, saveProfile, type ProfileEntry, type ProfileOverview } from '../../api/userProfile'
import { AppIcon } from '../../components/AppIcon'
import { DateTimePicker } from '../../components/DatePicker'
import { useConfirmDialog } from '../../components/useConfirmDialog'
import { MemoryButton } from './MemoryControls'
import MemorySources from './MemorySources'
import { errorText, time } from './model'
import './memory.css'
import './memoryGalaxy.css'
import './userProfile.css'

type View = 'current' | 'review' | 'preview'
type Draft = { row: ProfileEntry | null; title: string; body: string; until: string }
const revisionNames: Record<string, string> = {
  create: '创建', update: '编辑', pin: '调整固定状态', confirm_profile: '确认画像', supersede: '替换', status: '更新状态',
}
function localTime(value?: number | null) {
  if (!value) return ''
  return new Date(value - new Date(value).getTimezoneOffset() * 60000).toISOString().slice(0, 16)
}
function failure(error: unknown) {
  if (error instanceof ApiError) {
    try { return String(JSON.parse(error.body).message || JSON.parse(error.body).error || errorText(error)) }
    catch { return errorText(error) }
  }
  return errorText(error)
}
function previousBody(raw: string | null) {
  try { return String(JSON.parse(raw || '{}')?.body || '') } catch { return '' }
}
function quotes(raw?: string | null): string[] {
  try {
    const refs = JSON.parse(raw || '[]')
    return Array.isArray(refs) ? refs.flatMap(r => r?.role === 'user' && typeof r.quote === 'string' ? [r.quote] : []) : []
  } catch { return [] }
}

function EntryDetails({ row }: { row: ProfileEntry }) {
  const [history, setHistory] = useState<MemoryRevision[]>([])
  const [error, setError] = useState('')
  useEffect(() => {
    let live = true
    memoryRevisions({ itemId: row.id, limit: 20 }).then(list => { if (live) setHistory(list) })
      .catch(e => { if (live) setError(failure(e)) })
    return () => { live = false }
  }, [row.id])
  return <div className="up-details">
    <p>记录 #{row.id} · 更新于 {time(row.updatedAt)} · {row.evidenceCount} 条用户证据
      {!row.confirmed && ' · 记录置信度 ' + Math.round(row.confidence * 100) + '%'}</p>
    <MemorySources id={row.id} />
    <h4>最近变更</h4>
    {error && <p role="alert">{error}</p>}
    {history.map(h => <div key={h.id}>
      <time>{time(h.createdAt)}</time>　{h.actorKind === 'USER' ? '用户' : h.actorKind === 'AGENT' ? '智能体' : '系统'} · {revisionNames[h.op] ?? h.op}
      {previousBody(h.beforeJson) && <blockquote>变更前　{previousBody(h.beforeJson)}</blockquote>}
    </div>)}
  </div>
}

export default function UserProfilePage() {
  const [profile, setProfile] = useState<ProfileOverview | null>(null)
  const [candidates, setCandidates] = useState<MemoryCandidate[]>([])
  const [view, setView] = useState<View>('current')
  const [draft, setDraft] = useState<Draft | null>(null)
  const [expanded, setExpanded] = useState<number | null>(null)
  const [busy, setBusy] = useState(false)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [readError, setReadError] = useState('')
  const [notice, setNotice] = useState('')
  const { confirm, dialog } = useConfirmDialog()
  const request = useRef<AbortController | null>(null)
  const editor = useRef<HTMLFormElement>(null)
  const refresh = useCallback(async () => {
    request.current?.abort()
    const controller = new AbortController()
    request.current = controller
    try {
      const [data, pending] = await Promise.all([readProfile(controller.signal), memoryCandidates()])
      if (controller.signal.aborted) return
      if (!Array.isArray(data?.entries) || !Array.isArray(data.selectedIds)) throw new Error('请检查后端是否支持用户画像')
      setProfile(data)
      setCandidates(pending.filter(c => c.scope === 'profile' && (!c.validUntil || c.validUntil > Date.now())))
      setReadError('')
    } catch (e) {
      if (!controller.signal.aborted) {
        setReadError(e instanceof ApiError && e.status === 404
          ? '当前后端未提供用户画像接口。请更新或重启后端后重试。'
          : failure(e))
      }
    } finally {
      if (!controller.signal.aborted) setLoading(false)
    }
  }, [])
  useEffect(() => {
    const first = window.setTimeout(() => void refresh(), 0)
    const reset = () => {
      setDraft(null); setProfile(null); setCandidates([]); setNotice(''); setError(''); setExpanded(null)
      void refresh()
    }
    const update = () => { if (document.visibilityState === 'visible') void refresh() }
    const timer = window.setInterval(update, 30000)
    window.addEventListener('focus', update)
    window.addEventListener('rukksh:memory-reset', reset)
    return () => {
      window.clearTimeout(first); window.clearInterval(timer); request.current?.abort()
      window.removeEventListener('focus', update)
      window.removeEventListener('rukksh:memory-reset', reset)
    }
  }, [refresh])
  const editing = !!draft
  useEffect(() => {
    if (editing) {
      editor.current?.scrollIntoView({ block: 'nearest' })
      editor.current?.querySelector('textarea')?.focus({ preventScroll: true })
    }
  }, [editing])
  async function change(action: () => Promise<unknown>, message: string) {
    setBusy(true); setNotice(''); setError('')
    try {
      await action()
      setDraft(null); setExpanded(null); setNotice(message)
      await refresh()
    } catch (e) { setError(failure(e)) }
    finally { setBusy(false) }
  }
  function edit(row: ProfileEntry | null) {
    setView('current'); setNotice(''); setError('')
    setDraft({ row, title: row?.title ?? '', body: row?.body ?? '', until: localTime(row?.validUntil) })
  }
  function save(d: Draft) {
    const until = d.until ? new Date(d.until).getTime() : null
    if (until != null && (!Number.isFinite(until) || until <= Date.now())) {
      setError('请选择未来的到期时间，或清空时间以长期保留。')
      return
    }
    void change(() => saveProfile(d.row, d.title, d.body, until), '画像已保存')
  }
  async function remove(row: ProfileEntry) {
    if (await confirm({ title: '从画像移除？', description: row.body,
      note: '后续对话不再载入此条，系统也不会自动重新学习相同内容。历史消息和审计记录会保留。', confirmLabel: '移除并禁止重学' })) {
      await change(() => excludeProfile(row), '已移除并禁止自动重学相同内容')
    }
  }
  async function review(c: MemoryCandidate, accept: boolean) {
    if (await confirm({ title: accept ? '确认加入用户画像？' : '拒绝这条候选？', description: c.body,
      note: accept ? '确认后，可在开启记忆的对话中跨智能体使用。' : '相同内容的未固定推断将被移除，并禁止自动重学。已确认的画像会保留。',
      confirmLabel: accept ? '确认加入' : '拒绝候选', danger: !accept })) {
      await change(() => accept ? approveCandidate(c.id) : rejectCandidate(c.id, '用户拒绝画像候选'),
        accept ? '已加入用户画像' : '已拒绝候选')
    }
  }
  const rows = profile?.entries ?? []
  const selected = new Set(profile?.selectedIds)
  const locked = busy || !!draft
  const tabs = [['current', '当前画像', rows.length], ['review', '待确认', candidates.length], ['preview', '新会话预览', null]] as const
  return <main className="mem-observatory mem-runtime up-page" data-page="memory-profile">
    <header className="memory-heading">
      <div><h2>用户画像</h2><small>开启记忆的对话会自动载入最新画像，临时对话除外。</small></div>
      <nav>
        <button aria-label="刷新画像" title="刷新画像" disabled={busy || loading} onClick={() => { setLoading(true); void refresh() }}><AppIcon name={loading ? 'loading' : 'refresh'} /></button>
        <a href="#/memory"><AppIcon name="graph" />记忆星云</a>
        <button className="up-add" disabled={locked || !profile} onClick={() => edit(null)}><AppIcon name="plus" />添加画像</button>
      </nav>
    </header>
    <nav className="mem-view-nav" aria-label="画像视图">{tabs.map(([key, name, count]) =>
      <button key={key} aria-pressed={view === key} disabled={locked} onClick={() => { setView(key); setNotice(''); setError('') }}>
        {name}{count != null && <span>{count}</span>}
      </button>)}</nav>
    {readError && <div role="alert" className="mg-error">{readError}<MemoryButton onClick={() => { setLoading(true); void refresh() }}>重试</MemoryButton></div>}
    {loading && !profile && <p role="status">正在读取画像…</p>}
    {profile && !profile.enabled && <p className="up-note">当前已关闭记忆或上下文记忆注入，画像仅供管理。</p>}
    {error && <div role="alert" className="mg-error">{error}</div>}
    {notice && <p className="up-notice" role="status">{notice}</p>}
    {draft && <form ref={editor} className="up-editor" onSubmit={e => { e.preventDefault(); save(draft) }}>
      <h3>{draft.row ? '编辑画像' : '添加画像'}</h3>
      <input aria-label="画像标题" placeholder="标题（可选），如沟通偏好" maxLength={80} value={draft.title} onChange={e => setDraft({ ...draft, title: e.target.value })} />
      <textarea aria-label="画像内容" placeholder="例如，我习惯先看结论，再看具体步骤。" required maxLength={1200} rows={3}
        value={draft.body} onChange={e => setDraft({ ...draft, body: e.target.value })} />
      <div className="up-editbar"><div>到期时间<DateTimePicker size="sm" label="到期时间" clearable placeholder="长期保留"
        value={draft.until} onChange={until => setDraft({ ...draft, until })} /></div>
        <div className="up-actions">
          <MemoryButton disabled={busy} onClick={() => { setDraft(null); setError('') }}>取消</MemoryButton>
          <MemoryButton type="submit" variant="primary" disabled={busy || !draft.body.trim()}>确认保存</MemoryButton>
        </div>
      </div>
      <small>手动保存即标记为已确认。设置到期时间后会归入近期状态，到期自动停止载入。</small>
    </form>}
    {profile && view === 'current' && <>
      {!rows.length && !draft && <div className="up-empty"><AppIcon name="table" size={26} /><strong>还没有画像</strong>
        <p>可以先添加沟通偏好或近期目标。对话中经复核的稳定偏好也会出现在这里。</p></div>}
      {[false, true].map(recent => {
        const group = rows.filter(row => row.recent === recent)
        return group.length > 0 && <section key={String(recent)} className="up-group">
          <h3>{recent ? '近期状态与偏好' : '核心画像'}<small>{recent ? '到期自动停用' : '长期保留'}</small></h3>
          {group.map(row => <article key={row.id}>
            <div className="up-line">
              <div className="up-text">
                <div className="up-tags">
                  {row.title && <strong>{row.title}</strong>}
                  <span className={row.confirmed ? 'is-confirmed' : 'is-inferred'}>{row.confirmed ? '已确认' : '智能体推断'}</span>
                  {row.pinned && <span>已固定</span>}
                  {!selected.has(row.id) && <span>未选入</span>}
                </div>
                <p>{row.body}</p>
                <button className="up-info" aria-expanded={expanded === row.id} onClick={() => setExpanded(expanded === row.id ? null : row.id)}>
                  <AppIcon name={expanded === row.id ? 'chevron-down' : 'chevron-right'} size={14} />来源与变更
                </button>
                <small>{row.validUntil ? '到期 ' + time(row.validUntil) : '更新 ' + time(row.updatedAt)}</small>
              </div>
              <div className="up-actions">
                {!row.confirmed && <MemoryButton disabled={locked} onClick={() => edit(row)}>核实</MemoryButton>}
                <button disabled={locked} onClick={() => void change(() => pinMemoryItem(row.id, !row.pinned), row.pinned ? '已取消固定' : '已固定，优先载入')}
                  title={row.pinned ? '取消固定' : '固定，优先载入'} aria-label={row.pinned ? '取消固定' : '固定'} aria-pressed={row.pinned}><AppIcon name="center" /></button>
                {row.confirmed && <button disabled={locked} aria-label="编辑画像" title="编辑" onClick={() => edit(row)}><AppIcon name="edit" /></button>}
                <button disabled={locked} aria-label="移除画像" title="移除" onClick={() => void remove(row)}><AppIcon name="trash" /></button>
              </div>
            </div>
            {expanded === row.id && <EntryDetails key={row.version} row={row} />}
          </article>)}
        </section>
      })}
    </>}
    {profile && view === 'review' && <section className="up-group">
      <h3>画像候选<a href="#/memory/ops?tab=candidates">查看全部候选与全局规则</a></h3>
      {!candidates.length && <p className="up-empty">暂无待确认的画像</p>}
      {candidates.map(c => <article key={c.id}>
        <div className="up-line"><div className="up-text"><strong>{c.title}</strong><p>{c.body}</p>
          <small>{time(c.updatedAt)}{c.validUntil && ' · 到期 ' + time(c.validUntil)}</small>
          {quotes(c.evidenceRefs).map((q, i) => <blockquote key={i}>{q}</blockquote>)}
        </div>
        <div className="up-actions">
          <MemoryButton disabled={busy} onClick={() => void review(c, false)}>拒绝</MemoryButton>
          <MemoryButton variant="primary" disabled={busy || c.evidenceLevel === 'inferred' || c.sourceKind !== 'real'} onClick={() => void review(c, true)}>确认加入</MemoryButton>
        </div></div>
      </article>)}
    </section>}
    {profile && view === 'preview' && <section className="up-group">
      <h3>预计载入 {selected.size} 条<small>约 {profile.tokens} tokens</small></h3>
      <p className="up-note">仅预览用户画像。固定内容优先，实际发送还受全局指令和当前上下文剩余空间限制。</p>
      <pre>{profile.preview || '当前没有可载入的画像。'}</pre>
    </section>}
    {dialog}
  </main>
}
