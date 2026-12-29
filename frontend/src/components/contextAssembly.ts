import type { RawContext, RawContextSegment, RawContextTurn } from '../api/client'

export type RawMsg = Record<string, unknown>
export type AssemblySegmentKind = 'system' | 'continuation' | 'reminder' | 'other'

/** 渲染单元：一个历史 Turn 或一段非 Turn 上下文（静态系统前缀 / 压缩交接 / 动态提醒 / 兜底其他消息） */
export type AssemblyItem =
  | { type: 'turn'; index: number; span: RawContextTurn; msgs: RawMsg[] }
  | { type: 'segment'; kind: AssemblySegmentKind; sources: string[]; msgs: RawMsg[] }

export type IndexedAssemblyGroup = {
  key: string
  title: string
  subtitle: string | null
  preview: string
  item: AssemblyItem
}

/** Turn 触发来源 → 展示标签；不在表内的原样显示 */
export const TURN_SOURCE_LABEL: Record<string, string> = {
  USER_INPUT: '用户提问',
  SUBAGENT_REPORT: '子代理回报',
  HEARTBEAT: '心跳',
  PLAN: '计划',
  SYSTEM: '系统',
}

/** Prefix-Stable 非 Turn 片段来源 → 展示标签；不在表内的原样显示 */
export const SEGMENT_SOURCE_LABEL: Record<string, string> = {
  system_base: '基础提示词',
  scene_role: '任务段约束',
  group_system: '群聊系统提示词',
  subagent_system: '子代理提示词',
  context_continuation: '历史压缩交接',
  group_compaction: '群聊压缩交接',
  memory_directives: '全局规则',
  memory: '相关记忆',
  local_knowledge: '知识库检索',
  active_subagents: '运行中子代理',
  todos: '待办与步骤',
  browser_tabs: '浏览器页面',
  cognitive_evolution: '演化经验',
  CodingProgressProvider: '编程进度',
  WorkChatContext: '项目工作卡',
  history_index: '历史证据索引',
  live_archive_index: '工具归档索引',
  dynamic_context: '动态上下文',
  group_memory: '群聊记忆',
  group_workspace: '群聊工作区',
}

const SEGMENT_KIND_TITLE: Record<AssemblySegmentKind, string> = {
  system: '系统提示词',
  continuation: '压缩交接',
  reminder: '动态上下文提醒',
  other: '其他消息',
}

const SEGMENT_KIND_SUBTITLE: Record<AssemblySegmentKind, string> = {
  system: '静态系统前缀',
  continuation: '历史压缩交接',
  reminder: '尾部动态注入',
  other: '未归类消息',
}

const CONTINUATION_SOURCES = new Set(['context_continuation', 'group_compaction'])
const REMINDER_OPEN_RE = /<context-reminder\b([^>]*)>/g
const SOURCE_ATTR_RE = /\bsource=(?:"([^"]+)"|'([^']+)')/

export function roleName(msg: RawMsg): string {
  return String(msg.role ?? '?')
}

export function hasToolCalls(msg: RawMsg): boolean {
  return Array.isArray(msg.tool_calls) && msg.tool_calls.length > 0
}

/** 压成单行并截断——用于摘要 / 预览，避免把多行正文塞进一行 */
export function clipText(text: string, max: number): string {
  const one = text.replace(/\s+/g, ' ').trim()
  return one.length > max ? `${one.slice(0, max)}…` : one
}

export function isContextReminderMessage(msg: RawMsg): boolean {
  return roleName(msg) === 'user'
    && typeof msg.content === 'string'
    && msg.content.trimStart().startsWith('<context-reminder')
}

export function extractReminderSources(text: string): string[] {
  const found: string[] = []
  const seen = new Set<string>()
  REMINDER_OPEN_RE.lastIndex = 0
  let match: RegExpExecArray | null
  while ((match = REMINDER_OPEN_RE.exec(text)) !== null) {
    const attr = SOURCE_ATTR_RE.exec(match[1] ?? '')
    const source = (attr?.[1] ?? attr?.[2] ?? '').trim()
    if (source && !seen.has(source)) {
      seen.add(source)
      found.push(source)
    }
  }
  return found
}

