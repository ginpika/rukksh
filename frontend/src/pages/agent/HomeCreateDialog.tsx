import { useLayoutEffect, useRef } from 'react'
import { Bot, UsersRound, X } from 'lucide-react'
import './homeCreateDialog.css'

export default function HomeCreateDialog({
  disableGroup,
  onCreateGroup,
  onClose,
}: {
  disableGroup: boolean
  onCreateGroup: () => void
  onClose: () => void
}) {
  const dialogRef = useRef<HTMLDialogElement>(null)
  const backdropPress = useRef(false)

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
      className="sl-create"
      aria-labelledby="sl-create-title"
      onCancel={event => {
        event.preventDefault()
        onClose()
      }}
      onPointerDown={event => {
        backdropPress.current = event.target === event.currentTarget
      }}
      onClick={event => {
        if (backdropPress.current && event.target === event.currentTarget) onClose()
      }}
    >
      <div className="sl-create__box">
        <header className="sl-create__head">
          <h2 id="sl-create-title">新建</h2>
          <button
            type="button"
            className="sl-chat__icon"
            aria-label="关闭新建窗口"
            title="关闭（Esc）"
            onClick={onClose}
          >
            <X size={16} />
          </button>
        </header>

        <div className="sl-create__grid">
          <a
            href="#/multi-agent/new"
            className="sl-create__card"
            onClick={onClose}
          >
            <span className="sl-create__icon" aria-hidden="true">
              <Bot size={22} />
            </span>
            <strong className="sl-create__card-title">创建新智能体</strong>
            <span className="sl-create__card-desc">配置角色、提示词与专属模型，作为独立成员对话</span>
          </a>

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
        </div>
      </div>
    </dialog>
  )
}
