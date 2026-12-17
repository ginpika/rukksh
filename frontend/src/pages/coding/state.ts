import type { CodingEvent, CodingRun } from '../../api/coding'

/** Older attempt deltas remain in the audit log but must not become the new answer. */
export function currentAttemptText(events: CodingEvent[], attempt: number, executionId?: string): string {
  let boundary = 0
  for (const event of events) {
    if (event.type !== 'run.finished') continue
    try {
      const previous = Number(JSON.parse(event.payload).attempt)
      if (previous > 0 && previous < attempt) boundary = Math.max(boundary, event.id)
    } catch { /* An unreadable audit row does not change the current attempt. */ }
  }
  const textByRound = new Map<number, string>()
  for (const event of [...new Map(events.map(event => [event.id, event])).values()].filter(event => event.id > boundary).sort((a, b) => a.id - b.id)) {
    try {
      const row = JSON.parse(event.payload)
      if ((row.executionId || undefined) !== executionId) continue
      const eventAttempt = Number(executionId ? row.executionAttempt : row.attempt)
      if (eventAttempt > 0 && eventAttempt !== attempt) continue
      const round = Number(row.round) || 0
      if (event.type === 'model.retry') textByRound.set(round, '')
      else if (event.type === 'message.delta') textByRound.set(round, (textByRound.get(round) || '') + String(row.text || ''))
    } catch { /* Ignore malformed audit rows. */ }
  }
  return [...textByRound.values()].join('')
}

export const ACTIVE = new Set(['QUEUED', 'PREPARING', 'RUNNING', 'WAITING_AGENTS', 'VERIFYING', 'CANCELLING', 'ACCEPTING', 'REVERTING'])

export const STATUS: Record<string, string> = { QUEUED: '等待开始', PREPARING: '准备项目', RUNNING: 'Agent 工作中', VERIFYING: '验证中', REVIEWABLE: '等待审阅', CANCELLING: '正在停止', CANCELLED: '已停止', PAUSED: '已暂停', FAILED: '执行失败', INTERRUPTED: '已中断', ACCEPTING: '应用变更中', COMPLETED: '变更已应用' }

STATUS.WAITING_AGENTS = '等待子 Agent'
STATUS.REVERTING = '正在撤销'
STATUS.REVERTED = '变更已撤销'
STATUS.UNDO_UNKNOWN = '撤销结果待核对'

export function codingStatus(run: Pick<CodingRun, 'mode' | 'status'> & { artifactHash?: string | null }) {
  if (run.mode === 'PLAN' && run.status === 'REVIEWABLE') return '分析已完成'
  if (run.mode === 'INTERACTIVE' && run.status === 'COMPLETED' && !run.artifactHash) return '已完成'
  return STATUS[run.status] || run.status
}

/** REST backfill and the live stream may deliver the same range in either order. */
export function mergeCodingEvents(current: CodingEvent[], batch: CodingEvent[]): CodingEvent[] {
  if (!batch.length) return current
  const last = current.at(-1)?.id ?? 0
  if (batch.length === 1 && batch[0].id > last) return [...current, batch[0]]
  const byId = new Map(current.map(event => [event.id, event]))
  for (const event of batch) if (!byId.has(event.id)) byId.set(event.id, event)
  return byId.size === current.length ? current : [...byId.values()].sort((a, b) => a.id - b.id)
}
