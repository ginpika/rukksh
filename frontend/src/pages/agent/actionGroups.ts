import type { ChatToolActivity, TraceSegment } from '../../api/client'
import type { ChatMsg } from '../../components/chatLive'

type Outcome = NonNullable<TraceSegment['outcome']>
export type ActionStep = {
  trace: TraceSegment
  ordinal: number
  active?: ChatToolActivity
  target?: string
}
export type ActionGroup = {
  purpose: string
  status: Outcome | 'running' | 'recorded'
  steps: ActionStep[]
  reply: ChatMsg
}

const statusText = {
  running: '正在', done: '已完成', failed: '有步骤失败', denied: '操作受限',
  uncertain: '结果待确认', cancelled: '已停止', recorded: '',
}

export function actionLabel(group: ActionGroup) {
  const prefix = statusText[group.status]
  if (!prefix) return group.purpose
  return prefix + (group.status === 'running' ? '' : ' · ') + group.purpose
}

function readArgs(raw: string | null) {
  if (!raw || raw.length > 32000) return {}
  try {
    const value = JSON.parse(raw)
    if (value && typeof value === 'object') return value
  } catch { /* Legacy traces can contain plain text. */ }
  return {}
}

// Only short, public identifiers go to the default view. Never display raw commands or tool output.
function commandLabel(command: unknown) {
  if (typeof command !== 'string') return
  return command.trim().match(/^(?:git (?:status|diff|log|show|branch)|(?:npm|pnpm|yarn) (?:run )?(?:test|build|lint)|(?:mvn|cargo|go) (?:test|build|check)|rg|ls|cat|pwd|find|grep|sed|head|tail|wc|pytest|tsc)(?=\s|$)/)?.[0]
}

function targetOf(step: TraceSegment) {
  if (step.name === 'run_command') return commandLabel(readArgs(step.args).command)
  if (step.name === 'read_file') {
    const args = readArgs(step.args)
    const path = args.path ?? args.file_path ?? args.filePath
    if (typeof path === 'string') {
      const name = path.split(/[\\/]/).at(-1)
      if (name && /^[\p{L}\p{N}_. -]{1,80}$/u.test(name)) return name
    }
  }
  if (step.name === 'read_document') {
    const id = readArgs(step.args).doc_id
    if (Number.isSafeInteger(id) && id > 0) return '#' + id
  }
  if (step.name === 'fetch_web' || step.name === 'web_browser') {
    try {
      const url = new URL(readArgs(step.args).url)
      if (/^https?:$/.test(url.protocol) && !url.username && !url.password) return url.hostname
    } catch { /* Browser actions do not always navigate. */ }
  }
}

function category(step: ActionStep) {
  const name = step.trace.name ?? ''
  if (name === 'run_command') {
    if (/test|build|lint|check|tsc/.test(step.target ?? '')) return '验证构建与测试'
    return step.target ? '检查工作区与代码' : '执行工作区命令'
  }
  if (/patch|edit_file|write_file/.test(name)) return '修改项目文件'
  if (/file|terminal|git_|directory/.test(name)) return '检查工作区与代码'
  if (/todo|turn_steps/.test(name)) return '整理待办与执行计划'
  if (/web|browser/.test(name)) return '查找并核对网页资料'
  if (/conversation|context_source|memory/.test(name)) return '回顾对话与相关记录'
  if (/project/.test(name)) return /read|list/.test(name) ? '核对项目信息' : '更新项目资料'
  if (/document|vector|search/.test(name)) return '检索参考资料'
  if (/subagent/.test(name)) return '协调子任务'
  if (name === 'read_client_environment') return '核对当前设备环境'
  if (name === 'request_user_input') return '确认下一步选择'
  return '处理会话任务'
}

function summarize(steps: ActionStep[]) {
  const purposes = Array.from(new Set(steps.map(category)))
  if (purposes.length === 1) return purposes[0]
  if (purposes.includes('修改项目文件') && purposes.includes('验证构建与测试')) return '修改并验证项目文件'
  if (purposes.includes('整理待办与执行计划')) return '核对资料并整理待办'
  return purposes.slice(0, 2).join('、')
}

function shortPurpose(text: unknown) {
  return typeof text === 'string' ? Array.from(text.trim().replace(/\s+/g, ' ')).slice(0, 48).join('') : ''
}

