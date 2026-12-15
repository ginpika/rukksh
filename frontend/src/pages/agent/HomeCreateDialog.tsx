import { useLayoutEffect, useRef, useState } from 'react'
import { Bot, UsersRound, X } from 'lucide-react'
import { ApiError, createMaPeer, type MaPeer } from '../../api/client'
import './homeCreateDialog.css'

export default function HomeCreateDialog({
  disableGroup,
  onCreated,
  onCreateGroup,
  onClose,
}: {
  disableGroup: boolean
  onCreated: (peer: MaPeer) => void
  onCreateGroup: () => void
  onClose: () => void
}) {
  const dialogRef = useRef<HTMLDialogElement>(null)
  const backdropPress = useRef(false)
  const [quick, setQuick] = useState(false)
  const [name, setName] = useState('')
  const [error, setError] = useState('')
  const [saving, setSaving] = useState(false)
  const clean = name.trim()

  async function create() {
    if (!clean || saving) return
    if (clean.startsWith('@')) { setError('名称不能以 @ 开头'); return }
    setSaving(true)
    setError('')
    let peer: MaPeer
    try {
      peer = await createMaPeer({ name: clean })
    } catch (e) {
      let message = '未能创建智能体，请稍后重试。'
      if (e instanceof ApiError && e.status === 400) {
        try { message = JSON.parse(e.body).message || message } catch { /* Keep generic feedback. */ }
      }
      setError(message)
      setSaving(false)
      return
    }
    onCreated(peer)
  }

  useLayoutEffect(() => {
    const dialog = dialogRef.current
    dialog?.showModal()
    return () => {
      dialog?.close()
    }
  }, [])

  return (
    <dialog
      ref={dialogRef}
      id="rukksh-home-create"
      className="rukksh-surface sl-create"
      aria-labelledby="sl-create-title"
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
          <h2 id="sl-create-title">{quick ? '快速创建智能体' : '新建'}</h2>
          <button
            type="button"
            className="sl-chat__icon"
            aria-label="关闭新建窗口"
            title="关闭（Esc）"
            disabled={saving}
            onClick={onClose}
          >
            <X size={16} />
          </button>
        </header>

        {quick ? <form className="sl-create__form" onSubmit={event => { event.preventDefault(); void create() }}>
          <label htmlFor="sl-create-name">智能体名称</label>
          <div className="sl-create__field">
            <span aria-hidden="true">{clean ? Array.from(clean)[0] : <Bot size={18} />}</span>
            <input id="sl-create-name" autoFocus required autoComplete="off" maxLength={24}
              disabled={saving} placeholder="输入名称" value={name} aria-invalid={!!error}
              onChange={event => { setName(event.target.value); setError('') }}
              onKeyDown={event => {
                if (event.key === 'Enter' && (event.nativeEvent.isComposing || event.keyCode === 229)) event.preventDefault()
              }} />
            <small>{name.length}/24</small>
          </div>
          {error ? <p role="alert">{error}</p> : <p>使用默认模型。创建后可在智能体页设置角色和头像。</p>}
          <footer>
            <button type="button" disabled={saving} onClick={() => { setQuick(false); setError('') }}>返回</button>
            <button type="submit" disabled={saving || !clean}>{saving ? '创建中…' : '创建并对话'}</button>
          </footer>
        </form> : <div className="sl-create__grid">
          <button type="button" className="sl-create__card" onClick={() => setQuick(true)}>
            <span className="sl-create__icon" aria-hidden="true">
              <Bot size={22} />
            </span>
            <strong className="sl-create__card-title">创建新智能体</strong>
            <span className="sl-create__card-desc">输入名称即可开始对话，稍后可完善角色设置</span>
          </button>

          <button
            type="button"
            className="sl-create__card"
            disabled={disableGroup}
            onClick={() => {
              onClose()
              onCreateGroup()
            }}
          >
            <span className="sl-create__icon" aria-hidden="true">
              <UsersRound size={22} />
            </span>
            <strong className="sl-create__card-title">创建群聊</strong>
            <span className="sl-create__card-desc">邀请多位智能体共同讨论，支持 @点名 与项目记忆</span>
          </button>
        </div>}
      </div>
    </dialog>
  )
}
