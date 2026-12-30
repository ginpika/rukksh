import type { ChatToolActivity, TraceSegment } from '../../api/client'
import type { ChatMsg } from '../../components/chatLive'

type Outcome = NonNullable<TraceSegment['outcome']>
export type ActionStep = {
  trace: TraceSegment
  ordinal: number
  active?: ChatToolActivity
  target?: string
  command?: string
}
export type ActionGroup = {
  purpose: string
  status: Outcome | 'running' | 'recorded'
  steps: ActionStep[]
  reply: ChatMsg
  startedAtMs?: number
  durationMs?: number
}

const statusText: Record<ActionGroup['status'], string> = {
  running: '正在', done: '', failed: '有步骤失败', denied: '操作受限',
  uncertain: '结果待确认', cancelled: '已停止', recorded: '',
}

export function formatActionDuration(ms?: number | null, running = false): string {
  if (ms == null || !Number.isFinite(ms) || ms < 0) return ''
  const totalSeconds = Math.floor(ms / 1000)
  if (totalSeconds === 0) return running ? '0 秒' : '不足 1 秒'
  if (totalSeconds < 60) return `${totalSeconds} 秒`
  const minutes = Math.floor(totalSeconds / 60)
  const seconds = totalSeconds % 60
  return seconds ? `${minutes} 分 ${seconds} 秒` : `${minutes} 分`
}

export function actionLabel(group: ActionGroup, nowMs?: number): string {
  const prefix = statusText[group.status]
  const heading = prefix
    ? prefix + (group.status === 'running' ? '' : ' · ') + group.purpose
    : group.purpose
  const elapsed = group.status === 'running' && group.startedAtMs != null && nowMs != null
    ? Math.max(0, nowMs - group.startedAtMs)
    : group.durationMs
  const duration = formatActionDuration(elapsed, group.status === 'running')
  return duration ? `${heading} · ${duration}` : heading
}

function readArgs(raw: string | null) {
  if (!raw || raw.length > 32000) return {}
  try {
    const value = JSON.parse(raw)
    if (value && typeof value === 'object') return value as Record<string, unknown>
  } catch { /* Legacy traces can contain plain text. */ }
  return {}
}

function legacyCommandLabel(command: unknown) {
  if (typeof command !== 'string') return
  return command.trim().match(/^(?:git (?:status|diff|log|show|branch)|(?:npm|pnpm|yarn) (?:run )?(?:test|build|lint)|(?:mvn|cargo|go) (?:test|build|check)|rg|ls|cat|pwd|find|grep|sed|head|tail|wc|pytest|tsc)(?=\s|$)/)?.[0]
}

function commandPreview(command: unknown) {
  if (typeof command !== 'string') return
  const singleLine = command.replace(/\s+/g, ' ').trim()
  return singleLine || undefined
}

function rawCommand(command: unknown) {
  if (typeof command !== 'string') return
  const trimmed = command.trim()
  return trimmed || undefined
}

function targetOf(step: TraceSegment) {
  if (step.name === 'run_command') return commandPreview(readArgs(step.args).command)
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
    if (typeof id === 'number' && Number.isSafeInteger(id) && id > 0) return '#' + id
  }
  if (step.name === 'fetch_web' || step.name === 'web_browser') {
    try {
      const rawUrl = readArgs(step.args).url
      if (typeof rawUrl === 'string') {
        const url = new URL(rawUrl)
        if (/^https?:$/.test(url.protocol) && !url.username && !url.password) return url.hostname
      }
    } catch { /* Browser actions do not always navigate. */ }
  }
}