function plannedPurpose(step: TraceSegment) {
  const args = readArgs(step.args)
  const items = args.steps ?? args.todos
  const item = Array.isArray(items) && items.find(entry => entry?.status === 'in_progress')
  return shortPurpose(item?.content)
}

function groupStatus(group: ActionGroup, last: boolean): ActionGroup['status'] {
  const { reply, steps } = group
  if (last && reply.stopped) return 'cancelled'
  if (steps.some(step => step.active) || (last && reply.streaming && !reply.content.trim())) return 'running'
  const problem = steps.find(step => step.trace.outcome && step.trace.outcome !== 'done')
  if (problem) return problem.trace.outcome!
  return steps.every(step => step.trace.outcome === 'done') ? 'done' : 'recorded'
}

// A progress message is a separate chat row, while the ordered calls live on the final reply.
// Put each phase immediately before its next public update, retaining the original result ordinal.
function groupReply(reply: ChatMsg, updates: ChatMsg[], active: ChatToolActivity[]) {
  const result: { before: ChatMsg; group: ActionGroup }[] = []
  let cursor = 0, ordinal = 0
  let purpose = ''
  let explicit = false
  let batch: ActionStep[] = []
  const finish = (before: ChatMsg) => {
    if (!batch.length) return
    result.push({ before, group: { purpose: purpose || summarize(batch), steps: batch, reply, status: 'recorded' } })
    batch = []
  }
  const flush = (before: ChatMsg) => {
    // Earlier fallback batches in this phase precede the same update.
    for (let i = result.length - 1; i >= 0 && result[i].before === reply; i--) result[i].before = before
    finish(before)
  }
  for (const trace of reply.trace ?? []) {
    if (trace.type !== 'tool' || trace.name === 'express') continue
    const index = ordinal++
    if (trace.name === 'speak') {
      if (trace.outcome && trace.outcome !== 'done') continue
      const args = readArgs(trace.args)
      const text = typeof args.text === 'string' ? args.text.trim() : ''
      const next = updates.findIndex((row, i) => i >= cursor && row.content.trim() === text)
      if (next < 0 && trace.outcome !== 'done') continue
      if (next >= 0) {
        flush(updates[next])
        cursor = next + 1
      } else finish(reply)
      purpose = shortPurpose(args.purpose)
      explicit = !!purpose
      continue
    }
    const step = { trace, ordinal: index, target: targetOf(trace) }
    if (!explicit && (!trace.outcome || trace.outcome === 'done') && (trace.name === 'set_turn_steps' || trace.name === 'write_todos')) {
      const plan = plannedPurpose(trace)
      if (plan && plan !== purpose) { finish(reply); purpose = plan }
    }
    const previous = batch.at(-1)
    if (!purpose && previous && previous.trace.round !== trace.round && category(previous) !== category(step)) finish(reply)
    batch.push(step)
  }
  finish(reply)
  const candidates = active.length ? result.flatMap(entry => entry.group.steps) : []
  for (const tool of active) {
    if (tool.name === 'speak' || tool.name === 'express') continue
    const step = candidates.findLast(item => !item.active && item.trace.callId === tool.callId)
      ?? candidates.findLast(item => !item.active && !item.trace.callId && item.trace.name === tool.name)
    if (step) step.active = tool
  }
  for (const entry of result) entry.group.status = groupStatus(entry.group, entry === result.at(-1) && entry.before === reply)
  return result
}

export function actionTimeline(messages: ChatMsg[], active: ChatToolActivity[] = []) {
  const before = new Map<ChatMsg, ActionGroup[]>()
  const groups: ActionGroup[] = []
  let updates: ChatMsg[] = []
  for (const message of messages) {
    if (message.role === 'user' && message.kind !== 'steer') updates = []
    if (message.kind === 'progress') { updates.push(message); continue }
    if (message.role !== 'assistant' || message.kind) continue
    if (!message.trace?.length) { updates = []; continue }
    for (const entry of groupReply(message, updates, message.streaming ? active : [])) {
      const list = before.get(entry.before) ?? []
      list.push(entry.group)
      before.set(entry.before, list)
      groups.push(entry.group)
    }
    updates = []
  }
  return { before, groups }
}
