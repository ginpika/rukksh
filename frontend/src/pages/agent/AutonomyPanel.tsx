import { useCallback, useEffect, useState } from 'react'
import { AppIcon } from '../../components/AppIcon'
import { Switch } from '../../components/Switch'
import { useConfirmDialog } from '../../components/useConfirmDialog'
import { useDraftState } from '../../components/windowState'
import { ApiError, requestJson, listProjects, type Project } from '../../api/client'

type Policy = { mode: string; dailyLimit: number; dailyTokens: number; dailyCost: number }
type Lesson = { id: number; project_id: string | null; status: string; principle: string; source_refs: string; verification_hint: string; helped: number; harmed: number; note: string }
type Beat = { run_id: string; started_at: number; reason: string; status: string; agent_count: number; tokens: number; unpriced: number; cost: number; note: string }
type State = { policy: Policy; lessons: Lesson[]; excluded: string[]; available: boolean; beats: Beat[]; uncertain: { id: number; sessionId: string; tool: string; args: string; startedAt: number; error: string }[] }
const modes = [
  ['manual', '手动', '仅手动触发心跳，不学习或注入经验。'],
  ['review', '审阅', '按已启用的职责运行，记录候选经验供你确认。'],
  ['active', '主动', '还可因未恢复的重复失败和新交接唤醒。经验仍需你确认。'],
]
const budgets = [['dailyLimit', '每天最多唤醒'], ['dailyTokens', '每日 Token'], ['dailyCost', '每日估算费用（元）']] as const

function references(raw: string) {
  try { return JSON.parse(raw).map((entry: { ref: string }) => entry.ref).join('、') || '无来源' }
  catch { return '旧记录缺少来源' }
}

