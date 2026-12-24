export function fmtTime(ms: number | null | undefined): string {
  if (!ms) return '—'
  const d = new Date(ms)
  const p = (n: number) => String(n).padStart(2, '0')
  return `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

export function fmtDay(ms: number | null | undefined): string {
  if (!ms) return '—'
  const d = new Date(ms)
  const p = (n: number) => String(n).padStart(2, '0')
  return `${p(d.getMonth() + 1)}-${p(d.getDate())} ${fmtTime(ms)}`
}

/** 时长：毫秒 / 秒 / 分秒 */
export function fmtMs(ms: number): string {
  if (!ms) return '—'
  if (ms < 1000) return `${ms}ms`
  if (ms < 60_000) return `${(ms / 1000).toFixed(1)}s`
  return `${Math.floor(ms / 60_000)}m${Math.round((ms % 60_000) / 1000)}s`
}

/** 用时：进行中 / 毫秒 / 秒 / 分秒 */
export function fmtDur(start: number, end: number | null): string {
  return end ? fmtMs(Math.max(0, end - start)) : '进行中'
}

export function textPreview(s: string | null, n: number): string {
  const t = (s ?? '').replace(/\s+/g, ' ').trim()
  return t.length > n ? `${t.slice(0, n)}…` : t
}

export type SubView = 'heartbeat' | 'plans' | 'actions' | 'rag'

export const SUB_TABS: { key: SubView; label: string }[] = [
  { key: 'heartbeat', label: '心跳' },
  { key: 'plans', label: '常驻职责' },
  { key: 'actions', label: '行动日志' },
  { key: 'rag', label: 'RAG 召回' },
]
