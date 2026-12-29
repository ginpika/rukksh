import { useLayoutEffect, useRef, useState } from 'react'
import { Folder, X } from 'lucide-react'
import { ApiError, createProject, type Project } from '../../api/client'
import './homeCreateDialog.css'

export default function HomeCreateProjectDialog({
  onCreated,
  onClose,
}: {
  onCreated: (project: Project) => void
  onClose: () => void
}) {
  const dialogRef = useRef<HTMLDialogElement>(null)
  const backdropPress = useRef(false)
  const [name, setName] = useState('')
  const [error, setError] = useState('')
  const [saving, setSaving] = useState(false)
  const clean = name.trim()

  async function create() {
    if (!clean || saving) return
    setSaving(true)
    setError('')
    let project: Project
    try {
      project = await createProject({ name: clean, kind: 'other' })
    } catch (e) {
      let message = '未能创建项目，请稍后重试。'
      if (e instanceof ApiError && e.status === 400) {
        try { message = JSON.parse(e.body).message || message } catch { /* Keep generic feedback. */ }
      }
      setError(message)
      setSaving(false)
      return
    }
    onCreated(project)
  }

  useLayoutEffect(() => {
    const dialog = dialogRef.current
    dialog?.showModal()
    dialog?.querySelector('input')?.focus()
    return () => {
      dialog?.close()
    }
  }, [])

  return (
    <dialog
      ref={dialogRef}
      id="rukksh-home-create-project"
      className="rukksh-surface sl-create"
      aria-labelledby="sl-create-project-title"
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
          <h2 id="sl-create-project-title">新建项目</h2>
          <button
            type="button"
            className="sl-chat__icon"
            aria-label="关闭新建项目窗口"
            title="关闭（Esc）"
            disabled={saving}
            onClick={onClose}
          >
            <X size={16} />
          </button>
        </header>

        <form className="sl-create__form" onSubmit={event => { event.preventDefault(); void create() }}>
          <label htmlFor="sl-create-project-name">项目名称</label>
          <div className="sl-create__field">
            <span aria-hidden="true"><Folder size={17} /></span>
            <input
              id="sl-create-project-name"
              required
              autoComplete="off"
              maxLength={120}
              disabled={saving}
              placeholder="输入项目名称"
              value={name}
              aria-invalid={!!error}
              onChange={event => { setName(event.target.value); setError('') }}
              onKeyDown={event => {
                if (event.key === 'Enter' && (event.nativeEvent.isComposing || event.keyCode === 229)) event.preventDefault()
              }}
            />
          </div>
          {error ? <p role="alert">{error}</p> : <p>项目用于隔离与共享对话记忆，创建后可在 Dashboard 中继续完善配置。</p>}
          <footer>
            <button type="button" disabled={saving} onClick={onClose}>取消</button>
            <button type="submit" disabled={saving || !clean}>{saving ? '创建中…' : '创建项目'}</button>
          </footer>
        </form>
      </div>
    </dialog>
  )
}
