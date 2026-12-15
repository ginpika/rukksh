import { useEffect, useRef, useState, type FormEvent } from 'react'
import { createPortal } from 'react-dom'
import { AppIcon } from '../../components/AppIcon'
import { graphErrorText } from './graphModel'

type Props = {
  open: boolean
  suggestedTypes: string[]
  onClose: () => void
  onCreate: (name: string, type: string) => Promise<void>
}

function CreateEntityDialogBody({
  suggestedTypes,
  onClose,
  onCreate,
}: Omit<Props, 'open'>) {
  const [name, setName] = useState('')
  const [type, setType] = useState('')
  const [saving, setSaving] = useState(false)
  const [err, setErr] = useState('')
  const backdropPress = useRef(false)

  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key !== 'Escape' || event.isComposing) return
      event.preventDefault()
      event.stopPropagation()
      if (!saving) onClose()
    }
    window.addEventListener('keydown', onKeyDown, true)
    return () => window.removeEventListener('keydown', onKeyDown, true)
  }, [onClose, saving])

  const quickTypes = [...new Set(['CONCEPT', 'ANCHOR', ...suggestedTypes])].slice(0, 6)

  const submit = async (ev: FormEvent) => {
    ev.preventDefault()
    const cleanName = name.trim()
    if (!cleanName || saving) return
    setSaving(true)
    setErr('')
    try {
      await onCreate(cleanName, type.trim())
      onClose()
    } catch (e: unknown) {
      setErr(graphErrorText(e))
    } finally {
      setSaving(false)
    }
  }

  return createPortal(
    <div
      className="rukksh-surface kg-modal-overlay"
      onPointerDown={e => {
        backdropPress.current = e.target === e.currentTarget
      }}
      onClick={e => {
        if (!saving && backdropPress.current && e.target === e.currentTarget) onClose()
      }}
    >
      <form
        role="dialog"
        aria-modal="true"
        aria-labelledby="kg-create-entity-title"
        className="kg-modal kn-dialog"
        onSubmit={ev => void submit(ev)}
      >
        <header className="kg-modal__head">
          <div>
            <h3 id="kg-create-entity-title">新增实体</h3>
            <p>同名实体不会重复创建，将并入并更新其类型。</p>
          </div>
          <button type="button" aria-label="关闭新增实体窗口" disabled={saving} onClick={onClose}>
            <AppIcon name="close" size={16} />
          </button>
        </header>

        {err && (
          <p className="kg-form-err" role="alert">
            {err}
          </p>
        )}

        <label className="kg-field">
          <span>实体名称</span>
          <input
            id="new-entity-name"
            autoFocus
            value={name}
            onChange={e => setName(e.target.value)}
            placeholder="例如：星河计划、工作台"
            spellCheck={false}
          />
        </label>

        <label className="kg-field">
          <span>实体类型</span>
          <input
            id="new-entity-type"
            value={type}
            onChange={e => setType(e.target.value)}
            placeholder="自由输入，留空默认 CONCEPT"
            spellCheck={false}
          />
        </label>

        {quickTypes.length > 0 && (
          <div className="kg-type-chips" aria-label="常用类型">
            {quickTypes.map(tp => (
              <button
                key={tp}
                type="button"
                aria-pressed={type.trim().toUpperCase() === tp}
                onClick={() => setType(tp)}
              >
                {tp}
              </button>
            ))}
          </div>
        )}

        <footer className="kg-modal__foot">
          <button type="button" className="kg-btn-ghost" disabled={saving} onClick={onClose}>
            取消
          </button>
          <button
            type="submit"
            className="kg-btn-primary"
            disabled={saving || !name.trim()}
          >
            {saving ? '创建中…' : '创建实体'}
          </button>
        </footer>
      </form>
    </div>,
    document.body,
  )
}

export default function CreateEntityModal({ open, suggestedTypes, onClose, onCreate }: Props) {
  if (!open) return null
  return (
    <CreateEntityDialogBody
      suggestedTypes={suggestedTypes}
      onClose={onClose}
      onCreate={onCreate}
    />
  )
}
