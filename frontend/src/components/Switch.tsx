import type { ReactNode } from 'react'

export type SwitchProps = {
  checked: boolean
  onChange: (checked: boolean) => void
  disabled?: boolean
  id?: string
  ariaLabel?: string
  ariaLabelledBy?: string
  /** Optional visible text rendered beside the sliding switch */
  label?: ReactNode
  /** Keep native checkbox role by default for broad test/form compatibility, or opt into role="switch". */
  asSwitchRole?: boolean
  size?: 'sm' | 'md'
  className?: string
}

/** 共享平滑滑动开关：基于原生 checkbox 保证键盘/无障碍/自动化兼容，视觉采用统一平滑胶囊轨道。 */
export function Switch({
  checked,
  onChange,
  disabled,
  id,
  ariaLabel,
  ariaLabelledBy,
  label,
  asSwitchRole = false,
  size = 'md',
  className = '',
}: SwitchProps) {
  const control = (
    <span className={`sl-switch${size === 'sm' ? ' sl-switch--sm' : ''}${checked ? ' is-checked' : ''}${disabled ? ' is-disabled' : ''}${!label && className ? ` ${className}` : ''}`}>
      <input
        id={id}
        type="checkbox"
        role={asSwitchRole ? 'switch' : undefined}
        aria-label={ariaLabel}
        aria-labelledby={ariaLabelledBy}
        checked={checked}
        disabled={disabled}
        className="sl-switch__input"
        onChange={e => onChange(e.target.checked)}
      />
      <span className="sl-switch__track" aria-hidden="true">
        <span className="sl-switch__thumb" />
      </span>
    </span>
  )
  if (!label) return control
  return (
    <label className={`sl-switch-field${disabled ? ' is-disabled' : ''}${className ? ` ${className}` : ''}`}>
      {control}
      <span className="sl-switch-field__label">{label}</span>
    </label>
  )
}
