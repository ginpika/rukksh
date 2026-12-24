import type { ReactNode } from 'react'
import { Control } from './ui'

type StatProps = {
  label: string
  value: string
  hint: string
  tone?: 'default' | 'accent'
}

export function Stat({ label, value, hint, tone = 'default' }: StatProps) {
  return (
    <div className="min-w-[104px]">
      <p className="ui-label">{label}</p>
      <p className={`mono mt-1.5 text-xl leading-none font-semibold ${tone === 'accent' ? 'text-accent' : 'text-fg'}`}>{value}</p>
      <p className="mt-1.5 text-2xs text-faint">{hint}</p>
    </div>
  )
}

type NoteProps = {
  children: ReactNode
  tone?: 'info' | 'warn'
}

export function Note({ children, tone = 'info' }: NoteProps) {
  const border = tone === 'warn' ? 'border-warn' : 'border-line'
  return (
    <p className={`rounded-md border border-dashed ${border} px-4 py-3 text-base leading-relaxed text-faint`}>
      {children}
    </p>
  )
}

const BADGE_TONE = {
  default: 'border-line text-muted',
  accent: 'border-accent/40 bg-accent/10 text-accent',
  ok: 'border-ok/40 bg-ok/10 text-ok',
  warn: 'border-warn/40 bg-warn/10 text-warn',
  danger: 'border-danger/40 bg-danger/10 text-danger',
}

type BadgeTone = keyof typeof BADGE_TONE

type BadgeProps = { children: ReactNode; tone?: BadgeTone }

export function Badge({ children, tone = 'default' }: BadgeProps) {
  return (
    <span
      className={`inline-flex shrink-0 items-center whitespace-nowrap rounded-full border px-2 py-0.5 text-2xs font-semibold ${BADGE_TONE[tone]}`}
    >
      {children}
    </span>
  )
}

type RowProps = {
  children: ReactNode
  onClick?: () => void
  className?: string
}

export function Row({ children, onClick, className = '' }: RowProps) {
  const cls = `flex w-full items-center border-b border-line px-3 py-3 text-left transition last:border-b-0 hover:bg-fg/5${className ? ` ${className}` : ''}`
  if (onClick)
    return (
      <button type="button" onClick={onClick} className={cls}>
        {children}
      </button>
    )
  return <div className={cls}>{children}</div>
}

type EmptyProps = { children: ReactNode }

export function Empty({ children }: EmptyProps) {
  return (
    <p className="rounded-md border border-dashed border-line px-4 py-6 text-base leading-relaxed text-faint">
      {children}
    </p>
  )
}

export type FieldProps = {
  label: string
  hint?: string
  children: ReactNode
  wrap?: boolean
  className?: string
}

export function Field({ label, hint, children, wrap = true, className = '' }: FieldProps) {
  return (
    <label className={`block${className ? ` ${className}` : ''}`}>
      <span className="ui-label mb-1 block">{label}</span>
      {wrap ? <Control>{children}</Control> : children}
      {hint ? <span className="mt-1 block text-2xs text-hint">{hint}</span> : null}
    </label>
  )
}
