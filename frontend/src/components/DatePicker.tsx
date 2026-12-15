import { useCallback, useContext, useEffect, useId, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { AppIcon } from './AppIcon'
import { PortalAppearanceContext } from './portalAppearance'
import {
  buildCalendarCells,
  datePopoverPosition,
  formatIsoDate,
  formatIsoDateTime,
  formatIsoMonth,
  isDateOutOfBounds,
  isMonthOutOfBounds,
  localCurrentMonthIso,
  localNowDateTimeIso,
  localTodayIso,
  MONTHS,
  pad2,
  parseIsoDate,
  parseIsoDateTime,
  parseIsoMonth,
  shiftMonth,
  WEEKDAYS,
} from './datePickerModel'

type PopoverPos = { left: number; top: number; bottom: number; above: boolean; width: number; inSurface: boolean }

type SharedProps = {
  id?: string
  label?: string
  value: string
  onChange: (value: string) => void
  min?: string
  max?: string
  required?: boolean
  disabled?: boolean
  clearable?: boolean
  placeholder?: string
  size?: 'sm' | 'md'
  align?: 'start' | 'end'
  className?: string
  ariaDescribedBy?: string
}

function useDatePopover(
  open: boolean,
  setOpen: (next: boolean) => void,
  triggerRef: React.RefObject<HTMLDivElement | null>,
  popoverRef: React.RefObject<HTMLDivElement | null>,
  desiredWidth: number,
  desiredHeight: number,
  align: 'start' | 'end',
) {
  const [pos, setPos] = useState<PopoverPos | null>(null)
  const [host, setHost] = useState<HTMLElement | null>(null)

  const measure = useCallback(() => {
    const el = triggerRef.current
    if (!el) return
    const rect = el.getBoundingClientRect()
    if (rect.bottom < 0 || rect.top > window.innerHeight || rect.right < 0 || rect.left > window.innerWidth) {
      setOpen(false)
      return
    }
    const p = datePopoverPosition(
      rect,
      { width: window.innerWidth, height: window.innerHeight },
      desiredWidth,
      desiredHeight,
      align,
    )
    setPos({
      ...p,
      inSurface: Boolean(el.closest('.rukksh-surface')),
    })
  }, [triggerRef, desiredWidth, desiredHeight, align, setOpen])

  useLayoutEffect(() => {
    if (!open) return
    setHost(triggerRef.current?.closest<HTMLElement>('dialog[open]') ?? document.body)
    measure()
    const onResize = () => measure()
    const onScroll = (e: Event) => {
      if (popoverRef.current?.contains(e.target as Node)) return
      measure()
    }
    window.addEventListener('resize', onResize)
    window.addEventListener('scroll', onScroll, true)
    return () => {
      window.removeEventListener('resize', onResize)
      window.removeEventListener('scroll', onScroll, true)
    }
  }, [open, measure, triggerRef, popoverRef])

  useEffect(() => {
    if (!open) return
    const onDown = (e: PointerEvent) => {
      const target = e.target as Node | null
      if (triggerRef.current?.contains(target) || popoverRef.current?.contains(target)) return
      setOpen(false)
    }
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return
      e.preventDefault()
      e.stopPropagation()
      setOpen(false)
      triggerRef.current?.querySelector<HTMLInputElement>('input')?.focus({ preventScroll: true })
    }
    document.addEventListener('pointerdown', onDown, true)
    document.addEventListener('keydown', onKey, true)
    return () => {
      document.removeEventListener('pointerdown', onDown, true)
      document.removeEventListener('keydown', onKey, true)
    }
  }, [open, setOpen, triggerRef, popoverRef])

  return { pos, host }
}

