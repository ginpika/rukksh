import { useEffect, useId, useMemo, useRef, useState, type CSSProperties, type KeyboardEvent, type PointerEvent as ReactPointerEvent } from 'react'
import { ArrowLeft, Check, ChevronDown, ChevronRight, RotateCcw, Search, Zap } from 'lucide-react'
import type { ReasoningEffort } from '../../api/client'
import './composerModelPicker.css'

export type { ReasoningEffort } from '../../api/client'
export type ModelChoice = { id: string; name: string; model?: string; description?: string; efforts?: ReasoningEffort[] }

type Props = {
  models: ModelChoice[]; value: string; inheritedLabel: string; inheritedModelId?: string
  effort: ReasoningEffort | undefined; onModelChange: (id: string) => void; onEffortChange: (effort: ReasoningEffort | undefined) => void
  disabled?: boolean; loading?: boolean; error?: boolean; onRetry?: () => void
}

const EFFORT_LABELS: Record<ReasoningEffort, string> = { low: '低', medium: '中', high: '高', xhigh: '极高', max: '最高' }
// Stagger the particles once so pointer moves never reshuffle the animation.
const sparks = Array.from({ length: 22 }, (_, i) =>
  <i key={i} style={{ left: `${2 + i * 4.4}%`, animationDelay: `-${i * 1.73}s` }} />)
const endpointLabel = (model: ModelChoice) => model.name.trim() || model.id
const clamp = (v: number, lo: number, hi: number) => Math.min(hi, Math.max(lo, v))
const detentRatio = (rawRatio: number, steps: number) => {
  const pos = clamp(rawRatio, 0, 1) * steps, near = Math.round(pos), offset = pos - near
  const t = Math.min(1, Math.abs(offset) * 2)
  return clamp(near + Math.sign(offset) * (t * 0.38 + t ** 2.1 * 0.62) * 0.5, 0, steps) / steps
}

