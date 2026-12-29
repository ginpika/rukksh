import { useLayoutEffect, useRef, useState } from 'react'
import { Pencil, X } from 'lucide-react'
import { ApiError, type SessionItem } from '../../api/client'
import './homeCreateDialog.css'

export default function HomeRenameSessionDialog({
  session,
  onSave,
  onClose,
}: {
  session: SessionItem
  onSave: (title: string) => Promise<void>
  onClose: () => void
}) {
  const dialogRef = useRef<HTMLDialogElement>(null)
  const inputRef = useRef<HTMLInputElement>(null)
  const backdropPress = useRef(false)
  const [title, setTitle] = useState(session.title ?? '')
  const [error, setError] = useState('')
  const [saving, setSaving] = useState(false)
  const clean = title.trim()

  async function submit() {
    if (!clean || saving) return
    setSaving(true)
    setError('')
    try {
      await onSave(clean)
    } catch (e) {
      let message = '未能重命名会话，请稍后重试。'
      if (e instanceof ApiError && (e.status === 400 || e.status === 409)) {
        try { message = JSON.parse(e.body).message || message } catch { /* Keep generic feedback. */ }
      }
      setError(message)
      setSaving(false)
    }
  }

  useLayoutEffect(() => {
    const dialog = dialogRef.current
    dialog?.showModal()
    const input = inputRef.current
    input?.focus()
    input?.select()
    return () => {
      dialog?.close()
    }
  }, [])

  return (
    <dialog
      ref={dialogRef}
      id="rukksh-home-rename-session"
      className="rukksh-surface sl-create"
      aria-labelledby="sl-rename-session-title"
      onCancel={event => {
        event.preventDefault()
        if (!saving) onClose()
      }}
      onPointerDown={event => {
        backdropPress.current = event.target === event.currentTarget
      }}
      onClick={event => {
        if (!saving && backdropPress.current && event.target === event.currentTarget) onClose()
      }}
    >
      <div className="sl-create__box">
        <header className="sl-create__head">
          <h2 id="sl-rename-session-title">重命名会话</h2>
          <button
            type="button"
            className="sl-chat__icon"
            aria-label="关闭重命名窗口"
            title="关闭（Esc）"
            disabled={saving}
            onClick={onClose}
          >
            <X size={16} />
          </button>
        </header>

        <form className="sl-create__form" onSubmit={event => { event.preventDefault(); void submit() }}>
          <label htmlFor="sl-rename-session-input">会话名称</label>
          <div className="sl-create__field">
            <span aria-hidden="true"><Pencil size={16} /></span>
            <input
              ref={inputRef}
              id="sl-rename-session-input"
              required
              autoComplete="off"
              maxLength={120}
              disabled={saving}
              placeholder="输入会话名称"
              value={title}
              aria-invalid={!!error}
              onChange={event => { setTitle(event.target.value); setError('') }}
              onKeyDown={event => {
                if (event.key === 'Enter' && (event.nativeEvent.isComposing || event.keyCode === 229)) event.preventDefault()
              }}
            />
          </div>
          {error ? <p role="alert">{error}</p> : <p>自定义名称不会改变会话的排序或消息内容。</p>}
          <footer>
            <button type="button" disabled={saving} onClick={onClose}>取消</button>
            <button type="submit" disabled={saving || !clean}>{saving ? '保存中…' : '保存'}</button>
          </footer>
        </form>
      </div>
    </dialog>
  )
}