/** 定制日期选择器（YYYY-MM-DD）：保留可编辑文本输入以兼容键盘输入与自动化测试，点击展开主题一致的日历弹层。 */
export function DatePicker({
  id: explicitId,
  label,
  value,
  onChange,
  min,
  max,
  today: explicitToday,
  required,
  disabled,
  clearable,
  placeholder = 'YYYY-MM-DD',
  size = 'md',
  align = 'start',
  className = '',
  ariaDescribedBy,
}: SharedProps & { today?: string }) {
  const reactId = useId()
  const appearance = useContext(PortalAppearanceContext)
  const triggerRef = useRef<HTMLDivElement>(null)
  const popoverRef = useRef<HTMLDivElement>(null)
  const [open, setOpen] = useState(false)
  const [draft, setDraft] = useState<string | null>(null)
  const [pickingMonth, setPickingMonth] = useState(false)

  const todayIso = explicitToday && parseIsoDate(explicitToday) ? explicitToday : localTodayIso()
  const parsedValue = useMemo(() => parseIsoDate(value), [value])
  const parsedToday = useMemo(() => parseIsoDate(todayIso)!, [todayIso])

  const [view, setView] = useState(() => ({
    year: parsedValue?.year ?? parsedToday.year,
    month: parsedValue?.month ?? parsedToday.month,
  }))

  const openPicker = () => {
    if (disabled) return
    const base = parseIsoDate(value) ?? parsedToday
    setView({ year: base.year, month: base.month })
    setPickingMonth(false)
    setOpen(true)
  }

  const { pos, host } = useDatePopover(open, setOpen, triggerRef, popoverRef, 276, 316, align)
  const visible = open && pos !== null && host !== null && !disabled
  const portalAppearance = appearance || (pos?.inSurface ? 'rukksh-surface' : '')

  const cells = useMemo(
    () => buildCalendarCells(view.year, view.month, todayIso, min, max),
    [view.year, view.month, todayIso, min, max],
  )

  const displayText = draft ?? value
  const allowClear = clearable ?? !required

  const handleInputChange = (next: string) => {
    setDraft(next)
    const trimmed = next.trim()
    if (!trimmed) {
      if (!required) onChange('')
      return
    }
    const parsed = parseIsoDate(trimmed)
    if (parsed && !isDateOutOfBounds(trimmed, min, max)) {
      onChange(trimmed)
      setView({ year: parsed.year, month: parsed.month })
    }
  }

  const handleBlur = () => {
    if (draft === null) return
    const trimmed = draft.trim()
    if (!trimmed) {
      if (!required) onChange('')
      setDraft(null)
      return
    }
    const parsed = parseIsoDate(trimmed)
    if (parsed && !isDateOutOfBounds(trimmed, min, max)) {
      onChange(formatIsoDate(parsed.year, parsed.month, parsed.day))
    }
    setDraft(null)
  }

  const pickDate = (iso: string) => {
    if (isDateOutOfBounds(iso, min, max)) return
    setDraft(null)
    onChange(iso)
    setOpen(false)
  }

  const todayDisabled = isDateOutOfBounds(todayIso, min, max)

  return (
    <div ref={triggerRef} className={`sl-date${size === 'sm' ? ' sl-date--sm' : ''}${open ? ' is-open' : ''}${disabled ? ' is-disabled' : ''}${className ? ` ${className}` : ''}`}>
      <input
        id={explicitId}
        type="text"
        inputMode="numeric"
        role="combobox"
        aria-label={label}
        aria-describedby={ariaDescribedBy}
        aria-expanded={visible}
        aria-controls={visible ? `${reactId}-pop` : undefined}
        aria-haspopup="dialog"
        required={required}
        disabled={disabled}
        value={displayText}
        placeholder={placeholder}
        spellCheck={false}
        autoComplete="off"
        className="sl-date__input"
        onClick={() => { if (!open) openPicker() }}
        onChange={e => handleInputChange(e.target.value)}
        onBlur={handleBlur}
        onKeyDown={e => {
          if (e.key === 'ArrowDown' && !open) {
            e.preventDefault()
            openPicker()
          } else if (e.key === 'Enter' && open) {
            e.preventDefault()
            handleBlur()
            setOpen(false)
          }
        }}
      />
      <span
        aria-hidden="true"
        className="sl-date__icon"
        onPointerDown={e => e.preventDefault()}
        onClick={() => (open ? setOpen(false) : openPicker())}
      >
        <AppIcon name="calendar" size={14} />
      </span>

      {visible && createPortal(
        <div
          id={`${reactId}-pop`}
          ref={popoverRef}
          role="dialog"
          aria-label={label ? `选择${label}` : '选择日期'}
          className={`sl-date__popover${pos.above ? ' is-above' : ''}${portalAppearance ? ` ${portalAppearance}` : ''}`}
          style={{
            left: pos.left,
            ...(pos.above ? { bottom: pos.bottom } : { top: pos.top }),
            width: pos.width,
          }}
          onPointerDown={e => {
            if ((e.target as HTMLElement).tagName !== 'INPUT') e.preventDefault()
          }}
        >
          <div className="sl-date__head">
            <button
              type="button"
              className="sl-date__nav"
              aria-label={pickingMonth ? '上一年' : '上个月'}
              onClick={() => setView(v => pickingMonth ? { ...v, year: Math.max(1, v.year - 1) } : shiftMonth(v.year, v.month, -1))}
            >
              <AppIcon name="chevron-left" size={15} />
            </button>
            <button
              type="button"
              className="sl-date__title"
              onClick={() => setPickingMonth(v => !v)}
            >
              {pickingMonth ? `${view.year} 年` : `${view.year} 年 ${view.month} 月`}
            </button>
            <button
              type="button"
              className="sl-date__nav"
              aria-label={pickingMonth ? '下一年' : '下个月'}
              onClick={() => setView(v => pickingMonth ? { ...v, year: v.year + 1 } : shiftMonth(v.year, v.month, 1))}
            >
              <AppIcon name="chevron-right" size={15} />
            </button>
          </div>

          {pickingMonth ? (
            <div className="sl-date__months">
              {MONTHS.map((mLabel, index) => {
                const mNum = index + 1
                const mIso = formatIsoMonth(view.year, mNum)
                const isSelected = parsedValue?.year === view.year && parsedValue?.month === mNum
                const isCurrent = parsedToday.year === view.year && parsedToday.month === mNum
                const isDisabled = isMonthOutOfBounds(mIso, min, max)
                return (
                  <button
                    key={mIso}
                    type="button"
                    disabled={isDisabled}
                    className={`sl-date__month${isSelected ? ' is-selected' : ''}${isCurrent ? ' is-today' : ''}`}
                    onClick={() => {
                      setView({ year: view.year, month: mNum })
                      setPickingMonth(false)
                    }}
                  >
                    {mLabel}
                  </button>
                )
              })}
            </div>
          ) : (
            <>
              <div className="sl-date__weekdays" aria-hidden="true">
                {WEEKDAYS.map(w => <span key={w}>{w}</span>)}
              </div>
              <div className="sl-date__grid">
                {cells.map(cell => {
                  const selected = cell.iso === value
                  return (
                    <button
                      key={cell.iso}
                      type="button"
                      disabled={cell.disabled}
                      aria-label={cell.iso}
                      aria-pressed={selected}
                      className={`sl-date__cell${cell.outside ? ' is-outside' : ''}${cell.today ? ' is-today' : ''}${selected ? ' is-selected' : ''}`}
                      onClick={() => pickDate(cell.iso)}
                    >
                      {cell.day}
                    </button>
                  )
                })}
              </div>
            </>
          )}

          <div className="sl-date__foot">
            <button type="button" className="sl-date__foot-btn" disabled={todayDisabled} onClick={() => pickDate(todayIso)}>
              今天
            </button>
            {allowClear && value && (
              <button
                type="button"
                className="sl-date__foot-btn sl-date__foot-btn--muted"
                onClick={() => { setDraft(null); onChange(''); setOpen(false) }}
              >
                清除
              </button>
            )}
          </div>
        </div>,
        host,
      )}
    </div>
  )
}

