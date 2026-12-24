import type { ReactNode } from 'react'
import { Control } from './ui'
import type { FieldProps } from './PageElements'

type PanelProps = {
  title: string
  meta?: ReactNode
  className?: string
  children: ReactNode
}

export function Panel({ title, meta, className = '', children }: PanelProps) {
  return (
    <div className={`sl-settings-section${className ? ` ${className}` : ''}`}>
      <header className="sl-settings-section__header">
        <h2 tabIndex={-1}>{title}</h2>
        {meta}
      </header>
      <div className="sl-settings-section__body">{children}</div>
    </div>
  )
}

export function Field({ label, hint, children, wrap = true, className = '' }: FieldProps) {
  return (
    <label className={`sl-settings-field${className ? ` ${className}` : ''}`}>
      <span className="sl-settings-field__label">{label}</span>
      {wrap ? <Control>{children}</Control> : children}
      {hint && <span className="sl-settings-field__hint">{hint}</span>}
    </label>
  )
}
