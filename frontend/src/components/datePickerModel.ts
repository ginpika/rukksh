/** Pure calendar / date-time math & positioning helpers for DatePicker, MonthPicker, and DateTimePicker. */

export const WEEKDAYS = ['一', '二', '三', '四', '五', '六', '日'] as const
export const MONTHS = ['1月', '2月', '3月', '4月', '5月', '6月', '7月', '8月', '9月', '10月', '11月', '12月'] as const

const ISO_DATE_RE = /^(\d{4})-(\d{2})-(\d{2})$/
const ISO_MONTH_RE = /^(\d{4})-(\d{2})$/
const ISO_DATETIME_RE = /^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2})(?::\d{2})?$/

export function pad2(n: number): string {
  return String(n).padStart(2, '0')
}

export function daysInMonth(year: number, month: number): number {
  return new Date(Date.UTC(year, month, 0)).getUTCDate()
}

export function parseIsoDate(value: string): { year: number; month: number; day: number } | null {
  const m = ISO_DATE_RE.exec(value.trim())
  if (!m) return null
  const year = Number(m[1])
  const month = Number(m[2])
  const day = Number(m[3])
  if (year < 1 || month < 1 || month > 12) return null
  if (day < 1 || day > daysInMonth(year, month)) return null
  return { year, month, day }
}

export function formatIsoDate(year: number, month: number, day: number): string {
  return `${String(year).padStart(4, '0')}-${pad2(month)}-${pad2(day)}`
}

export function parseIsoMonth(value: string): { year: number; month: number } | null {
  const m = ISO_MONTH_RE.exec(value.trim())
  if (!m) return null
  const year = Number(m[1])
  const month = Number(m[2])
  if (year < 1 || month < 1 || month > 12) return null
  return { year, month }
}

export function formatIsoMonth(year: number, month: number): string {
  return `${String(year).padStart(4, '0')}-${pad2(month)}`
}

export function parseIsoDateTime(value: string): {
  year: number
  month: number
  day: number
  hour: number
  minute: number
} | null {
  const m = ISO_DATETIME_RE.exec(value.trim())
  if (!m) return null
  const year = Number(m[1])
  const month = Number(m[2])
  const day = Number(m[3])
  const hour = Number(m[4])
  const minute = Number(m[5])
  if (year < 1 || month < 1 || month > 12) return null
  if (day < 1 || day > daysInMonth(year, month)) return null
  if (hour < 0 || hour > 23 || minute < 0 || minute > 59) return null
  return { year, month, day, hour, minute }
}

export function formatIsoDateTime(year: number, month: number, day: number, hour: number, minute: number): string {
  return `${formatIsoDate(year, month, day)}T${pad2(hour)}:${pad2(minute)}`
}

export function localTodayIso(now = new Date()): string {
  return formatIsoDate(now.getFullYear(), now.getMonth() + 1, now.getDate())
}

export function localCurrentMonthIso(now = new Date()): string {
  return formatIsoMonth(now.getFullYear(), now.getMonth() + 1)
}

export function localNowDateTimeIso(now = new Date()): string {
  return formatIsoDateTime(now.getFullYear(), now.getMonth() + 1, now.getDate(), now.getHours(), now.getMinutes())
}

export function isDateOutOfBounds(iso: string, min?: string, max?: string): boolean {
  if (min && parseIsoDate(min) && iso < min) return true
  if (max && parseIsoDate(max) && iso > max) return true
  return false
}

export function isMonthOutOfBounds(iso: string, min?: string, max?: string): boolean {
  const minMonth = min ? min.slice(0, 7) : ''
  const maxMonth = max ? max.slice(0, 7) : ''
  if (minMonth && parseIsoMonth(minMonth) && iso < minMonth) return true
  if (maxMonth && parseIsoMonth(maxMonth) && iso > maxMonth) return true
  return false
}

export function shiftMonth(year: number, month: number, delta: number): { year: number; month: number } {
  const total = year * 12 + (month - 1) + delta
  const nextYear = Math.max(1, Math.floor(total / 12))
  const nextMonth = ((total % 12) + 12) % 12 + 1
  return { year: nextYear, month: nextMonth }
}

export type CalendarCell = {
  iso: string
  day: number
  outside: boolean
  disabled: boolean
  today: boolean
}

/** Builds a Monday-first 42-cell (6 rows × 7 days) calendar matrix for the given year & 1-based month. */
export function buildCalendarCells(
  year: number,
  month: number,
  todayIso: string,
  min?: string,
  max?: string,
): CalendarCell[] {
  const firstDow = (new Date(Date.UTC(year, month - 1, 1)).getUTCDay() + 6) % 7 // Mon=0 .. Sun=6
  const totalDays = daysInMonth(year, month)
  const prev = shiftMonth(year, month, -1)
  const prevDays = daysInMonth(prev.year, prev.month)
  const next = shiftMonth(year, month, 1)
  const cells: CalendarCell[] = []

  for (let i = firstDow - 1; i >= 0; i--) {
    const day = prevDays - i
    const iso = formatIsoDate(prev.year, prev.month, day)
    cells.push({ iso, day, outside: true, disabled: isDateOutOfBounds(iso, min, max), today: iso === todayIso })
  }
  for (let day = 1; day <= totalDays; day++) {
    const iso = formatIsoDate(year, month, day)
    cells.push({ iso, day, outside: false, disabled: isDateOutOfBounds(iso, min, max), today: iso === todayIso })
  }
  let nextDay = 1
  while (cells.length < 42) {
    const iso = formatIsoDate(next.year, next.month, nextDay)
    cells.push({ iso, day: nextDay, outside: true, disabled: isDateOutOfBounds(iso, min, max), today: iso === todayIso })
    nextDay++
  }
  return cells
}

export function datePopoverPosition(
  rect: { left: number; right: number; width: number; top: number; bottom: number },
  viewport: { width: number; height: number },
  popoverWidth: number,
  popoverHeight: number,
  align: 'start' | 'end' = 'start',
) {
  const width = Math.min(popoverWidth, Math.max(240, viewport.width - 16))
  const lower = Math.max(8, Math.min(rect.bottom + 6, viewport.height - 8))
  const upper = Math.max(8, Math.min(rect.top - 6, viewport.height - 8))
  const below = Math.max(0, viewport.height - lower - 8)
  const above = Math.max(0, upper - 8)
  const flip = below < popoverHeight && above > below
  const desiredLeft = align === 'end' ? rect.right - width : rect.left
  return {
    left: Math.max(8, Math.min(desiredLeft, viewport.width - width - 8)),
    top: flip ? upper : lower,
    bottom: Math.max(8, viewport.height - upper),
    above: flip,
    width,
  }
}