/** 定制月份选择器（YYYY-MM）：用于月度回顾等月份选择场景。 */
export function MonthPicker({
  id: explicitId,
  label,
  value,
  onChange,
  min,
  max,
  currentMonth: explicitCurrentMonth,
  required,
  disabled,
  clearable = false,
  placeholder = 'YYYY-MM',
  size = 'md',
  align = 'start',
  className = '',
  ariaDescribedBy,
}: SharedProps & { currentMonth?: string }) {
  const reactId = useId()
  const appearance = useContext(PortalAppearanceContext)
  const triggerRef = useRef<HTMLDivElement>(null)
  const popoverRef = useRef<HTMLDivElement>(null)
  const [open, setOpen] = useState(false)
  const [draft, setDraft] = useState<string | null>(null)

  const curMonth = explicitCurrentMonth && parseIsoMonth(explicitCurrentMonth) ? explicitCurrentMonth : localCurrentMonthIso()
  const parsedValue = useMemo(() => parseIsoMonth(value), [value])
  const parsedCurrent = useMemo(() => parseIsoMonth(curMonth)!, [curMonth])
  const [year, setYear] = useState(() => parsedValue?.year ?? parsedCurrent.year)

  const openPicker = () => {
    if (disabled) return
    setYear(parseIsoMonth(value)?.year ?? parsedCurrent.year)
    setOpen(true)
  }

  const { pos, host } = useDatePopover(open, setOpen, triggerRef, popoverRef, 248, 250, align)
  const visible = open && pos !== null && host !== null && !disabled
  const portalAppearance = appearance || (pos?.inSurface ? 'rukksh-surface' : '')

  const displayText = draft ?? value
  const allowClear = clearable && !required

  const handleInputChange = (next: string) => {
    setDraft(next)
    const trimmed = next.trim()
    if (!trimmed) {
      if (allowClear) onChange('')
      return
    }
    const parsed = parseIsoMonth(trimmed)
    if (parsed && !isMonthOutOfBounds(trimmed, min, max)) {
      onChange(trimmed)
      setYear(parsed.year)
    }
  }

  const handleBlur = () => {
    if (draft === null) return
    const trimmed = draft.trim()
    const parsed = parseIsoMonth(trimmed)
    if (parsed && !isMonthOutOfBounds(trimmed, min, max)) {
      onChange(formatIsoMonth(parsed.year, parsed.month))
    } else if (!trimmed && allowClear) {
      onChange('')
    }
    setDraft(null)
  }

  const pickMonth = (iso: string) => {
    if (isMonthOutOfBounds(iso, min, max)) return
    setDraft(null)
    onChange(iso)
    setOpen(false)
  }

  const curDisabled = isMonthOutOfBounds(curMonth, min, max)

  return (
    <div ref={triggerRef} className={`sl-date sl-date--month${size === 'sm' ? ' sl-date--sm' : ''}${open ? ' is-open' : ''}${disabled ? ' is-disabled' : ''}${className ? ` ${className}` : ''}`}>
      <input
        id={explicitId}
        type="text"
        inputMode="numeric"
        role="combobox"
        aria-label={label}
        aria-describedby={ariaDescribedBy}
        aria-expanded={visible}
        aria-controls={visible ? `${reactId}-pop` : undefined}
        aria-haspopup="dialog"
        required={required}
        disabled={disabled}
        value={displayText}
        placeholder={placeholder}
        spellCheck={false}
        autoComplete="off"
        className="sl-date__input"
        onClick={() => { if (!open) openPicker() }}
        onChange={e => handleInputChange(e.target.value)}
        onBlur={handleBlur}
        onKeyDown={e => {
          if (e.key === 'ArrowDown' && !open) {
            e.preventDefault()
            openPicker()
          } else if (e.key === 'Enter' && open) {
            e.preventDefault()
            handleBlur()
            setOpen(false)
          }
        }}
      />
      <span
        aria-hidden="true"
        className="sl-date__icon"
        onPointerDown={e => e.preventDefault()}
        onClick={() => (open ? setOpen(false) : openPicker())}
      >
        <AppIcon name="calendar" size={14} />
      </span>

      {visible && createPortal(
        <div
          id={`${reactId}-pop`}
          ref={popoverRef}
          role="dialog"
          aria-label={label ? `选择${label}` : '选择月份'}
          className={`sl-date__popover${pos.above ? ' is-above' : ''}${portalAppearance ? ` ${portalAppearance}` : ''}`}
          style={{
            left: pos.left,
            ...(pos.above ? { bottom: pos.bottom } : { top: pos.top }),
            width: pos.width,
          }}
          onPointerDown={e => e.preventDefault()}
        >
          <div className="sl-date__head">
            <button type="button" className="sl-date__nav" aria-label="上一年" onClick={() => setYear(y => Math.max(1, y - 1))}>
              <AppIcon name="chevron-left" size={15} />
            </button>
            <span className="sl-date__title is-static">{year} 年</span>
            <button type="button" className="sl-date__nav" aria-label="下一年" onClick={() => setYear(y => y + 1)}>
              <AppIcon name="chevron-right" size={15} />
            </button>
          </div>
          <div className="sl-date__months">
            {MONTHS.map((mLabel, index) => {
              const mNum = index + 1
              const iso = formatIsoMonth(year, mNum)
              const selected = iso === value
              const isCurrent = iso === curMonth
              const isDisabled = isMonthOutOfBounds(iso, min, max)
              return (
                <button
                  key={iso}
                  type="button"
                  disabled={isDisabled}
                  aria-label={iso}
                  aria-pressed={selected}
                  className={`sl-date__month${selected ? ' is-selected' : ''}${isCurrent ? ' is-today' : ''}`}
                  onClick={() => pickMonth(iso)}
                >
                  {mLabel}
                </button>
              )
            })}
          </div>
          <div className="sl-date__foot">
            <button type="button" className="sl-date__foot-btn" disabled={curDisabled} onClick={() => pickMonth(curMonth)}>
              本月
            </button>
            {allowClear && value && (
              <button
                type="button"
                className="sl-date__foot-btn sl-date__foot-btn--muted"
                onClick={() => { setDraft(null); onChange(''); setOpen(false) }}
              >
                清除
              </button>
            )}
          </div>
        </div>,
        host,
      )}
    </div>
  )
}

