import { AppIcon } from './AppIcon'
import { Fragment, useContext, useEffect, useId, useLayoutEffect, useRef, useState, type KeyboardEvent } from 'react'
import { createPortal } from 'react-dom'
import { PortalAppearanceContext } from './portalAppearance'
import { filterSelectOptions, findTypeaheadOption, nextSelectValue, selectPosition, type SelectOption } from './selectModel'

export type { SelectOption } from './selectModel'

export type SelectProps = {
  id?: string
  value: string
  onChange: (value: string) => void
  options: SelectOption[]
  label?: string
  ariaDescribedBy?: string
  disabled?: boolean
  searchable?: boolean
  searchPlaceholder?: string
  emptyMessage?: string
  size?: 'xs' | 'sm' | 'md' | 'compact'
  variant?: 'default' | 'subtle' | 'ghost'
  align?: 'start' | 'end'
  menuMinWidth?: number
  className?: string
  triggerClassName?: string
  menuClassName?: string
  menuHost?: HTMLElement | null
  placeholder?: string
}

function isTriggerClippedOut(el: HTMLElement, rect: DOMRect): boolean {
  let parent = el.parentElement
  while (parent && parent !== document.body && parent !== document.documentElement) {
    const style = getComputedStyle(parent)
    const overflowY = style.overflowY
    if (overflowY === 'auto' || overflowY === 'scroll' || overflowY === 'hidden' || overflowY === 'clip') {
      const box = parent.getBoundingClientRect()
      if (rect.bottom <= box.top + 1 || rect.top >= box.bottom - 1) return true
    }
    parent = parent.parentElement
  }
  return false
}

