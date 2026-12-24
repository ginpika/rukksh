import { forwardRef, type ButtonHTMLAttributes, type ReactNode } from 'react'

type BtnVariant = 'primary' | 'outline' | 'quiet' | 'danger'

/* ---------------------------------------------------------- Button 组件 */

export type ButtonProps = ButtonHTMLAttributes<HTMLButtonElement> & {
  variant?: BtnVariant
  /** sm 用于密集场景（表格操作列、工具栏） */
  size?: 'sm' | 'md'
  radius?: string
  children?: ReactNode
}

export const Button = forwardRef<HTMLButtonElement, ButtonProps>(function Button(
  { variant = 'outline', size = 'md', radius = '', className = '', children, type = 'button', ...rest },
  ref,
) {
  return (
    <button
      ref={ref}
      type={type}
      className={`ui-btn ui-btn--${variant}${radius ? ` ${radius}` : ''}${
        size === 'sm' ? ' ui-btn--sm' : ''
      }${className ? ` ${className}` : ''}`}
      {...rest}
    >
      {children}
    </button>
  )
})

export function Control({
  children,
  className = '',
}: {
  children: ReactNode
  className?: string
}) {
  return <div className={`ui-control${className ? ` ${className}` : ''}`}>{children}</div>
}
