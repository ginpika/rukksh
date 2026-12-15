import { useCallback, useEffect, useState } from 'react'
import { ArrowRight, CheckCircle2, CircleHelp, Compass, Pause, Play, Plus, RefreshCw } from 'lucide-react'
import { listSessions } from '../../api/client'
import { actOnGoal, approvalLabels, routeWork, createGoal, projectLeads, readWork, workInbox, type WorkBoard, type WorkGoal, type WorkSummary } from '../../api/projectWork'
import { codingProjects } from '../../api/coding'
import type { ProjectWorkspaceBinding } from '../../api/groups'
import { Switch } from '../../components/Switch'
import { codingHref } from '../coding/navigation'
import { Select } from '../../components/Select'
import { useConfirmDialog } from '../../components/useConfirmDialog'
import { useTodoResource } from './useTodoResource'
import { todoError } from './format'
import { getTodoOverview } from '../../api/todo'
import { workProjectsHref, workTasksHref } from './workRoutes'
import './projectWork.css'

const modes = [
  { value: 'A', label: 'A · 主动规划', description: '先提出计划，等你同意再分析。' },
  { value: 'B', label: 'B · 自主管理', description: '自主规划和调研，下一阶段由你决定。' },
  { value: 'C', label: 'C · 执行交审', description: '完成分析和验证，交给你审阅接受。' },
  { value: 'D', label: 'D · 持续推进', description: '在目标内持续分析，遇到方向取舍时等你决定。' },
]
const phase = { discover: '发现与规划', execute: '执行分析', verify: '验收报告', waiting: '等你决定', done: '已结束' }
const codePhase = { ...phase, discover: '巡检与规划', execute: '开发、测试与审查', verify: '应用变更' }
const status: Record<string, string> = {
  approved: '待应用', applying: '应用中', candidate: '待采纳', ready: '待分析', verifying: '待验收', review: '待审阅', done: '已完成',
  dropped: '已放下', interrupted: '已中断', failed: '未完成', running: '执行中',
}
const answers: Record<string, string> = { approve: '已同意', redirect: '已调整方向', end: '已结束' }
const state = (g: WorkGoal | WorkSummary, coding = false) => g.paused ? '已暂停' : g.nextAt > g.updatedAt ? '等待复查' : (coding ? codePhase : phase)[g.phase]
const stamp = (ms: number) => new Date(ms).toLocaleString('zh-CN', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' })

function useWork<T>(key: string, load: (signal: AbortSignal) => Promise<T[]>, isBusy?: (b: T) => boolean) {
  const [revision, setRevision] = useState(0)
  const refresh = useCallback(() => setRevision(v => v + 1), [])
  const result = useTodoResource('project-work/' + key, revision, load)
  const active = isBusy && result.data?.some(isBusy)
  useEffect(() => {
    const reload = () => { if (!document.hidden) refresh() }
    const timer = window.setInterval(reload, active ? 1800 : 15000)
    document.addEventListener('visibilitychange', reload)
    return () => { clearInterval(timer); document.removeEventListener('visibilitychange', reload) }
  }, [active, refresh])
  return { ...result, refresh }
}

export function WorkInbox() {
  const { data, error, refresh } = useWork('inbox', workInbox)
  if (error) return <button type="button" className="pw-retry" onClick={refresh}>项目进展读取失败，重试</button>
  if (!data?.length) return null
  const columns = [
    { title: '等我决定', icon: CircleHelp, rows: data.filter(b => b.phase === 'waiting') },
    { title: '推进中', icon: Compass, rows: data.filter(b => !['waiting', 'done'].includes(b.phase)) },
    { title: '最近完成', icon: CheckCircle2, rows: data.filter(b => b.phase === 'done' && b.itemStatus === 'done').slice(0, 4) },
  ]
  return <section aria-label="项目推进看板" className="pw-inbox">
    {columns.map(({ title, icon: Icon, rows }) => <div key={title}>
      <h3><Icon size={16} />{title}<small>{rows.length}</small></h3>
      {rows.length === 0 && <p>暂无事项</p>}
      {rows.map(goal =>
        <a key={goal.id} href={workProjectsHref(goal.projectId)}>
          <small>{goal.project} · {goal.agent}</small>
          <strong>{goal.title}</strong>
          <span>{state(goal, goal.coding)} <ArrowRight size={13} /></span>
        </a>)}
    </div>)}
  </section>
}

function Recipient({ projectId, agentId, value, choose, disabled }: {
  projectId: string; agentId: string; value: string; choose: (id: string) => void; disabled?: boolean
}) {
  const sessions = useTodoResource('project-chats/' + projectId, 0, listSessions)
  const matches = sessions.data?.filter(s => s.projectId === projectId && !s.memoryOff && (s.agentId || 'builtin') === agentId) ?? []
  return <div className="pw-row"><small>汇报会话</small>
    <Select label="汇报会话" size="sm" value={value} onChange={choose} disabled={disabled} options={[
      { value: 'new', label: '新建项目单聊', description: '由负责人主动汇报阶段成果和待决策问题' },
      ...matches.map(s => ({ value: s.id, label: s.title || '未命名会话', description: s.updatedAt ? stamp(Date.parse(s.updatedAt)) : s.id.slice(0, 8) })),
      { value: '', label: '仅看板' },
    ]} />
    {sessions.error && <small>暂时无法读取已有会话</small>}
  </div>
}

function NewGoal({ projectId, onCreate, busy, workspace }: {
  workspace?: ProjectWorkspaceBinding
  projectId: string; onCreate: (action: () => Promise<WorkGoal>) => void; busy: boolean
}) {
  const [objective, setObjective] = useState('')
  const [taskId, setTaskId] = useState('')
  const loadTasks = useCallback((signal: AbortSignal) => getTodoOverview(projectId, signal), [projectId])
  const overview = useTodoResource('project-todos/' + projectId, 0, loadTasks)
  const tasks = overview.data?.items.filter(t => t.projectId === projectId && !t.closedAt && !t.activeGoalId) ?? []
  const task = tasks.find(t => t.id === taskId)
  const [mode, setMode] = useState('A')
  const [agentId, setAgent] = useState('builtin')
  const [reportSession, setRecipient] = useState('new')
  const [develop, setDevelop] = useState(false)
  const [command, setCommand] = useState('')
  const [autoApply, setAutoApply] = useState(false)
  const canDevelop = mode === 'C' || mode === 'D'
  const coding = develop && canDevelop
  const repos = useTodoResource(coding && workspace?.enabled ? 'ide/' + workspace.repositoryId : null, 0, codingProjects)
  const repo = repos.data?.find(r => r.id === workspace?.repositoryId && r.enabled)
  const fixed = repo?.validationCommand?.trim() ? repo.validationCommand : ''
  const test = fixed || command.trim()
  const ready = !busy && (taskId ? !!task : !!objective.trim()) && (!coding || (!!repo && !!test))
  const load = useCallback((signal: AbortSignal) => projectLeads(projectId, signal), [projectId])
  const leads = useTodoResource('leads/' + projectId, 0, load)
  const options = leads.data?.length && leads.data.some(a => a.value === 'builtin') ? leads.data : [{ value: 'builtin', label: '主控体' }]
  return <form onSubmit={e => {
    e.preventDefault()
    if (ready) onCreate(() => createGoal({ projectId, agentId, mode, reportSession, objective: task?.title ?? objective.trim(),
      todoId: task?.id, todoVersion: task?.version,
      coding: coding && repo ? { repositoryId: repo.id, command: test, autoApply: mode === 'D' && autoApply } : undefined }))
  }}>
    {tasks.length > 0 && <Select label="目标来源" size="sm" searchable value={taskId} onChange={setTaskId}
      options={[{ value: '', label: '新建目标' }, ...tasks.map(t => ({ value: t.id, label: t.title, description: '委托已有待办' }))]} />}
    {task ? <small>验收通过后完成此待办。结束委托会保留未完成的待办。</small> : <textarea aria-label="项目目标" placeholder="希望负责人持续关注什么？例如，找出当前版本发布前缺少的验证。" maxLength={1200}
      value={objective} onChange={e => setObjective(e.target.value)} rows={3} required />}
    <div className="pw-row">
      <Select label="项目负责人" size="sm" value={agentId} onChange={v => { setAgent(v); setRecipient('new') }} options={options} />
      <Select label="自主等级" size="sm" value={mode} options={modes} onChange={v => { setMode(v); setDevelop(false); setAutoApply(false) }} menuMinWidth={268} />
      <button className="pw-main" disabled={!ready}>设立目标</button>
    </div>
    <Recipient projectId={projectId} agentId={agentId} value={reportSession} choose={setRecipient} />
    {canDevelop && (workspace?.enabled
      ? <Switch size="sm" checked={develop} onChange={v => { setDevelop(v); setAutoApply(false) }} label="委托 Coding Agent 开发与测试" />
      : <small>绑定可用的 IDE 工作目录后，可委托 Coding Agent 开发。</small>)}
    {coding ? <div className="pw-code">
      <strong>{workspace?.workspaceName} / {workspace?.directory || '.'}</strong>
      {repo ? <>
        <label>固定测试命令
          <textarea aria-label="固定测试命令" value={fixed || command} readOnly={!!fixed} required rows={2} maxLength={16000}
            placeholder="例如 npm test" onChange={e => setCommand(e.target.value)} />
        </label>
        <small>允许在此工作空间的 IDE 副本中读写代码并运行上述命令。测试会执行项目代码，请使用可信、隔离的环境。开启负责人心跳后可自动推进。</small>
        {mode === 'D' && <Switch size="sm" checked={autoApply} onChange={setAutoApply} label="允许将通过测试和审查的变更自动应用到工作目录" />}
        <small>{autoApply ? '删除、二进制、可执行文件或差异截断仍需你确认。' : '每次应用前都等你批准。'}不会自动提交或推送。</small>
      </> : <small>{repos.loading ? '正在核对 IDE 配置…' : repos.error || '工作目录不可用，请检查 IDE 绑定。'}</small>}
    </div> : <small>{modes.find(m => m.value === mode)?.description} 仅读取本项目说明、文档和你的项目待办标题，交付分析报告。开启成员心跳后自动推进，也可手动运行。</small>}
  </form>
}

function CodeLinks({ board, itemId, latest }: { board: WorkBoard; itemId?: number; latest?: boolean }) {
  const coding = board.coding
  if (!coding) return null
  const runs = latest ? board.runs?.slice(0, 1) : board.runs
  return runs?.filter(r => itemId === undefined || r.itemId === itemId).map(r =>
    <a className="pw-run" key={r.runId} href={codingHref({ projectId: coding.repositoryId, globalProjectId: board.goal.projectId, runId: r.runId })}>
      <span>{r.itemId == null ? 'IDE 巡检记录' : '在 IDE 查看变更'} · {(r.artifactHash || r.runId).slice(0, 10)} <ArrowRight size={13} /></span>
      {r.validation && <small>{r.validation === 'PASSED' ? '测试通过' : r.validation === 'NOT_RUN' ? '未测试' : '测试未通过'}
        {r.verdict && (r.verdict === 'pass' ? ' · 审查通过' : r.verdict === 'revise' ? ' · 退回' : ' · 待决定')}</small>}
    </a>)
}

function Deliveries({ board }: { board: WorkBoard }) {
  return <>
    {board.items.map((item, index) => <details key={item.id} open={index === 0 && board.goal.phase !== 'done'}>
      <summary><b>{board.coding && item.status === 'ready' ? '待开发' : status[item.status]}</b> {item.title}</summary>
      {item.todoId && <a className="pw-run" href={workTasksHref(board.goal.projectId, item.todoId)}>查看待办 <ArrowRight size={13} /></a>}
      <p>{item.reason}</p>
      <ol>{item.plan.split('\n').map((line, i) => <li key={i}>{line}</li>)}</ol>
      <small>验收标准 · {item.criteria}</small>
      {item.report && <><h4>{board.coding ? '开发记录' : '分析报告'}</h4><p>{item.report}</p><small>依据 · {item.evidence}</small></>}
      <CodeLinks board={board} itemId={item.id} />
      {item.review && <><h4>验收意见{item.revisions > 0 && ' · 退回 ' + item.revisions + ' 次'}</h4><p>{item.review}</p></>}
    </details>)}
    {(board.attempts.length > 0 || board.decisions.some(d => d.answer)) && <details>
      <summary>执行与决策记录</summary>
      {board.decisions.filter(d => d.answer).map(d => <p key={d.id}>{d.question} · {answers[d.answer!]} {d.note || d.recommendation}</p>)}
      <CodeLinks board={board} />
      {board.attempts.map((a, i) => <small key={i}>{stamp(a.startedAt)} · {(board.coding ? codePhase : phase)[a.phase]} · {status[a.status]} {a.taskId && '#' + a.taskId}</small>)}
    </details>}
  </>
}

function CurrentGoal({ board, busy, submit }: {
  board: WorkBoard; busy: boolean; submit: (action: () => Promise<WorkGoal>) => void
}) {
  const { goal, agent, automatic } = board
  const pending = board.decisions.find(d => !d.answer)
  const [routing, setRouting] = useState(false)
  const [note, setNote] = useState('')
  const { confirm, dialog } = useConfirmDialog()
  const act = (what: string) => submit(() => actOnGoal(goal, what,
    ['approve', 'redirect', 'end'].includes(what) ? pending?.id : undefined, what === 'redirect' ? note.trim() : undefined))
  return <>
    <div className="pw-row"><strong>{goal.objective}</strong><b>{state(goal, !!board.coding)}</b></div>
    <small>{agent} · {modes.find(m => m.value === goal.mode)?.label} {goal.sourceSession && ' · 转自会话待办'} · {automatic || '已启用心跳'}</small>
    <div className="pw-row">
      {board.channel?.valid ? <a className="pw-run" href={'#/?workChat=' + encodeURIComponent(board.channel.sessionId)}>
        汇报会话 · {board.channel.title || '未命名会话'} <ArrowRight size={13} />
      </a> : <small>{board.channel ? '汇报会话已失效，请重新选择' : '仅在看板汇报'}</small>}
      <button type="button" disabled={busy || goal.busy} onClick={() => setRouting(v => !v)}>{routing ? '取消' : '设置汇报'}</button>
    </div>
    {routing && <Recipient projectId={goal.projectId} agentId={goal.agentId} value={board.channel?.valid ? board.channel.sessionId : ''}
      disabled={busy || goal.busy} choose={id => { setRouting(false); submit(() => routeWork(goal, id)) }} />}
    {board.coding && <div className="pw-code">
      <strong>Coding Agent · {board.coding.autoApply ? '已授权自动应用' : '应用前需批准'}</strong>
      <small>固定测试命令 · <code>{board.coding.command}</code></small>
      {board.runs?.[0]?.itemId == null && <CodeLinks board={board} latest />}
    </div>}
    {goal.direction && <small>当前方向 · {goal.direction}</small>}
    {!goal.paused && goal.nextAt > goal.updatedAt && <small>下次复查 · {stamp(goal.nextAt)}</small>}
    {goal.error && <p role="alert">{goal.error}</p>}
    <Deliveries board={board} />
    {pending && <div className="pw-decision">
      <strong>{pending.question}</strong>
      <p>{pending.recommendation}</p>
      <textarea aria-label="调整方向" placeholder="也可以写下新的方向…" rows={2} maxLength={1200} value={note} onChange={e => setNote(e.target.value)} />
      <div className="pw-row">
        <button disabled={busy || !!note.trim()} className="pw-main" onClick={() => act('approve')}>{approvalLabels[pending.kind]}</button>
        <button disabled={busy || !note.trim()} onClick={() => act('redirect')}>调整方向</button>
      </div>
      <small>未答复时保持等待。{pending.kind === 'apply' ? '批准后将尝试写入工作目录，若负责人忙碌可稍后立即推进。' : automatic ? '答复后可手动推进。' : '答复后由心跳继续。'}</small>
    </div>}
    <div className="pw-row">
      {!pending && !goal.paused && <button className="pw-main" disabled={busy || goal.busy} onClick={() => act('run')}>
        <Play size={14} />{goal.busy ? '正在推进' : board.coding && goal.phase === 'verify' ? '应用已批准版本' : '立即推进'}</button>}
      {!pending && <button disabled={busy} onClick={() => act(goal.paused ? 'resume' : 'pause')}>
        {goal.paused ? <Play size={14} /> : <Pause size={14} />}{goal.paused ? '恢复' : '暂停'}</button>}
      {goal.paused && board.coding && !pending && <button disabled={busy} onClick={async () => {
        if (await confirm({ title: '从当前代码重新规划', description: '保留 IDE 记录，放下未完成的变更。已应用的文件会保留。', confirmLabel: '重新规划' })) act('replan')
      }}>重新规划</button>}
      <button disabled={busy} className="pw-end" onClick={async () => {
        if (await confirm({ title: '结束目标', description: '结束当前委托并放下未完成事项？已有交付与 IDE 记录会保留。', confirmLabel: '结束目标' })) act('end')
      }}>结束目标</button>
    </div>
    {dialog}
  </>
}

export default function ProjectWork({ projectId, enabled, workspace }: { projectId: string; enabled: boolean; workspace?: ProjectWorkspaceBinding }) {
  const load = useCallback((signal: AbortSignal) => readWork(projectId, signal), [projectId])
  const { data, error, refresh } = useWork(projectId, load, b => b.goal.busy)
  const [adding, setAdding] = useState(false)
  const [busy, setBusy] = useState(false)
  const [failure, setFailure] = useState('')
  const current = data?.find(b => b.goal.phase !== 'done')
  const submit = async (action: () => Promise<WorkGoal>) => {
    if (busy) return
    setBusy(true)
    setFailure('')
    try { await action(); setAdding(false) }
    catch (e) { setFailure(todoError(e)) }
    finally { setBusy(false); refresh() }
  }
  if (!enabled && !data?.length) return null
  return <section className="pw-section" aria-label="目标与自主推进">
    <div className="pw-row">
      <h3><Compass size={17} />目标与自主推进</h3>
      <button title="刷新进展" aria-label="刷新进展" onClick={refresh}><RefreshCw size={14} /></button>
      {!current && enabled && data && <button onClick={() => setAdding(!adding)} disabled={busy}>
        {!adding && <Plus size={14} />}{adding ? '取消' : '设立目标'}</button>}
    </div>
    {(error || failure) && <p role="alert">{failure || error}</p>}
    {current ? <CurrentGoal key={current.goal.id + '-' + current.decisions[0]?.id} board={current} busy={busy} submit={submit} />
      : adding ? <NewGoal key={workspace?.repositoryId} workspace={workspace} projectId={projectId} busy={busy} onCreate={submit} />
        : enabled && data && <small>让负责人主动发现需求、制定计划，交付分析报告或代码变更。</small>}
    {data?.filter(b => b.goal.phase === 'done').map(b => <details key={b.goal.id}>
      <summary>已结束 · {b.goal.objective}</summary><Deliveries board={b} />
    </details>)}
  </section>
}
