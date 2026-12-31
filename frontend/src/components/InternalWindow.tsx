import { useEffect, useId, useLayoutEffect, useRef, type ReactNode } from 'react'
import { Maximize2, Minimize2, X } from 'lucide-react'
import './internalWindow.css'

export type InternalWindowProps = {
  /** Accessible label for the internal window dialog */
  label: string
  /** Window header main region (e.g. tab strip or title) */
  chrome: ReactNode
  /** Optional actions rendered immediately before the window controls */
  actions?: ReactNode
  /** Main body region of the window */
  children: ReactNode
  /** Close the entire internal window */
  onClose: () => void
  /** Whether the window currently fills 100% of the viewport */
  maximized?: boolean
  /** Optional toggle for maximize / restore */
  onToggleMaximize?: () => void
  /** Close label for accessibility & tooltip */
  closeLabel?: string
  /** Optional extra className on the window frame */
  className?: string
  /** Optional backdrop click closes window (default: false to avoid losing form work on edge clicks) */
  closeOnBackdrop?: boolean
}

function hasActiveInnerOverlay(): boolean {
  return Boolean(
    document.querySelector(
      'dialog[open], [role="dialog"][aria-modal="true"], [role="alertdialog"], .ui-float-window, .mem-detail-overlay, .coding-studio.is-fullscreen, .kn-dialog, .cb-log-popover, .sl-date__popover, [role="listbox"]',
    ),
  )
}

function isEditableOrTerminalTarget(target: EventTarget | null): boolean {
  if (!(target instanceof Element)) return false
  return Boolean(
    target.closest(
      'input, textarea, select, [contenteditable="true"], .xterm, [role="combobox"], [role="listbox"]',
    ),
  )
}

/**
 * Reusable in-app internal window container layered directly above the main interface.
 * Provides a clean floating desktop-style frame, unified chrome header, maximize toggle,
 * top-right close control, Escape handling, and focus restoration.
 */
export default function InternalWindow({
  label,
  chrome,
  actions,
  children,
  onClose,
  maximized = false,
  onToggleMaximize,
  closeLabel = '关闭窗口',
  className,
  closeOnBackdrop = false,
}: InternalWindowProps) {
  const windowId = useId()
  const frameRef = useRef<HTMLElement>(null)
  const backdropPress = useRef(false)
  const closeRef = useRef(onClose)
  useLayoutEffect(() => { closeRef.current = onClose }, [onClose])

  useEffect(() => {
    const previousFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null
    const frame = frameRef.current
    if (frame && !frame.contains(document.activeElement)) {
      frame.focus({ preventScroll: true })
    }
    return () => {
      if (previousFocus?.isConnected) previousFocus.focus({ preventScroll: true })
    }
  }, [])

  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key !== 'Escape' || event.defaultPrevented) return
      if (event.isComposing || event.keyCode === 229) return
      if (isEditableOrTerminalTarget(event.target) || hasActiveInnerOverlay()) return
      event.preventDefault()
      closeRef.current()
    }
    window.addEventListener('keydown', onKeyDown)
    return () => window.removeEventListener('keydown', onKeyDown)
  }, [])

  return (
    <div
      className={`iw-backdrop${maximized ? ' is-maximized' : ''}`}
      data-internal-window-backdrop=""
      onPointerDown={event => {
        backdropPress.current = closeOnBackdrop && event.target === event.currentTarget
      }}
      onClick={event => {
        if (closeOnBackdrop && backdropPress.current && event.target === event.currentTarget) {
          onClose()
        }
        backdropPress.current = false
      }}
    >
      <section
        ref={frameRef}
        id={windowId}
        role="region"
        aria-label={label}
        data-internal-window=""
        tabIndex={-1}
        className={`rukksh-surface iw-window${maximized ? ' is-maximized' : ''}${className ? ` ${className}` : ''}`}
      >
        <header className="iw-chrome" data-tauri-drag-region>
          <div className="iw-chrome__main" data-tauri-drag-region>
            {chrome}
          </div>
          <div className="iw-chrome__controls" data-tauri-drag-region={maximized ? true : undefined}>
            {actions}
            {onToggleMaximize && (
              <button
                type="button"
                className="iw-ctrl iw-ctrl--maximize"
                aria-label={maximized ? '还原窗口大小' : '最大化窗口'}
                title={maximized ? '还原窗口大小' : '最大化窗口'}
                onClick={onToggleMaximize}
              >
                {maximized ? <Minimize2 size={15} aria-hidden="true" /> : <Maximize2 size={15} aria-hidden="true" />}
              </button>
            )}
            <button
              type="button"
              className="iw-ctrl iw-ctrl--close"
              aria-label={closeLabel}
              title={`${closeLabel} (Esc)`}
              onClick={onClose}
            >
              <X size={16} aria-hidden="true" />
            </button>
          </div>
        </header>
        <div className="iw-body">
          {children}
        </div>
      </section>
    </div>
  )
}