const TOOL_LABELS: Record<string, string> = {
  read_file: '读取文件',
  apply_patch: '编辑文件',
  edit_file: '编辑文件',
  write_file: '写入文件',
  git_diff: '查看代码改动',
  run_command: '执行命令',
  list_terminals: '查看工作空间',
  search_web: '搜索网页',
  fetch_web: '浏览网页',
  web_browser: '操作网页',
  read_web_snapshot: '阅读网页快照',
  search_documents_by_title: '查找文档',
  search_vector_chunks: '检索资料',
  read_document: '阅读文档',
  read_context_source: '回读资料',
  search_conversations: '搜索历史对话',
  read_conversation: '查阅对话原文',
  reference_conversation: '引用对话原文',
  read_client_environment: '查看设备信息',
  recall_memory: '检索记忆',
  update_memory: '更新记忆',
  forget_memory: '遗忘记忆',
  delegate_subagent: '分派子任务',
  read_subagent_run: '查看子任务结果',
  set_turn_steps: '更新执行步骤',
  write_todos: '更新执行步骤',
  read_personal_todos: '查看待办',
  manage_personal_todos: '更新待办',
  list_work_projects: '查找项目',
  read_work_project: '读取项目资料',
  create_work_project: '创建项目',
  update_work_project: '更新项目资料',
  set_work_project_members: '更新项目成员',
  bind_work_project_workspace: '绑定项目工作目录',
  save_work_project_document: '保存项目文档',
  manage_scene: '切换副本窗口',
  coding_task: '处理编程任务',
  load_tools: '加载扩展工具',
  now: '获取当前时间',
  roll_dice: '掷骰子',
}

function concreteToolTitle(step: ActionStep) {
  const name = step.trace.name ?? ''
  const base = TOOL_LABELS[name] ?? (name || '调用工具')
  if (name === 'read_file' || name === 'read_document' || name === 'fetch_web' || name === 'web_browser') {
    return step.target ? `${base} ${step.target}` : base
  }
  return base
}

function category(step: ActionStep) {
  const name = step.trace.name ?? ''
  if (name === 'run_command') {
    const label = legacyCommandLabel(readArgs(step.trace.args).command)
    if (/test|build|lint|check|tsc/.test(label ?? '')) return '验证构建与测试'
    return label ? '检查工作区与代码' : '执行工作区命令'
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

function isContinuationPurpose(text: string) {
  const normalized = text.trim().replace(/[。！!，,.;；:：]+$/, '').trim()
  return normalized === '继续' || normalized.toLowerCase() === 'continue'
}

function plannedPurpose(step: TraceSegment) {
  const args = readArgs(step.args)
  const items = args.steps ?? args.todos
  const item = Array.isArray(items) && items.find(entry => entry && typeof entry === 'object' && (entry as { status?: string }).status === 'in_progress')
  return shortPurpose((item as { content?: unknown } | undefined)?.content)
}

function groupStatus(group: ActionGroup, last: boolean): ActionGroup['status'] {
  const { reply, steps } = group
  if (last && reply.stopped) return 'cancelled'
  if (steps.some(step => step.active) || (last && reply.streaming && !reply.content.trim())) return 'running'
  const problem = steps.find(step => step.trace.outcome && step.trace.outcome !== 'done')
  if (problem) return problem.trace.outcome!
  return steps.every(step => step.trace.outcome === 'done') ? 'done' : 'recorded'
}

function computeTiming(steps: ActionStep[]): { startedAtMs?: number; durationMs?: number } {
  let minStart: number | undefined
  let maxEnd: number | undefined
  let allHaveEnd = true
  for (const { trace } of steps) {
    const start = trace.startedAtMs
    const duration = trace.durationMs
    if (typeof start === 'number' && Number.isFinite(start)) {
      minStart = minStart == null ? start : Math.min(minStart, start)
    }
    if (typeof start === 'number' && Number.isFinite(start)
      && typeof duration === 'number' && Number.isFinite(duration)) {
      const end = start + Math.max(0, duration)
      maxEnd = maxEnd == null ? end : Math.max(maxEnd, end)
    } else {
      allHaveEnd = false
    }
  }
  if (minStart != null && maxEnd != null && allHaveEnd) {
    return { startedAtMs: minStart, durationMs: Math.max(0, maxEnd - minStart) }
  }
  if (minStart != null) {
    return { startedAtMs: minStart }
  }
  if (steps.length && steps.every(({ trace }) => typeof trace.durationMs === 'number' && Number.isFinite(trace.durationMs))) {
    return { durationMs: steps.reduce((sum, { trace }) => sum + Math.max(0, trace.durationMs ?? 0), 0) }
  }
  return {}
}

// New records declare purpose directly on execution tools; speak is independent and never splits a phase.
function groupWithToolPurpose(reply: ChatMsg, updates: ChatMsg[]) {
  const result: { before: ChatMsg; group: ActionGroup }[] = []
  let cursor = 0, ordinal = 0
  let currentPurpose = ''
  let planPurpose = ''
  let batch: ActionStep[] = []
  let lastSpeakBefore: ChatMsg | null = null
  const finish = (before: ChatMsg) => {
    if (!batch.length) return
    result.push({
      before,
      group: { purpose: currentPurpose || concreteToolTitle(batch[0]), steps: batch, reply, status: 'recorded' },
    })
    batch = []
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
        if (batch.length && !lastSpeakBefore) lastSpeakBefore = updates[next]
        cursor = next + 1
      }
      continue
    }
    const args = trace.name === 'run_command' ? readArgs(trace.args) : undefined
    const step: ActionStep = {
      trace,
      ordinal: index,
      target: targetOf(trace),
      command: args ? rawCommand(args.command) : undefined,
    }
    if ((!trace.outcome || trace.outcome === 'done') && (trace.name === 'set_turn_steps' || trace.name === 'write_todos')) {
      const plan = plannedPurpose(trace)
      if (plan) planPurpose = plan
    }
    const rawPurpose = shortPurpose(trace.purpose)
    const explicit = rawPurpose && !isContinuationPurpose(rawPurpose) ? rawPurpose : ''
    if (explicit) {
      if (batch.length && explicit !== currentPurpose) {
        finish(lastSpeakBefore ?? reply)
      }
      lastSpeakBefore = null
      currentPurpose = explicit
    } else if (batch.length) {
      lastSpeakBefore = null
    } else {
      currentPurpose = currentPurpose || planPurpose || concreteToolTitle(step)
    }
    batch.push(step)
  }
  finish(reply)
  return result
}

