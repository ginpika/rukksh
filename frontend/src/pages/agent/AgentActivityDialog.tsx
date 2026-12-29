import { useCallback, useEffect, useState } from 'react'
import { Circle, CircleCheck, CircleDashed, CircleMinus, CircleX } from 'lucide-react'
import { sessionSteps } from '../../api/client'
import { sessionTodos } from '../../api/todo'
import { actionLabel, type ActionGroup } from './actionGroups'
import { chatScope } from '../../components/agentExpressions'
import LiveAgentAvatar, { type AvatarActivity } from '../../components/LiveAgentAvatar'
import { subscribeSessionEvents } from '../../components/sessionEvents'
import { todoStateLabel } from '../todo/format'
import { useTodoResource } from '../todo/useTodoResource'
import { describeTool } from './toolActivity'
import SessionDialog from './SessionDialog'

type Props = {
  sessionId: string | null
  temporary: boolean
  agentId: string
  agentName: string
  avatar?: string | null
  activity: AvatarActivity
  groups: ActionGroup[]
  onClose: () => void
}

const stepLabels: Record<string, string> = { done: '已完成', pending: '待执行', in_progress: '进行中', failed: '失败' }

function SessionTodos({ id, temporary }: { id: string; temporary: boolean }) {
  const [revision, setRevision] = useState(0)
  useEffect(() => subscribeSessionEvents(event => {
    if (event.sessionId === id && event.kind === 'todo') setRevision(n => n + 1)
  }), [id])
  const loadTodos = useCallback((signal: AbortSignal) => sessionTodos(id, signal), [id])
  const loadSteps = useCallback((signal: AbortSignal) => sessionSteps(id, signal), [id])
  const todos = useTodoResource(temporary ? null : id, revision, loadTodos)
  const steps = useTodoResource(id, revision, loadSteps)
  const tasks = todos.data ?? []
  const linked = new Set(tasks.map(task => task.id))
  const rows = [
    ...tasks.map(task => ({ key: task.id, title: task.title, state: task.state, label: todoStateLabel[task.state] })),
    ...(steps.data ?? []).filter(step => !step.todoId || !linked.has(step.todoId)).map(step => ({
      key: 'step:' + step.id, title: step.content, state: step.status, label: stepLabels[step.status] ?? step.status,
    })),
  ]
  return <>
    {!!rows.length && <ul>{rows.map(({ key, title, state, label }) => {
      const Icon = state === 'done' ? CircleCheck : state === 'dropped' ? CircleMinus : state === 'failed' ? CircleX
        : state === 'doing' || state === 'in_progress' ? CircleDashed : Circle
      return <li key={key} data-state={state}><Icon size={15} aria-hidden="true" />
        <span>{title}</span><small>{label}</small></li>
    })}</ul>}
    {todos.error || steps.error ? <p role="status">{rows.length ? '部分待办未能加载' : '待办加载失败'}</p>
      : !rows.length && <p>{todos.loading || steps.loading ? '正在读取待办…' : '暂无会话待办'}</p>}
  </>
}

export default function AgentActivityDialog({ sessionId, temporary, agentId, agentName, avatar, activity,
  groups, onClose }: Props) {
  const actions = groups.filter(({ reply }) => reply.agentId === undefined || reply.agentId === agentId)
    .slice(-5).reverse()
  return <SessionDialog className="agent-activity" label="Agent 动态" onClose={onClose}>
    <div className="agent-activity__profile">
      <LiveAgentAvatar size={72} agentId={agentId} avatar={avatar} direction="front" animateIdle
        activity={activity} scope={sessionId ? chatScope(sessionId) : null} />
      <h2>{agentName}</h2>
    </div>
    <section>
      <h3>最近动作</h3>
      {actions.length ? <ol>{actions.map((group, index) => {
        const { Icon } = describeTool(group.steps[0].trace.name)
        return <li key={index} data-state={group.status} className={group.status === 'running' ? 'is-running' : undefined}>
          <Icon size={15} aria-hidden="true" /><span>{actionLabel(group)}</span>
        </li>
      })}</ol> : <p>暂无最近动作</p>}
    </section>
    <section>
      <h3>会话待办</h3>
      {sessionId ? <SessionTodos id={sessionId} temporary={temporary} /> : <p>暂无会话待办</p>}
    </section>
  </SessionDialog>
}
