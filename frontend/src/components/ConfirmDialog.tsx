import { useId, useLayoutEffect, useRef, type ReactNode } from 'react'
import { AlertTriangle, Info, X } from 'lucide-react'
import './confirmDialog.css'

export type ConfirmDialogProps = {
  id?: string
  title: string
  description: ReactNode
  note?: ReactNode
  children?: ReactNode
  cancelLabel?: string
  confirmLabel?: string
  busyLabel?: string
  danger?: boolean
  busy?: boolean
  confirmDisabled?: boolean
  onCancel: () => void
  onConfirm: () => void
}

export default function ConfirmDialog({
  id,
  title,
  description,
  note,
  children,
  cancelLabel = '取消',
  confirmLabel = '确认',
  busyLabel = '正在处理…',
  danger = true,
  busy = false,
  confirmDisabled = false,
  onCancel,
  onConfirm,
}: ConfirmDialogProps) {
  const dialogRef = useRef<HTMLDialogElement>(null)
  const cancelRef = useRef<HTMLButtonElement>(null)
  const backdropPress = useRef(false)
  const titleId = useId()
  const descId = useId()

  useLayoutEffect(() => {
    const dialog = dialogRef.current
    if (!dialog) return
    dialog.showModal()
    if (!children) cancelRef.current?.focus({ preventScroll: true })
    return () => {
      if (dialog.open) dialog.close()
    }
  }, [children])

  return (
    <dialog
      ref={dialogRef}
      id={id}
      className="rukksh-surface sl-confirm scrollbar-slim"
      role="alertdialog"
      aria-modal="true"
      aria-labelledby={titleId}
      aria-describedby={descId}
      onCancel={event => {
        event.preventDefault()
        if (!busy) onCancel()
      }}
      onPointerDown={event => {
        backdropPress.current = event.target === event.currentTarget
      }}
      onClick={event => {
        if (!busy && backdropPress.current && event.target === event.currentTarget) onCancel()
      }}
    >
      <div className="sl-confirm__box">
        <header className="sl-confirm__head">
          <div className="sl-confirm__titlewrap">
            <span className={`sl-confirm__badge${danger ? ' is-danger' : ''}`} aria-hidden="true">
              {danger ? <AlertTriangle size={16} /> : <Info size={16} />}
            </span>
            <h2 id={titleId}>{title}</h2>
          </div>
          <button
            type="button"
            className="sl-confirm__close"
            aria-label="关闭确认窗口"
            title="关闭（Esc）"
            disabled={busy}
            onClick={onCancel}
          >
            <X size={16} />
          </button>
        </header>

        <div id={descId} className="sl-confirm__body">
          <p>{description}</p>
          {note && <p className="sl-confirm__note">{note}</p>}
          {children}
        </div>

        <footer className="sl-confirm__actions">
          <button
            ref={cancelRef}
            type="button"
            className="sl-confirm__btn sl-confirm__btn--cancel"
            disabled={busy}
            onClick={onCancel}
          >
            {cancelLabel}
          </button>
          <button
            type="button"
            className={`sl-confirm__btn${danger ? ' sl-confirm__btn--danger' : ' sl-confirm__btn--primary'}`}
            disabled={busy || confirmDisabled}
            onClick={onConfirm}
          >
            {busy ? busyLabel : confirmLabel}
          </button>
        </footer>
      </div>
    </dialog>
  )
}
