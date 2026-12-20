import { useCallback, useState } from 'react'
import { ChevronDown, Link2Off } from 'lucide-react'
import { sessionSteps } from '../../api/client'
import { createGoal } from '../../api/projectWork'
import {
  createSessionTodo, getTodoOverview, linkSessionTodo, promoteStep, sessionTodos, transitionTodo, unlinkSessionTodo,
  type TodoItem,
} from '../../api/todo'
import { Select } from '../../components/Select'
import { isOpen, todoError, todoStateLabel } from '../todo/format'
import { useTodoResource } from '../todo/useTodoResource'
import { workProjectsHref, workTasksHref } from '../todo/workRoutes'
import type { ConfirmChatAction } from './useChatConfirmation'

const steps = { done: '完成', pending: '待执行', in_progress: '执行中', failed: '失败' }

export default function SessionTasks({ id, projectId, agentId, canDelegate, temporary, revision, confirmAction, run }: {
  id: string; projectId: string; agentId: string; canDelegate: boolean; temporary: boolean
  revision: number; confirmAction: ConfirmChatAction; run: (action: () => Promise<string>) => Promise<void>
}) {
  const [title, setTitle] = useState('')
  const [linking, setLinking] = useState(false)
  const [retry, setRetry] = useState(0)
  const load = useCallback((signal: AbortSignal) => sessionTodos(id, signal), [id])
  const plan = useCallback((signal: AbortSignal) => sessionSteps(id, signal), [id])
  const choices = useCallback((signal: AbortSignal) => getTodoOverview(projectId, signal), [projectId])
  const tasks = useTodoResource(temporary ? null : id, revision + retry, load)
  const execution = useTodoResource(id, revision + retry, plan)
  const options = useTodoResource(!temporary && linking ? id : null, revision + retry, choices)
  const rows = tasks.data ?? []
  const available = options.data?.items.filter(t => isOpen(t) && !rows.some(row => row.id === t.id)) ?? []
  const submit = (change: () => Promise<string>) => void run(async () => {
    try { return await change() } catch (error) { return todoError(error) }
  })
  const assign = async (task: TodoItem) => {
    if (!await confirmAction({ title: '委托项目推进', description: task.title,
      note: '负责人按 A 级提出计划，在本会话等你采纳。验收通过后会完成这条待办。', confirmLabel: '委托推进' })) return
    submit(async () => {
      await createGoal({ projectId, agentId, mode: 'A', objective: task.title, sessionId: id,
        todoId: task.id, todoVersion: task.version })
      return '已委托项目推进，进展将在这里汇报。'
    })
  }
  const add = () => {
    if (!title.trim()) return
    submit(async () => {
      await createSessionTodo(id, title.trim(), projectId || null)
      setTitle('')
      return '已添加待办'
    })
  }
  const error = tasks.error || execution.error || options.error
  const StepList = temporary ? 'div' : 'details'
  const count = temporary ? execution.data?.length : rows.filter(isOpen).length
  return <details className="session-tasks">
    <summary>{temporary ? '临时执行步骤' : '会话待办'}
      <small>{error ? '读取失败' : count ? count + (temporary ? ' 步' : ' 项未完成') : ''}</small>
      <ChevronDown size={15} />
    </summary>
    <div className="session-content">
      {!temporary && <>
        <div className="session-row">
          <input aria-label="新建会话待办" placeholder="新建会话待办" maxLength={160} value={title}
            onChange={e => setTitle(e.target.value)} onKeyDown={e => {
              if (e.key === 'Enter' && !e.nativeEvent.isComposing) {
                e.preventDefault()
                add()
              }
            }} />
          <button type="button" className="primary" disabled={!title.trim()} onClick={add}>添加</button>
        </div>
        {linking ? <div className="session-row">
          <Select label="选择已有待办" size="sm" className="session-select" searchable value=""
            options={[{ value: '', label: options.loading ? '正在读取…' : available.length ? '选择已有待办' : '暂无可关联的待办' },
              ...available.map(t => ({ value: t.id, label: t.title, description: t.projectName || undefined }))]}
            onChange={value => { if (value) submit(async () => {
              await linkSessionTodo(id, value)
              setLinking(false)
              return '已关联待办'
            }) }} />
          <button type="button" onClick={() => setLinking(false)}>取消</button>
        </div> : <div className="session-row session-row--split">
          <button type="button" onClick={() => setLinking(true)}>关联已有待办</button>
          <a className="session-work-link" href={workTasksHref(projectId)}>查看看板 ↗</a>
        </div>}
        {tasks.loading && !tasks.data && <p>正在读取待办…</p>}
        {rows.map(task => <div className="session-task" key={task.id}>
          <span data-status={task.state}>{todoStateLabel[task.state]}</span>
          <div>
            <a href={workTasksHref(task.projectId || '', task.id)}>{task.title}</a>
            {task.plannedOn && <p>计划 {task.plannedOn}</p>}
            <div className="session-row">
              {task.activeGoalId ? <a className="session-work-link" href={workProjectsHref(task.projectId || '')}>查看项目推进 ↗</a> :
                <button type="button" onClick={() => submit(async () => {
                  await transitionTodo(task, isOpen(task) ? 'complete' : 'reopen')
                  return isOpen(task) ? '待办已完成' : '待办已重新打开'
                })}>{isOpen(task) ? '完成' : '重新打开'}</button>}
              {canDelegate && task.projectId === projectId && isOpen(task) && !task.activeGoalId &&
                <button type="button" onClick={() => void assign(task)}>委托项目推进</button>}
              <button type="button" title="仅从本会话移除，保留看板待办" aria-label={`解除关联：${task.title}`}
                onClick={() => submit(async () => {
                  await unlinkSessionTodo(id, task.id)
                  return '已解除关联，待办仍保留在看板中。'
                })}><Link2Off size={14} /></button>
            </div>
          </div>
        </div>)}
      </>}
      {error && <button type="button" onClick={() => setRetry(n => n + 1)}>读取失败，重试</button>}
      {!!execution.data?.length && <StepList>
        {!temporary && <summary>执行步骤 · {execution.data.length}<ChevronDown size={14} /></summary>}
        {execution.data.map(step => <div className="session-task" key={step.id}>
          <span data-status={step.status}>{steps[step.status as keyof typeof steps] ?? step.status}</span>
          <div>{step.content}{step.note && <p>{step.note}</p>}
            {!temporary && !step.todoId && step.status !== 'done' &&
              <button type="button" onClick={() => submit(async () => {
                await promoteStep(id, step.id)
                return '已加入待办'
              })}>加入待办</button>}
          </div>
        </div>)}
      </StepList>}
      {temporary && !execution.data?.length && <p>此对话仅保留临时执行步骤。</p>}
    </div>
  </details>
}