export function formatSegmentSources(sources: string[]): string[] {
  const out: string[] = []
  const seen = new Set<string>()
  for (const source of sources) {
    if (!source) continue
    const label = SEGMENT_SOURCE_LABEL[source] ?? source
    if (!seen.has(label)) {
      seen.add(label)
      out.push(label)
    }
  }
  return out
}

/** 折叠态摘要：一眼看出这条消息是什么（工具调用 / 上下文提醒 / 正文首句 / 结果长度） */
export function summarizeMessage(msg: RawMsg): string {
  const role = roleName(msg)
  const content = typeof msg.content === 'string' ? msg.content : ''
  const calls = Array.isArray(msg.tool_calls) ? msg.tool_calls : []
  const hasCot = typeof msg.reasoning_content === 'string' && msg.reasoning_content.length > 0
  if (calls.length > 0) {
    const names = calls.map((c) =>
      String((c as { function?: { name?: unknown } })?.function?.name ?? '?'),
    )
    return `调用 ${names.join('、')}${hasCot ? ' · 含思维链' : ''}`
  }
  if (role === 'tool') return `${content.length} 字${content ? ` · ${clipText(content, 70)}` : ''}`
  if (role === 'system') return `${content.length} 字`
  if (isContextReminderMessage(msg)) {
    const labels = formatSegmentSources(extractReminderSources(content))
    const detail = labels.length > 0 ? labels.join('、') : '动态上下文'
    return `${content.length} 字 · ${detail}`
  }
  return content ? clipText(content, 90) : '（空）'
}

function classifyReminder(msg: RawMsg): Extract<AssemblyItem, { type: 'segment' }> {
  const content = typeof msg.content === 'string' ? msg.content : ''
  const sources = extractReminderSources(content)
  if (sources.length > 0 && sources.every((source) => CONTINUATION_SOURCES.has(source))) {
    return { type: 'segment', kind: 'continuation', sources, msgs: [msg] }
  }
  return {
    type: 'segment',
    kind: 'reminder',
    sources: sources.length > 0 ? sources : ['dynamic_context'],
    msgs: [msg],
  }
}

/** 兼容未带后端 segments 的预览或异常空隙：按消息语义识别系统前缀、压缩交接与动态提醒 */
function classifyUncoveredMessages(msgs: RawMsg[]): AssemblyItem[] {
  const items: AssemblyItem[] = []
  let systemBuf: RawMsg[] = []
  let otherBuf: RawMsg[] = []

  const flushSystem = () => {
    if (systemBuf.length === 0) return
    items.push({ type: 'segment', kind: 'system', sources: ['system_base'], msgs: systemBuf })
    systemBuf = []
  }
  const flushOther = () => {
    if (otherBuf.length === 0) return
    items.push({ type: 'segment', kind: 'other', sources: [], msgs: otherBuf })
    otherBuf = []
  }

  for (const msg of msgs) {
    if (roleName(msg) === 'system') {
      flushOther()
      systemBuf.push(msg)
    } else if (isContextReminderMessage(msg)) {
      flushSystem()
      flushOther()
      items.push(classifyReminder(msg))
    } else {
      flushSystem()
      otherBuf.push(msg)
    }
  }
  flushSystem()
  flushOther()
  return items
}

