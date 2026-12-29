import { useEffect, useId, useRef, useState } from 'react'
import { Settings } from 'lucide-react'
import { Switch } from '../../components/Switch'

type Props = {
  advanced: boolean
  autoCompact: boolean
  disabled: boolean
  onChange: (key: 'showCot' | 'autoCompact', enabled: boolean) => void
}

export default function ComposerControls({ advanced, autoCompact, disabled, onChange }: Props) {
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
        <Switch checked={advanced} disabled={disabled} onChange={enabled => onChange('showCot', enabled)} ariaLabel="高级模式" asSwitchRole />
      </label>
      <p>显示模型返回的推理过程，可展开单个动作查看参数和结果。</p>
      <label>
        <span>自动压缩上下文</span>
        <Switch checked={autoCompact} disabled={disabled} onChange={enabled => onChange('autoCompact', enabled)}
          ariaLabel="自动压缩上下文" asSwitchRole />
      </label>
      <p>{autoCompact ? '对话较长时，将早期消息整理为摘要，保留原始记录。' : '保留已有摘要，可手动压缩。超出模型窗口时仍会精简本次输入。'}</p>
    </div>}
  </div>
}