/** 共享自定义下拉框：键盘导航、首字跳转、搜索清空、视口翻转与 `<dialog>` 顶层适配。 */
export function Select({
  id: explicitId,
  value,
  onChange,
  options,
  label,
  ariaDescribedBy,
  disabled = false,
  searchable = false,
  searchPlaceholder = '搜索选项…',
  emptyMessage,
  size = 'md',
  variant = 'default',
  align = 'start',
  menuMinWidth = 180,
  className = '',
  triggerClassName = '',
  menuClassName = '',
  menuHost,
  placeholder = '请选择',
}: SelectProps) {
  const appearance = useContext(PortalAppearanceContext)
  const [open, setOpen] = useState(false)
  const [search, setSearch] = useState('')
  const [highlight, setHighlight] = useState(value)
  const [position, setPosition] = useState<{
    left: number
    top: number
    bottom?: number
    width: number
    maxHeight: number
    above: boolean
    inSurface: boolean
  } | null>(null)
  const [host, setHost] = useState<HTMLElement | null>(null)
  const trigger = useRef<HTMLButtonElement>(null)
  const menu = useRef<HTMLDivElement>(null)
  const searchInput = useRef<HTMLInputElement>(null)
  const typeahead = useRef<{ query: string; timer: number | null }>({ query: '', timer: null })
  const reactId = useId()
  const id = explicitId || reactId
  const current = options.find(o => o.value === value)
  const filtered = filterSelectOptions(options, search)
  const highlightedIndex = filtered.findIndex(o => o.value === highlight && !o.disabled)
  const activeIndex = highlightedIndex >= 0 ? highlightedIndex : filtered.findIndex(o => !o.disabled)
  const activeId = activeIndex >= 0 ? `${reactId}-${activeIndex}` : undefined

  const close = (restoreFocus = false) => {
    setOpen(false)
    if (restoreFocus) trigger.current?.focus({ preventScroll: true })
  }

  const show = (last = false) => {
    if (disabled) return
    const enabled = options.filter(option => !option.disabled)
    setSearch('')
    setHighlight(current && !current.disabled ? current.value : (last ? enabled.at(-1)?.value : enabled[0]?.value) ?? '')
    setOpen(true)
  }

  useEffect(() => () => {
    if (typeahead.current.timer !== null) window.clearTimeout(typeahead.current.timer)
  }, [])

  useLayoutEffect(() => {
    if (!open) return
    const triggerEl = trigger.current
    const topDialog = triggerEl?.closest<HTMLElement>('dialog[open]')
    const roleDialog = triggerEl?.closest<HTMLElement>('[role="dialog"]')
    setHost(menuHost ?? topDialog ?? roleDialog ?? document.body)
    const viewport = window.visualViewport
    const update = (event?: Event) => {
      if (event?.target instanceof Node && menu.current?.contains(event.target)) return
      const el = trigger.current
      if (!el) return
      const rect = el.getBoundingClientRect()
      if (rect.width === 0 && rect.height === 0) { setOpen(false); return }
      if (rect.bottom < 0 || rect.top > window.innerHeight || isTriggerClippedOut(el, rect)) {
        setOpen(false)
        return
      }
      const offsetLeft = viewport?.offsetLeft ?? 0
      const offsetTop = viewport?.offsetTop ?? 0
      const vw = viewport?.width ?? window.innerWidth
      const vh = viewport?.height ?? window.innerHeight
      const next = selectPosition(
        {
          left: rect.left - offsetLeft,
          width: rect.width,
          top: rect.top - offsetTop,
          bottom: rect.bottom - offsetTop,
        },
        { width: vw, height: vh },
        menuMinWidth,
        align,
      )
      const top = next.top + offsetTop
      const bottom = next.above ? Math.max(8, window.innerHeight - top) : undefined
      setPosition({ ...next, left: next.left + offsetLeft, top, bottom, inSurface: Boolean(el.closest('.rukksh-surface')) })
    }
    update()
    window.addEventListener('resize', update)
    window.addEventListener('scroll', update, true)
    viewport?.addEventListener('resize', update)
    viewport?.addEventListener('scroll', update)
    return () => {
      window.removeEventListener('resize', update)
      window.removeEventListener('scroll', update, true)
      viewport?.removeEventListener('resize', update)
      viewport?.removeEventListener('scroll', update)
    }
  }, [align, menuHost, menuMinWidth, open])

  useEffect(() => {
    if (!open) return
    const outside = (e: PointerEvent) => {
      if (!trigger.current?.contains(e.target as Node) && !menu.current?.contains(e.target as Node)) setOpen(false)
    }
    document.addEventListener('pointerdown', outside)
    return () => document.removeEventListener('pointerdown', outside)
  }, [open])

  const visible = open && !!position && !!host && !disabled
  useEffect(() => {
    if (visible && searchable) searchInput.current?.focus({ preventScroll: true })
  }, [visible, searchable])

  useEffect(() => {
    if (!visible) return
    const list = menu.current?.querySelector<HTMLElement>('[role="listbox"]')
    const option = list?.querySelector<HTMLElement>('[data-highlighted="true"]')
    if (!list || !option) return
    const viewport = list.getBoundingClientRect()
    const item = option.getBoundingClientRect()
    // Scroll the options only; scrollIntoView can also move the surrounding page.
    if (item.top < viewport.top) list.scrollTop -= viewport.top - item.top
    else if (item.bottom > viewport.bottom) list.scrollTop += item.bottom - viewport.bottom
  }, [highlight, visible, search])

  const choose = (option: SelectOption) => {
    if (option.disabled) return
    onChange(option.value)
    close(true)
  }

  const keyDown = (e: KeyboardEvent<HTMLElement>) => {
    if (e.nativeEvent.isComposing || e.keyCode === 229) return
    if (e.key === 'Escape' && open) {
      e.preventDefault()
      e.stopPropagation()
      close(true)
      return
    }
    if (e.key === 'Tab' && open) {
      close(e.target === searchInput.current)
      return
    }
    if (!open && ['ArrowDown', 'ArrowUp', 'Enter', ' '].includes(e.key)) {
      e.preventDefault()
      show(e.key === 'ArrowUp')
      return
    }
    if (!open && !searchable && e.key.length === 1 && !e.ctrlKey && !e.metaKey && !e.altKey) {
      const nextQuery = typeahead.current.query + e.key
      typeahead.current.query = nextQuery
      if (typeahead.current.timer !== null) window.clearTimeout(typeahead.current.timer)
      typeahead.current.timer = window.setTimeout(() => {
        typeahead.current.query = ''
        typeahead.current.timer = null
      }, 500)
      const hit = findTypeaheadOption(options, nextQuery, value)
      if (hit) {
        e.preventDefault()
        onChange(hit.value)
      }
      return
    }
    if (!open) return
    if ((e.key === 'Home' || e.key === 'End') && e.target === searchInput.current) return
    if (['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(e.key)) {
      e.preventDefault()
      setHighlight(nextSelectValue(filtered, highlight, e.key))
    } else if (e.key === 'Enter' || (e.key === ' ' && e.target === trigger.current)) {
      e.preventDefault()
      if (filtered[activeIndex]) choose(filtered[activeIndex])
    } else if (!searchable && e.key.length === 1 && !e.ctrlKey && !e.metaKey && !e.altKey) {
      const nextQuery = typeahead.current.query + e.key
      typeahead.current.query = nextQuery
      if (typeahead.current.timer !== null) window.clearTimeout(typeahead.current.timer)
      typeahead.current.timer = window.setTimeout(() => {
        typeahead.current.query = ''
        typeahead.current.timer = null
      }, 500)
      const hit = findTypeaheadOption(filtered, nextQuery, highlight)
      if (hit) {
        e.preventDefault()
        setHighlight(hit.value)
      }
    }
  }

  const sizeClass = `sl-select__trigger--${size}`
  const variantClass = variant !== 'default' ? ` sl-select__trigger--${variant}` : ''
  const optionSizeClass = size === 'md' ? ' sl-select__option--md' : size === 'xs' ? ' sl-select__option--xs' : ''
  const emptyText = emptyMessage ?? (options.length === 0 ? '暂无可选项' : '没有匹配的选项')
  const portalAppearance = appearance || (position?.inSurface ? 'rukksh-surface' : '')

  return (
    <div className={`sl-select ${className}`}>
      <button
        ref={trigger}
        id={explicitId}
        type="button"
        role="combobox"
        aria-label={label}
        aria-describedby={ariaDescribedBy}
        aria-haspopup="listbox"
        aria-controls={visible ? `${id}-list` : undefined}
        aria-expanded={visible}
        aria-activedescendant={!searchable && visible ? activeId : undefined}
        disabled={disabled}
        onKeyDown={keyDown}
        onClick={() => (open ? close() : show())}
        className={`ui-input sl-select__trigger ${sizeClass}${variantClass}${visible ? ' is-open' : ''}${triggerClassName ? ` ${triggerClassName}` : ''}`}
      >
        <span className={`sl-select__value${!current ? ' is-placeholder' : ''}`}>
          {current?.icon && <span className="sl-select__icon">{current.icon}</span>}
          <span className="sl-select__text">{current?.label ?? placeholder}</span>
        </span>
        <AppIcon name="chevron-down" className="sl-select__chevron" />
      </button>

      {visible && createPortal(
        <div
          ref={menu}
          className={`sl-select__menu${position.above ? ' is-above' : ''}${menuClassName ? ` ${menuClassName}` : ''}${portalAppearance ? ` ${portalAppearance}` : ''}`}
          style={{
            left: position.left,
            ...(position.above ? { bottom: position.bottom } : { top: position.top }),
            width: position.width,
            maxHeight: position.maxHeight,
          }}
          onKeyDown={keyDown}
        >
          {searchable && (
            <div className="sl-select__search-wrap">
              <AppIcon name="search" className="sl-select__search-icon" />
              <input
                ref={searchInput}
                role="combobox"
                aria-label={`搜索${label ?? '选项'}`}
                aria-controls={`${id}-list`}
                aria-expanded="true"
                aria-autocomplete="list"
                aria-activedescendant={activeId}
                value={search}
                onChange={e => { setSearch(e.target.value); setHighlight('') }}
                placeholder={searchPlaceholder}
                className="sl-select__search"
              />
              {search && (
                <button
                  type="button"
                  tabIndex={-1}
                  aria-label="清空搜索"
                  className="sl-select__search-clear"
                  onPointerDown={e => e.preventDefault()}
                  onClick={() => { setSearch(''); setHighlight(''); searchInput.current?.focus({ preventScroll: true }) }}
                >
                  <AppIcon name="close" size={12} />
                </button>
              )}
            </div>
          )}
          <div id={`${id}-list`} role="listbox" aria-label={label ?? '选项'} className="sl-select__list scrollbar-slim">
            {filtered.map((option, index) => {
              const showGroup = Boolean(option.group && option.group !== filtered[index - 1]?.group)
              const selected = option.value === value
              return (
                <Fragment key={option.value}>
                  {showGroup && <div className="sl-select__group" role="presentation">{option.group}</div>}
                  <div
                    id={`${reactId}-${index}`}
                    role="option"
                    aria-selected={selected}
                    aria-disabled={option.disabled || undefined}
                    data-highlighted={index === activeIndex}
                    onPointerMove={() => { if (!option.disabled) setHighlight(option.value) }}
                    onPointerDown={e => e.preventDefault()}
                    onClick={() => choose(option)}
                    className={`sl-select__option${optionSizeClass}${option.description ? ' has-desc' : ''}`}
                  >
                    <span className="sl-select__option-main">
                      {option.icon && <span className="sl-select__icon">{option.icon}</span>}
                      <span className="sl-select__option-copy">
                        <span>{option.label}</span>
                        {option.description && <span className="sl-select__option-desc">{option.description}</span>}
                      </span>
                    </span>
                    {selected && <AppIcon name="check" className="sl-select__check" />}
                  </div>
                </Fragment>
              )
            })}
            {!filtered.length && <p className="sl-select__empty" role="status">{emptyText}</p>}
          </div>
        </div>,
        host,
      )}
    </div>
  )
}