export default function AutonomyPanel({ agent }: { agent: string }) {
  const path = '/api/memory/autonomy/' + encodeURIComponent(agent)
  const [data, setData] = useState<State>()
  const [policy, setPolicy, { initialize, accept, dirty, discard }] = useDraftState<Policy | null>(`agent:${agent}:autonomy`, null)
  const [editing, setEditing] = useState<{ id: number; action: 'correct' | 'publish'; text: string }>()
  const [retry, setRetry] = useState(0)
  const [projectsFailed, setProjectsFailed] = useState(false)
  const [projects, setProjects] = useState<Project[]>([])
  const [busy, setBusy] = useState(false)
  const [feedback, setFeedback] = useState('')
  const { confirm: confirmRetire, dialog: retireDialog } = useConfirmDialog()
  const load = useCallback(async (signal?: AbortSignal) => {
    const view = await requestJson<State>(path, { signal })
    if (!signal?.aborted) { setData(view); initialize(view.policy) }
  }, [path, initialize])
  useEffect(() => {
    const ctl = new AbortController()
    void load(ctl.signal).catch(() => { if (!ctl.signal.aborted) setFeedback('读取失败，请确认记忆管理权限。') })
    void listProjects(ctl.signal).then(rows => {
      if (!ctl.signal.aborted) { setProjects(rows); setProjectsFailed(false) }
    }).catch(() => { if (!ctl.signal.aborted) setProjectsFailed(true) })
    return () => ctl.abort()
  }, [load, retry])

  const submit = async (action?: string, id = 0, note = '') => {
    if (busy) return
    setBusy(true)
    setFeedback('')
    try {
      if (action) {
        await requestJson(path, { method: 'POST', body: JSON.stringify({ action, id, note }) })
        if (editing?.id === id && editing.action === action) setEditing(undefined)
      } else {
        const saved = await requestJson<Policy>(path, { method: 'PUT', body: JSON.stringify(policy) })
        accept(saved, policy)
      }
      try {
        await load()
        setFeedback('已更新')
      } catch { setFeedback('已提交，刷新失败，请重新读取以核对结果。') }
    } catch (e) {
      setFeedback(e instanceof ApiError && e.status === 409 ? '记录已变化或操作不适用，请重新读取后核对。' : '更新失败，请检查权限和输入范围。')
    }
    finally { setBusy(false) }
  }
  const reload = <button type="button" className="ad-btn" onClick={() => { setFeedback(''); setRetry(n => n + 1) }}>重新读取</button>
  if (!data || !policy) return <p role="status">{feedback || '正在读取自主策略…'} {feedback && reload}</p>
  return <fieldset className="ad-autonomy" disabled={busy}>
    <legend>自主程度</legend>
    <form onSubmit={event => { event.preventDefault(); void submit() }}>
    <div className="ad-autonomy-grid">{modes.map(([key, label, detail]) =>
      <label key={key}><span><input type="radio" name="mode" checked={policy.mode === key}
        onChange={() => setPolicy({ ...policy, mode: key })} /> <strong>{label}</strong></span><p>{detail}</p></label>)}</div>
    <p>自动运行还需开启心跳。手动模式不影响普通对话和个人记忆。</p>
    <div className="ad-autonomy-grid ad-autonomy-budgets">{budgets.map(([key, title]) =>
      <label key={key}><span>{title}</span><input className="ad-input" required type="number" min="0"
        max={key === 'dailyLimit' ? 1440 : key === 'dailyTokens' ? 1_000_000_000 : undefined}
        step={key === 'dailyCost' ? 'any' : 1} value={Number.isFinite(policy[key]) ? policy[key] : ''}
        onChange={e => setPolicy({ ...policy, [key]: e.target.valueAsNumber })} /></label>)}</div>
    <p>每次自动唤醒前检查当日累计值，已开始的调用可能超出预算。次数或 Token 填 0 会暂停自动唤醒。金额填 0 关闭费用限制，启用后遇到缺失人民币价格将暂停后续唤醒。</p>
    <div className="ad-autonomy-actions"><button type="submit" className="ad-btn ad-btn--primary">保存策略</button>
      {dirty && <button type="button" className="ad-btn" onClick={discard}>放弃修改</button>}
      {!data.available && <span className="ad-autonomy__paused">自动唤醒已暂停</span>}
      {reload}</div>
    </form>
    <div role="status">{feedback}</div>
    <details className="sl-disclosure"><summary><AppIcon name="chevron-right" size={14} className="sl-disclosure__chevron" /><span>按项目管理经验</span></summary>
      {projectsFailed ? <p>项目列表读取失败，请重新读取。</p> : !projects.length && <p className="ad-empty">暂无项目</p>}
      <div className="ad-autonomy-projects">
        {projects.map(p => (
          <Switch
            key={p.id}
            size="sm"
            checked={!data.excluded.includes(p.id)}
            disabled={busy}
            label={p.name}
            onChange={checked => void submit(checked ? 'enable' : 'disable', 0, p.id)}
          />
        ))}
      </div>
    </details>
    <h3>经验审阅 · {data.lessons.length}</h3>
    <p>自评仅供参考。确认后按场景匹配，核心原则在所属范围常驻。停用后不再注入。</p>
    {!data.lessons.length && <p className="ad-empty">暂无待审阅或已沉淀的经验。</p>}
    {data.lessons.map(l => <article key={l.id}>
      <small>#{l.id} · {l.project_id ? projects.find(p => p.id === l.project_id)?.name ?? l.project_id : '通用'} ·
        {l.status === 'hypothesis' ? '待审阅' : l.status === 'validated' ? '已确认' : '核心原则'} · 自评有效 {l.helped} / 有害 {l.harmed}</small>
      <strong>{l.principle}</strong>
      <p>来源 {references(l.source_refs)}</p>
      {l.verification_hint && <p>验证方法 {l.verification_hint}</p>}
      {l.note && <p>审阅记录 {l.note}</p>}
      <div>{l.status !== 'core_principle' && <button className="ad-btn" onClick={() => void submit(l.status === 'hypothesis' ? 'approve' : 'core', l.id)}>
        {l.status === 'hypothesis' ? '确认经验' : '设为核心原则'}</button>}
        <button className="ad-btn" onClick={() => setEditing({ id: l.id, action: 'correct', text: l.principle })}>纠正</button>
        {l.project_id && <button className="ad-btn" onClick={() => setEditing({ id: l.id, action: 'publish', text: '' })}>另存为通用</button>}
        <button type="button" className="ad-btn ad-btn--danger" onClick={async () => {
          const ok = await confirmRetire({
            title: '停用这条经验原则？',
            description: `停用后「${l.principle.slice(0, 60)}${l.principle.length > 60 ? '…' : ''}」将不再注入对话与后台唤醒上下文。`,
            confirmLabel: '确认停用',
            danger: true,
          })
          if (ok) void submit('retire', l.id)
        }}>停用</button></div>
      {editing?.id === l.id && <form onSubmit={event => {
        event.preventDefault()
        void submit(editing.action, l.id, editing.text.trim())
      }}>
        <label>{editing.action === 'correct' ? '修改并确认经验，将清空旧自评。' : '请去掉项目细节。确认后该成员可在所有项目中使用这条原则。'}
          <textarea className="ad-input ad-textarea" autoFocus required maxLength={600} value={editing.text}
            onChange={e => setEditing({ ...editing, text: e.target.value })} />
        </label>
        <div><button className="ad-btn ad-btn--primary" disabled={!editing.text.trim() || editing.text.trim() === l.principle.trim()}>
          {editing.action === 'correct' ? '确认纠正' : '确认另存为通用'}</button>
          <button type="button" className="ad-btn" onClick={() => setEditing(undefined)}>取消</button></div>
      </form>}
    </article>)}
    <h3>待核对的工具操作 · {data.uncertain.length}</h3>
    {!data.uncertain.length && <p className="ad-empty">暂无需要人工核对的工具操作。</p>}
    {data.uncertain.map(row => <article key={row.id}><strong>#{row.id} · {row.tool} · {new Date(row.startedAt).toLocaleString()}</strong>
      <details className="sl-disclosure"><summary><AppIcon name="chevron-right" size={14} className="sl-disclosure__chevron" /><span>核对会话及工具参数</span></summary><p>{row.sessionId}</p><pre className="scrollbar-slim">{row.args}</pre></details>
      <p>{row.error}。请先核对外部结果，以下操作只更新记录。</p>
      <div><button className="ad-btn" onClick={() => void submit('completed', row.id)}>确认已完成</button>
        <button className="ad-btn" onClick={() => void submit('failed', row.id)}>确认未完成</button></div></article>)}
    <h3>最近自动唤醒</h3>
    {!data.beats.length && <p className="ad-empty">暂无自动唤醒记录。</p>}
    {data.beats.map(b => <article key={b.run_id}>
      <strong>{new Date(b.started_at).toLocaleString()} · {b.reason}</strong>
      <p>{b.status} · 派发 {b.agent_count ?? 0} 次 · {b.tokens} Token · {b.unpriced ? '计价不完整' : '约 ¥' + b.cost.toFixed(4)} {b.note}</p>
    </article>)}
    {retireDialog}
  </fieldset>
}
