import { useLayoutEffect, useRef, type ReactNode } from 'react'
import { X } from 'lucide-react'
import './sessionPanel.css'

export default function SessionDialog({ label, className, busy, onClose, children }: {
  label: string; className: string; busy?: boolean; onClose: () => void; children: ReactNode
}) {
  const dialog = useRef<HTMLDialogElement>(null)
  const backdropPress = useRef(false)
  useLayoutEffect(() => {
    const node = dialog.current!
    node.showModal()
    return () => node.close()
  }, [])
  return <dialog ref={dialog} className={`rukksh-surface session-panel ${className}`} aria-label={label}
    onCancel={event => { event.preventDefault(); if (!busy) onClose() }}
    onPointerDown={event => { backdropPress.current = event.target === dialog.current }}
    onClick={event => { if (backdropPress.current && event.target === dialog.current && !busy) onClose() }}>
    <div>
      <button type="button" className="sl-chat__icon session-close" aria-label={`关闭${label}`} disabled={busy} onClick={onClose}>
        <X size={18} />
      </button>
      <div className="session-scroll scrollbar-slim">{children}</div>
    </div>
  </dialog>
}