/** 既无 segments 也无 turns 时的兼容粗分：不把 <context-reminder> 误判成用户提问 Turn */
function groupFallbackWithoutMetadata(messages: RawMsg[]): AssemblyItem[] {
  const items: AssemblyItem[] = []
  let currentTurn: RawMsg[] = []
  let systemBuf: RawMsg[] = []
  let otherBuf: RawMsg[] = []
  let turnNo = 0

  const flushTurn = () => {
    if (currentTurn.length === 0) return
    turnNo += 1
    items.push({
      type: 'turn',
      index: turnNo,
      span: { from: 0, to: 0, source: 'USER_INPUT', replyMessageId: null },
      msgs: currentTurn,
    })
    currentTurn = []
  }
  const flushSystem = () => {
    if (systemBuf.length === 0) return
    items.push({ type: 'segment', kind: 'system', sources: ['system_base'], msgs: systemBuf })
    systemBuf = []
  }
  const flushOther = () => {
    if (otherBuf.length === 0) return
    items.push({ type: 'segment', kind: 'other', sources: [], msgs: otherBuf })
    otherBuf = []
  }

  for (const msg of messages) {
    const role = roleName(msg)
    if (role === 'system') {
      flushTurn()
      flushOther()
      systemBuf.push(msg)
    } else if (isContextReminderMessage(msg)) {
      flushTurn()
      flushSystem()
      flushOther()
      items.push(classifyReminder(msg))
    } else if (role === 'user') {
      flushTurn()
      flushSystem()
      flushOther()
      currentTurn = [msg]
    } else if (currentTurn.length > 0) {
      currentTurn.push(msg)
    } else {
      flushSystem()
      otherBuf.push(msg)
    }
  }
  flushTurn()
  flushSystem()
  flushOther()
  return items
}

function normalizeSegmentKind(kind: string, msgs: RawMsg[]): AssemblySegmentKind {
  if (kind === 'system' || kind === 'continuation' || kind === 'reminder') return kind
  if (msgs.length > 0 && msgs.every((msg) => roleName(msg) === 'system')) return 'system'
  if (msgs.length > 0 && msgs.every(isContextReminderMessage)) return 'reminder'
  return 'other'
}

/**
 * 将请求体 messages 按后端返回的 Prefix-Stable segments（优先）或 turns 切成结构化展示单元。
 * 兼容旧接口或仅提供 { body, turns } 的测试夹具，且不再把动态上下文提醒误判为 Turn 或未分组消息。
 */
export function buildAssemblyItems(ctx: Pick<RawContext, 'body' | 'turns' | 'segments'>): AssemblyItem[] {
  const messages = (ctx.body.messages ?? []) as RawMsg[]
  const rawSegments = ctx.segments ?? []
  if (rawSegments.length > 0) {
    const valid: RawContextSegment[] = rawSegments
      .filter((seg) => seg.from >= 0 && seg.to > seg.from && seg.to <= messages.length)
      .sort((a, b) => a.from - b.from || a.to - b.to)
    const items: AssemblyItem[] = []
    let cursor = 0
    let turnNo = 0
    for (const seg of valid) {
      if (seg.from < cursor) continue
      if (seg.from > cursor) {
        items.push(...classifyUncoveredMessages(messages.slice(cursor, seg.from)))
      }
      const slice = messages.slice(seg.from, seg.to)
      if (seg.kind === 'turn') {
        turnNo += 1
        items.push({
          type: 'turn',
          index: turnNo,
          span: {
            from: seg.from,
            to: seg.to,
            source: seg.sources?.[0] ?? 'USER_INPUT',
            replyMessageId: seg.replyMessageId ?? null,
          },
          msgs: slice,
        })
      } else {
        items.push({
          type: 'segment',
          kind: normalizeSegmentKind(seg.kind, slice),
          sources: seg.sources ?? [],
          msgs: slice,
        })
      }
      cursor = seg.to
    }
    if (cursor < messages.length) {
      items.push(...classifyUncoveredMessages(messages.slice(cursor)))
    }
    return items
  }

  const turns = ctx.turns ?? []
  if (turns.length === 0) {
    return groupFallbackWithoutMetadata(messages)
  }

  const items: AssemblyItem[] = []
  let cursor = 0
  turns.forEach((turn, index) => {
    const from = Math.max(cursor, Math.min(turn.from, messages.length))
    const to = Math.max(from, Math.min(turn.to, messages.length))
    if (from > cursor) {
      items.push(...classifyUncoveredMessages(messages.slice(cursor, from)))
    }
    items.push({ type: 'turn', index: index + 1, span: turn, msgs: messages.slice(from, to) })
    cursor = to
  })
  if (cursor < messages.length) {
    items.push(...classifyUncoveredMessages(messages.slice(cursor)))
  }
  return items
}

