import type { ReactNode } from 'react'
import { Field } from '../../components/PageElements'
import { Select, type SelectProps } from '../../components/Select'
import { Button, type ButtonProps } from '../../components/ui'

export function MemorySelect({ label, hint, className, ...props }: SelectProps & { label: string; hint?: string; className?: string }) {
  return <Field label={label} hint={hint} wrap={false} className={className}><Select size="sm" label={label} {...props} /></Field>
}
export function MemoryField({ label, hint, children, className }: { label: string; hint?: string; children: ReactNode; className?: string }) {
  return <Field label={label} hint={hint} className={className}>{children}</Field>
}
export function MemoryButton(props: ButtonProps) {
  return <Button size="sm" {...props} />
}