const HOURS = Array.from({ length: 24 }, (_, i) => i)
const MINUTES = Array.from({ length: 12 }, (_, i) => i * 5)

/** 定制日期时间选择器（YYYY-MM-DDTHH:mm）：左侧日历 + 右侧时分选择栏，保留直接输入兼容性。 */
export function DateTimePicker({
  id: explicitId,
  label,
  value,
  onChange,
  min,
  max,
  required,
  disabled,
  clearable,
  placeholder = 'YYYY-MM-DD HH:mm',
  size = 'md',
  align = 'start',
  className = '',
  ariaDescribedBy,
}: SharedProps) {
  const reactId = useId()
  const appearance = useContext(PortalAppearanceContext)
  const triggerRef = useRef<HTMLDivElement>(null)
  const popoverRef = useRef<HTMLDivElement>(null)
  const [open, setOpen] = useState(false)
  const [draft, setDraft] = useState<string | null>(null)

  const todayIso = localTodayIso()
  const parsed = useMemo(() => parseIsoDateTime(value), [value])
  const fallbackNow = useMemo(() => parseIsoDateTime(localNowDateTimeIso())!, [])

  const [view, setView] = useState(() => ({
    year: parsed?.year ?? fallbackNow.year,
    month: parsed?.month ?? fallbackNow.month,
  }))

  const activeDay = parsed ? formatIsoDate(parsed.year, parsed.month, parsed.day) : todayIso
  const activeHour = parsed?.hour ?? fallbackNow.hour
  const activeMinute = parsed?.minute ?? fallbackNow.minute

  const openPicker = () => {
    if (disabled) return
    const base = parseIsoDateTime(value) ?? parseIsoDateTime(localNowDateTimeIso())!
    setView({ year: base.year, month: base.month })
    setOpen(true)
  }

  const { pos, host } = useDatePopover(open, setOpen, triggerRef, popoverRef, 376, 326, align)
  const visible = open && pos !== null && host !== null && !disabled
  const portalAppearance = appearance || (pos?.inSurface ? 'rukksh-surface' : '')

  const cells = useMemo(
    () => buildCalendarCells(view.year, view.month, todayIso, min?.slice(0, 10), max?.slice(0, 10)),
    [view.year, view.month, todayIso, min, max],
  )

  const allowClear = clearable ?? !required
  const prettyValue = value ? value.replace('T', ' ') : ''
  const displayText = draft ?? prettyValue

  const commit = (dayIso: string, hour: number, minute: number) => {
    const p = parseIsoDate(dayIso)
    if (!p) return
    setDraft(null)
    onChange(formatIsoDateTime(p.year, p.month, p.day, hour, minute))
  }

  const handleInputChange = (next: string) => {
    setDraft(next)
    const trimmed = next.trim()
    if (!trimmed) {
      if (!required) onChange('')
      return
    }
    const p = parseIsoDateTime(trimmed)
    if (p) {
      onChange(formatIsoDateTime(p.year, p.month, p.day, p.hour, p.minute))
      setView({ year: p.year, month: p.month })
    }
  }

  const handleBlur = () => {
    if (draft === null) return
    const trimmed = draft.trim()
    if (!trimmed) {
      if (!required) onChange('')
      setDraft(null)
      return
    }
    const p = parseIsoDateTime(trimmed)
    if (p) {
      onChange(formatIsoDateTime(p.year, p.month, p.day, p.hour, p.minute))
    }
    setDraft(null)
  }

  const minuteOptions = useMemo(() => {
    if (MINUTES.includes(activeMinute)) return MINUTES
    return [...MINUTES, activeMinute].sort((a, b) => a - b)
  }, [activeMinute])

  // Center the selected hour & minute inside their own scroll columns when opening.
  useEffect(() => {
    if (!visible || !popoverRef.current) return
    const cols = popoverRef.current.querySelectorAll<HTMLElement>('.sl-date__time-col')
    for (const col of cols) {
      const selected = col.querySelector<HTMLElement>('.sl-date__time-cell.is-selected')
      if (!selected) continue
      const targetTop = selected.offsetTop - col.clientHeight / 2 + selected.clientHeight / 2
      col.scrollTop = Math.max(0, targetTop)
    }
  }, [visible])

  return (
    <div ref={triggerRef} className={`sl-date sl-date--datetime${size === 'sm' ? ' sl-date--sm' : ''}${open ? ' is-open' : ''}${disabled ? ' is-disabled' : ''}${className ? ` ${className}` : ''}`}>
      <input
        id={explicitId}
        type="text"
        role="combobox"
        aria-label={label}
        aria-describedby={ariaDescribedBy}
        aria-expanded={visible}
        aria-controls={visible ? `${reactId}-pop` : undefined}
        aria-haspopup="dialog"
        required={required}
        disabled={disabled}
        value={displayText}
        placeholder={placeholder}
        spellCheck={false}
        autoComplete="off"
        className="sl-date__input"
        onClick={() => { if (!open) openPicker() }}
        onChange={e => handleInputChange(e.target.value)}
        onBlur={handleBlur}
        onKeyDown={e => {
          if (e.key === 'ArrowDown' && !open) {
            e.preventDefault()
            openPicker()
          } else if (e.key === 'Enter' && open) {
            e.preventDefault()
            handleBlur()
            setOpen(false)
          }
        }}
      />
      <span
        aria-hidden="true"
        className="sl-date__icon"
        onPointerDown={e => e.preventDefault()}
        onClick={() => (open ? setOpen(false) : openPicker())}
      >
        <AppIcon name="clock" size={14} />
      </span>

      {visible && createPortal(
        <div
          id={`${reactId}-pop`}
          ref={popoverRef}
          role="dialog"
          aria-label={label ? `选择${label}` : '选择日期与时间'}
          className={`sl-date__popover sl-date__popover--dt${pos.above ? ' is-above' : ''}${portalAppearance ? ` ${portalAppearance}` : ''}`}
          style={{
            left: pos.left,
            ...(pos.above ? { bottom: pos.bottom } : { top: pos.top }),
            width: pos.width,
          }}
          onPointerDown={e => e.preventDefault()}
        >
          <div className="sl-date__dt-body">
            <div className="sl-date__dt-cal">
              <div className="sl-date__head">
                <button type="button" className="sl-date__nav" aria-label="上个月" onClick={() => setView(v => shiftMonth(v.year, v.month, -1))}>
                  <AppIcon name="chevron-left" size={15} />
                </button>
                <span className="sl-date__title is-static">{view.year} 年 {view.month} 月</span>
                <button type="button" className="sl-date__nav" aria-label="下个月" onClick={() => setView(v => shiftMonth(v.year, v.month, 1))}>
                  <AppIcon name="chevron-right" size={15} />
                </button>
              </div>
              <div className="sl-date__weekdays" aria-hidden="true">
                {WEEKDAYS.map(w => <span key={w}>{w}</span>)}
              </div>
              <div className="sl-date__grid">
                {cells.map(cell => {
                  const selected = Boolean(parsed) && cell.iso === activeDay
                  return (
                    <button
                      key={cell.iso}
                      type="button"
                      disabled={cell.disabled}
                      aria-label={cell.iso}
                      aria-pressed={selected}
                      className={`sl-date__cell${cell.outside ? ' is-outside' : ''}${cell.today ? ' is-today' : ''}${selected ? ' is-selected' : ''}`}
                      onClick={() => commit(cell.iso, activeHour, activeMinute)}
                    >
                      {cell.day}
                    </button>
                  )
                })}
              </div>
            </div>

            <div className="sl-date__time" aria-label="时间">
              <div className="sl-date__time-col scrollbar-slim">
                <span className="sl-date__time-head">时</span>
                {HOURS.map(h => (
                  <button
                    key={h}
                    type="button"
                    aria-pressed={Boolean(parsed) && h === activeHour}
                    className={`sl-date__time-cell${Boolean(parsed) && h === activeHour ? ' is-selected' : ''}`}
                    onClick={() => commit(activeDay, h, activeMinute)}
                  >
                    {pad2(h)}
                  </button>
                ))}
              </div>
              <div className="sl-date__time-col scrollbar-slim">
                <span className="sl-date__time-head">分</span>
                {minuteOptions.map(m => (
                  <button
                    key={m}
                    type="button"
                    aria-pressed={Boolean(parsed) && m === activeMinute}
                    className={`sl-date__time-cell${Boolean(parsed) && m === activeMinute ? ' is-selected' : ''}`}
                    onClick={() => commit(activeDay, activeHour, m)}
                  >
                    {pad2(m)}
                  </button>
                ))}
              </div>
            </div>
          </div>

          <div className="sl-date__foot">
            <button
              type="button"
              className="sl-date__foot-btn"
              onClick={() => {
                const nowIso = localNowDateTimeIso()
                const p = parseIsoDateTime(nowIso)!
                setDraft(null)
                setView({ year: p.year, month: p.month })
                onChange(nowIso)
              }}
            >
              此刻
            </button>
            <div className="sl-date__foot-right">
              {allowClear && value && (
                <button
                  type="button"
                  className="sl-date__foot-btn sl-date__foot-btn--muted"
                  onClick={() => { setDraft(null); onChange(''); setOpen(false) }}
                >
                  清除
                </button>
              )}
              <button type="button" className="sl-date__foot-btn is-primary" onClick={() => setOpen(false)}>
                完成
              </button>
            </div>
          </div>
        </div>,
        host,
      )}
    </div>
  )
}
