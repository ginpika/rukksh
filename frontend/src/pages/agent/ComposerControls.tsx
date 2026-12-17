import { useEffect, useId, useRef, useState } from 'react'
import { Settings } from 'lucide-react'
import { Switch } from '../../components/Switch'

type Props = { advanced: boolean; disabled: boolean; onChange: (enabled: boolean) => void }

export default function ComposerControls({ advanced, disabled, onChange }: Props) {
  const [open, setOpen] = useState(false)
  const root = useRef<HTMLDivElement>(null)
  const trigger = useRef<HTMLButtonElement>(null)
  const id = useId()

  useEffect(() => {
    if (!open) return
    const dismiss = (event: Event) => {
      if (!root.current?.contains(event.target as Node)) setOpen(false)
    }
    const escape = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return
      event.preventDefault()
      setOpen(false)
      trigger.current?.focus({ preventScroll: true })
    }
    document.addEventListener('pointerdown', dismiss)
    document.addEventListener('focusin', dismiss)
    document.addEventListener('keydown', escape)
    return () => {
      document.removeEventListener('pointerdown', dismiss)
      document.removeEventListener('focusin', dismiss)
      document.removeEventListener('keydown', escape)
    }
  }, [open])

  return <div className="sl-controls" ref={root}>
    <button type="button" ref={trigger} className={`sl-chat__agent-settings${advanced ? ' is-advanced' : ''}`}
      aria-label="对话设置" aria-expanded={open} aria-haspopup="dialog" aria-controls={open ? id : undefined}
      onClick={() => setOpen(value => !value)}><Settings size={16} aria-hidden="true" /></button>
    {open && <div className="sl-controls__panel" id={id} role="dialog" aria-label="对话设置">
      <label>
        <span>高级模式</span>
        <Switch checked={advanced} disabled={disabled} onChange={onChange} ariaLabel="高级模式" asSwitchRole />
      </label>
      <p>在当前对话中实时显示模型返回的推理过程和工具调用。</p>
    </div>}
  </div>
}