/** The first view is the compact strength control; the endpoint name opens a simplified endpoint list. */
export default function ComposerModelPicker({ models, value, inheritedLabel, inheritedModelId, effort, onModelChange, onEffortChange, disabled = false, loading = false, error = false, onRetry }: Props) {
  const [open, setOpen] = useState(false)
  const [view, setView] = useState<'strength' | 'models'>('strength')
  const [query, setQuery] = useState('')
  const [fastMode, setFastMode] = useState(false)
  const [dragRatio, setDragRatio] = useState<number | null>(null)
  const [prevDisabled, setPrevDisabled] = useState(disabled)
  if (disabled !== prevDisabled) { setPrevDisabled(disabled); if (disabled) { setOpen(false); setDragRatio(null) } }

  const root = useRef<HTMLDivElement>(null), trigger = useRef<HTMLButtonElement>(null), modelButton = useRef<HTMLButtonElement>(null)
  const searchInput = useRef<HTMLInputElement>(null), modelList = useRef<HTMLDivElement>(null), trackWrap = useRef<HTMLDivElement>(null)
  const dragCleanup = useRef<(() => void) | null>(null), dragActive = useRef(false)
  const id = useId()

  const selected = models.find(model => model.id === value)
  const effective = selected ?? (!value ? models.find(model => model.id === inheritedModelId) : undefined)
  const capabilitiesMissing = Boolean(effective && effective.efforts === undefined)
  const efforts = useMemo(() => Array.from(new Set(effective?.efforts ?? [])), [effective])
  const chosenEffort = effort && efforts.includes(effort) ? effort : undefined
  const effortIndex = chosenEffort ? efforts.indexOf(chosenEffort) + 1 : 0
  const maxSteps = Math.max(1, efforts.length), canAdjust = efforts.length > 1
  const level = chosenEffort ? EFFORT_LABELS[chosenEffort] : '默认'

  const inheritedModel = models.find(model => model.id === inheritedModelId)
  const inheritedEndpoint = inheritedModel ? endpointLabel(inheritedModel) : (inheritedLabel && inheritedLabel !== '跟随 Agent' ? inheritedLabel : '')
  const name = loading && !models.length ? '加载模型…' : effective ? endpointLabel(effective) : value ? '选择模型' : inheritedEndpoint || inheritedLabel || '选择模型'
  const showSearch = models.length > 6, trimmedQuery = query.trim()
  const filtered = useMemo(() => {
    const text = trimmedQuery.toLocaleLowerCase()
    return text ? models.filter(model => endpointLabel(model).toLocaleLowerCase().includes(text)) : models
  }, [models, trimmedQuery])

  const visible = open && !disabled, canReset = Boolean(value) || effort !== undefined
  const activeDragRatio = visible && canAdjust ? dragRatio : null
  const sliderRatio = canAdjust ? (activeDragRatio ?? effortIndex / maxSteps) : 0
  const displayPos = sliderRatio * maxSteps
  const atMax = visible && canAdjust && effortIndex === maxSteps
  const strengthHelp = capabilitiesMissing ? '后端尚未提供模型能力，请重新编译并重启后端。' : !effective ? '请先选择模型，等待模型信息加载。'
    : canAdjust ? `默认，${efforts.map(item => EFFORT_LABELS[item]).join('，')}`
      : efforts.length === 1 ? `此模型仅支持 ${EFFORT_LABELS[efforts[0]]}，沿用模型设置。` : '此模型不支持调整推理强度。'

  const stopDrag = () => { dragCleanup.current?.(); dragCleanup.current = null; dragActive.current = false; setDragRatio(null) }
  const close = (restoreFocus = false) => { stopDrag(); setOpen(false); if (restoreFocus) trigger.current?.focus({ preventScroll: true }) }
  const show = () => { if (disabled) return; stopDrag(); setView('strength'); setQuery(''); setOpen(true) }

  useEffect(() => {
    if (!visible) { dragCleanup.current?.(); dragCleanup.current = null; dragActive.current = false; return }
    let pointerDownInside = false
    const onPointer = (event: PointerEvent) => { pointerDownInside = Boolean(root.current?.contains(event.target as Node)); if (!pointerDownInside) setOpen(false) }
    const onPointerEnd = () => { pointerDownInside = false }
    const onFocus = (event: FocusEvent) => { if (!pointerDownInside && !root.current?.contains(event.target as Node)) setOpen(false) }
    document.addEventListener('pointerdown', onPointer)
    document.addEventListener('pointerup', onPointerEnd)
    document.addEventListener('pointercancel', onPointerEnd)
    document.addEventListener('focusin', onFocus)
    return () => {
      document.removeEventListener('pointerdown', onPointer)
      document.removeEventListener('pointerup', onPointerEnd)
      document.removeEventListener('pointercancel', onPointerEnd)
      document.removeEventListener('focusin', onFocus)
    }
  }, [visible])
  useEffect(() => () => { dragCleanup.current?.(); dragCleanup.current = null }, [])
  useEffect(() => {
    if (!visible) return
    if (view === 'models') (showSearch ? searchInput.current : modelList.current?.querySelector<HTMLButtonElement>('[role="radio"][aria-checked="true"], [role="radio"]'))?.focus({ preventScroll: true })
    else modelButton.current?.focus({ preventScroll: true })
  }, [visible, view, showSearch])

  const chooseModel = (next: string) => {
    const nextModel = models.find(model => model.id === (next || inheritedModelId))
    stopDrag(); onModelChange(next)
    if (effort && !nextModel?.efforts?.includes(effort)) onEffortChange(undefined)
    setView('strength')
  }
  const resetToDefault = () => { stopDrag(); if (value) onModelChange(''); if (effort !== undefined) onEffortChange(undefined) }

  const onRangePointerDown = (event: ReactPointerEvent<HTMLInputElement>) => {
    if (!canAdjust || event.button !== 0 || (!event.isTrusted && !event.clientX && !event.clientY)) return
    const ratioFromX = (clientX: number) => {
      const rect = trackWrap.current?.getBoundingClientRect()
      return rect && rect.width > 28 ? clamp((clientX - rect.left - 14) / (rect.width - 28), 0, 1) : 0
    }
    stopDrag()
    let lastIdx = effortIndex, dragged = false
    const startX = event.clientX, pointerId = event.pointerId
    const commit = (raw: number) => {
      const next = Math.round(raw * efforts.length)
      if (next !== lastIdx) { lastIdx = next; onEffortChange(next === 0 ? undefined : efforts[next - 1]) }
    }
    dragActive.current = true
    commit(ratioFromX(startX))
    const onMove = (e: PointerEvent) => {
      if (e.pointerId !== pointerId) return
      const raw = ratioFromX(e.clientX)
      if (!dragged && Math.abs(e.clientX - startX) >= 3) dragged = true
      if (dragged) { setDragRatio(detentRatio(raw, efforts.length)); commit(raw) }
    }
    const onEnd = (e: PointerEvent) => {
      if (e.pointerId !== pointerId) return
      if (e.type === 'pointerup') commit(ratioFromX(e.clientX))
      stopDrag()
    }
    window.addEventListener('pointermove', onMove)
    window.addEventListener('pointerup', onEnd)
    window.addEventListener('pointercancel', onEnd)
    dragCleanup.current = () => {
      window.removeEventListener('pointermove', onMove)
      window.removeEventListener('pointerup', onEnd)
      window.removeEventListener('pointercancel', onEnd)
    }
  }

  const escape = (event: KeyboardEvent<HTMLDivElement>) => { if (visible && event.key === 'Escape') { event.preventDefault(); event.stopPropagation(); close(true) } }
  const listKeys = (event: KeyboardEvent<HTMLDivElement>) => {
    if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) return
    const rows = Array.from(modelList.current?.querySelectorAll<HTMLButtonElement>('[role="radio"]') ?? [])
    if (!rows.length) return
    event.preventDefault()
    const index = rows.indexOf(document.activeElement as HTMLButtonElement)
    const next = event.key === 'Home' ? 0 : event.key === 'End' ? rows.length - 1
      : event.key === 'ArrowDown' ? (index + 1) % rows.length : (index - 1 + rows.length) % rows.length
    rows[next]?.focus({ preventScroll: true })
    const list = modelList.current, row = rows[next]
    if (list && row) {
      const viewport = list.getBoundingClientRect(), bounds = row.getBoundingClientRect()
      if (bounds.top < viewport.top) list.scrollTop -= viewport.top - bounds.top
      else if (bounds.bottom > viewport.bottom) list.scrollTop += bounds.bottom - viewport.bottom
    }
  }

  return <div className="sl-model" ref={root} onKeyDownCapture={escape}>
    <button ref={trigger} type="button" className="sl-model__trigger" disabled={disabled}
      aria-haspopup="dialog" aria-expanded={visible} aria-controls={`${id}-panel`}
      aria-label={`选择推理强度，当前 ${level}，模型 ${name}`} title={`${name} · ${level}`}
      onClick={() => visible ? close() : show()}
      onKeyDown={event => { if (!visible && (event.key === 'ArrowDown' || event.key === 'ArrowUp')) { event.preventDefault(); show() } }}>
      {fastMode && <Zap size={12} className="sl-model__trigger-zap" aria-hidden="true" />}
      <span className="sl-model__trigger-name">{name}</span><span className="sl-model__trigger-level">· {level}</span>
      <ChevronDown size={12} className={visible ? 'is-open' : ''} aria-hidden="true" />
    </button>

    <div className={`sl-model__panel${view === 'models' ? ' sl-model__panel--models' : ''}${visible ? ' is-open' : ''}`}
      id={`${id}-panel`} role="dialog" aria-hidden={!visible} inert={!visible} aria-label={view === 'models' ? '选择模型' : '推理强度'}>
      {view === 'strength' ? <>
        <div className="sl-model__strength-head">
          <button type="button" className={`sl-model__zap${fastMode ? ' is-active' : ''}`} aria-pressed={fastMode}
            aria-label={fastMode ? '关闭极速模式' : '开启极速模式'}
            title={fastMode ? '极速模式已开启 ⚡（致敬 Codex，其实没什么用）' : '极速模式（致敬 Codex，其实没什么用）'}
            onClick={() => setFastMode(v => !v)}><Zap size={14} aria-hidden="true" /></button>
          <button ref={modelButton} type="button" className="sl-model__strength-copy" title={`切换端点：${name}`} onClick={() => { setQuery(''); setView('models') }}>
            <span className="sl-model__strength-name" id={`${id}-level`}>{level}</span>
            <span className="sl-model__current-model"><span>{name}</span><ChevronRight size={12} aria-hidden="true" /></span>
          </button>
          <button type="button" className="sl-model__reset" aria-label="恢复跟随 Agent 默认" title="恢复跟随 Agent 默认"
            disabled={!canReset} onClick={resetToDefault}><RotateCcw size={14} aria-hidden="true" /></button>
        </div>
        <div ref={trackWrap} className={`sl-model__track-wrap${activeDragRatio !== null ? ' is-dragging' : ''}${!canAdjust ? ' is-disabled' : ''}`}
          style={{ '--slider-ratio': String(sliderRatio) } as CSSProperties}>
          <div className={`sl-model__track${atMax ? ' is-max' : ''}`} aria-hidden="true">
            {canAdjust && <span className="sl-model__track-fill">
              {atMax && <span className="sl-model__sparks">{sparks}</span>}
            </span>}
            {canAdjust && <span className="sl-model__range-stops">
              {[undefined, ...efforts].map((item, i) => <i key={item ?? 'default'}
                className={`${i < displayPos - 0.15 ? 'is-filled' : ''}${Math.abs(displayPos - i) < 0.24 ? ' is-covered' : ''}`.trim() || undefined}
                style={{ left: `${(i / maxSteps) * 100}%` }} />)}
            </span>}
            <span className="sl-model__thumb-rail"><span className="sl-model__thumb" /></span>
          </div>
          <input type="range" className="sl-model__range" min={0} max={maxSteps} step={1} value={effortIndex}
            aria-label="推理强度" aria-valuetext={level} aria-describedby={`${id}-help`} disabled={!canAdjust}
            onPointerDown={onRangePointerDown}
            onChange={event => { if (!dragActive.current) onEffortChange(efforts[Number(event.target.value) - 1]) }} />
          {capabilitiesMissing && <span className="sl-model__capability-note" role="status">请更新并重启后端</span>}
        </div>
        <span className="sl-model__sr-only" id={`${id}-help`}>{strengthHelp}</span>
      </> : <>
        <div className="sl-model__models-head"><button type="button" className="sl-model__back" aria-label="返回推理强度" onClick={() => setView('strength')}><ArrowLeft size={15} aria-hidden="true" /></button><span>选择模型</span></div>
        {showSearch && <label className="sl-model__search"><Search size={14} aria-hidden="true" />
          <input ref={searchInput} value={query} onChange={event => setQuery(event.target.value)} placeholder="搜索端点…" aria-label="搜索端点"
            onKeyDown={event => { if (event.key === 'ArrowDown') { event.preventDefault(); modelList.current?.querySelector<HTMLButtonElement>('[role="radio"]')?.focus({ preventScroll: true }) } }} />
        </label>}
        <div ref={modelList} className="sl-model__list scrollbar-slim" role="radiogroup" aria-label="选择模型" onKeyDown={listKeys}>
          {!trimmedQuery && <>
            <button type="button" className={`sl-model__option sl-model__option--inherit${!value ? ' is-selected' : ''}`} role="radio" aria-checked={!value}
              title={inheritedEndpoint ? `跟随 Agent（${inheritedEndpoint}）` : '跟随 Agent'} onClick={() => chooseModel('')}>
              <span className="sl-model__option-main"><span className="sl-model__option-label">跟随 Agent</span>{inheritedEndpoint && <span className="sl-model__option-meta">{inheritedEndpoint}</span>}</span>
              {!value && <Check size={14} aria-hidden="true" />}
            </button>
            {filtered.length > 0 && <div className="sl-model__divider" role="separator" />}
          </>}
          {filtered.map(model => {
            const label = endpointLabel(model)
            return <button key={model.id} type="button" className={`sl-model__option${value === model.id ? ' is-selected' : ''}`} role="radio" aria-checked={value === model.id} title={label} onClick={() => chooseModel(model.id)}>
              <span className="sl-model__option-label">{label}</span>
              {value === model.id && <Check size={14} aria-hidden="true" />}
            </button>
          })}
          {loading && !models.length && <p className="sl-model__notice" role="status">正在读取模型…</p>}
          {!loading && !error && !filtered.length && <p className="sl-model__notice" role="status">{trimmedQuery ? '没有找到相关端点' : '还没有其他可选端点'}</p>}
        </div>
        {error && <div className="sl-model__error" role="status"><span>暂时无法更新模型</span>{onRetry && <button type="button" onClick={onRetry}>重试</button>}</div>}
      </>}
    </div>
  </div>
}