function segmentTextChars(msgs: RawMsg[]): number {
  let total = 0
  for (const msg of msgs) {
    if (typeof msg.content === 'string') total += msg.content.length
  }
  return total
}

function buildSegmentMeta(
  item: Extract<AssemblyItem, { type: 'segment' }>,
): { subtitle: string | null; preview: string } {
  const labels = formatSegmentSources(item.sources)
  const chars = segmentTextChars(item.msgs)
  const charsText = chars > 0 ? `${chars.toLocaleString('en-US')} 字` : null
  if (item.kind === 'system') {
    const sourceText = labels.join('、')
    return {
      subtitle: [SEGMENT_KIND_SUBTITLE.system, sourceText].filter(Boolean).join(' · '),
      preview: [sourceText || SEGMENT_KIND_SUBTITLE.system, charsText].filter(Boolean).join(' · '),
    }
  }
  if (item.kind === 'continuation') {
    const extra = labels.filter((label) => label !== SEGMENT_KIND_SUBTITLE.continuation).join('、')
    return {
      subtitle: [SEGMENT_KIND_SUBTITLE.continuation, extra].filter(Boolean).join(' · '),
      preview: [SEGMENT_KIND_SUBTITLE.continuation, charsText].filter(Boolean).join(' · '),
    }
  }
  if (item.kind === 'reminder') {
    const sourceText = labels.join('、')
    return {
      subtitle: [SEGMENT_KIND_SUBTITLE.reminder, sourceText].filter(Boolean).join(' · '),
      preview: sourceText || (item.msgs[0] ? summarizeMessage(item.msgs[0]) : SEGMENT_KIND_SUBTITLE.reminder),
    }
  }
  return {
    subtitle: labels.length > 0 ? labels.join('、') : SEGMENT_KIND_SUBTITLE.other,
    preview: item.msgs[0] ? summarizeMessage(item.msgs[0]) : '',
  }
}

/** 生成调试页左侧索引与阅读器头部元数据（按最新/尾部优先倒序排列） */
export function indexAssemblyGroups(items: AssemblyItem[]): IndexedAssemblyGroup[] {
  const totals: Record<AssemblySegmentKind, number> = {
    system: 0,
    continuation: 0,
    reminder: 0,
    other: 0,
  }
  for (const item of items) {
    if (item.type === 'segment') totals[item.kind] += 1
  }
  const counts: Record<AssemblySegmentKind, number> = {
    system: 0,
    continuation: 0,
    reminder: 0,
    other: 0,
  }

  return items.map((item): IndexedAssemblyGroup => {
    if (item.type === 'turn') {
      const reply = item.span.replyMessageId
      return {
        item,
        key: reply === null ? `turn:${item.index}` : `reply:${reply}`,
        title: `Turn ${item.index}`,
        subtitle: TURN_SOURCE_LABEL[item.span.source] ?? item.span.source,
        preview: item.msgs[0] ? summarizeMessage(item.msgs[0]) : '',
      }
    }
    counts[item.kind] += 1
    const seq = counts[item.kind]
    const baseTitle = SEGMENT_KIND_TITLE[item.kind]
    const title = totals[item.kind] > 1 ? `${baseTitle} ${seq}` : baseTitle
    const { subtitle, preview } = buildSegmentMeta(item)
    return {
      item,
      key: `${item.kind}:${seq}`,
      title,
      subtitle,
      preview,
    }
  }).reverse()
}