// Legacy records relied on speak.purpose, plan updates, and fixed tool categories.
function groupLegacyReply(reply: ChatMsg, updates: ChatMsg[]) {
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
    const args = trace.name === 'run_command' ? readArgs(trace.args) : undefined
    const step: ActionStep = {
      trace,
      ordinal: index,
      target: targetOf(trace),
      command: args ? rawCommand(args.command) : undefined,
    }
    if (!explicit && (!trace.outcome || trace.outcome === 'done') && (trace.name === 'set_turn_steps' || trace.name === 'write_todos')) {
      const plan = plannedPurpose(trace)
      if (plan && plan !== purpose) { finish(reply); purpose = plan }
    }
    const previous = batch.at(-1)
    if (!purpose && previous && previous.trace.round !== trace.round && category(previous) !== category(step)) finish(reply)
    batch.push(step)
  }
  finish(reply)
  return result
}

function groupReply(reply: ChatMsg, updates: ChatMsg[], active: ChatToolActivity[]) {
  const usesToolPurpose = (reply.trace ?? []).some(trace =>
    trace.type === 'tool' && trace.name !== 'speak' && trace.name !== 'express'
    && (trace.purpose != null || trace.startedAtMs != null || trace.durationMs != null))
  const result = usesToolPurpose ? groupWithToolPurpose(reply, updates) : groupLegacyReply(reply, updates)
  const candidates = active.length ? result.flatMap(entry => entry.group.steps) : []
  for (const tool of active) {
    if (tool.name === 'speak' || tool.name === 'express') continue
    const step = candidates.findLast(item => !item.active && item.trace.callId === tool.callId)
      ?? candidates.findLast(item => !item.active && !item.trace.callId && item.trace.name === tool.name)
    if (step) step.active = tool
  }
  for (const entry of result) {
    const timing = computeTiming(entry.group.steps)
    entry.group.startedAtMs = timing.startedAtMs
    entry.group.durationMs = timing.durationMs
    entry.group.status = groupStatus(entry.group, entry === result.at(-1) && entry.before === reply)
  }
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
