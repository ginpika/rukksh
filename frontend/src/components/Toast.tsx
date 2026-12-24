import { AppIcon } from './AppIcon'
import { useContext, useEffect, useEffectEvent, useState, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import { PortalAppearanceContext } from './portalAppearance'

/**
 * Tailwind 风格轻提示（message box）：视口顶部居中悬浮卡片，
 * 所有实例进入共享通知栈；成功提示自动关闭，错误保留到明确关闭。
 * 用于替代提交成功横幅与页内错误提示，避免挤占、破坏原有布局。
 * 通知栈挂在 body 下，避免被页面容器裁剪，保证弹窗内提交后的信息可见。
 */
export type ToastKind = 'success' | 'error'

export default function Toast({
  message,
  kind = 'success',
  duration,
  onClose,
}: {
  /** 提示内容（null = 不渲染；变化时重触发入场动画与计时） */
  message: ReactNode
  kind?: ToastKind
  /** 停留时长（毫秒）；0 表示常驻。默认成功 4500ms，错误常驻。 */
  duration?: number
  onClose: () => void
}) {
  const appearance = useContext(PortalAppearanceContext)
  /** 入场/退场动画开关（false = 透明 + 上移） */
  const [shown, setShown] = useState(false)
  const host = typeof document === 'undefined' ? null : document.getElementById('toast-stack')
  const [previousMessage, setPreviousMessage] = useState(message)
  const [hovered, setHovered] = useState(false)
  const [focused, setFocused] = useState(false)
  const closeToast = useEffectEvent(onClose)
  if (!Object.is(previousMessage, message)) {
    setPreviousMessage(message)
    setHovered(false)
    setFocused(false)
    setShown(false)
  }

  useEffect(() => {
    if (message === null) return
    const raf = requestAnimationFrame(() => setShown(true))
    return () => cancelAnimationFrame(raf)
  }, [message])

  useEffect(() => {
    const stay = duration ?? (kind === 'error' ? 0 : 4500)
    if (message === null || stay <= 0 || hovered || focused) return
    const hide = setTimeout(() => setShown(false), stay)
    const close = setTimeout(() => closeToast(), stay + 300)
    return () => {
      clearTimeout(hide)
      clearTimeout(close)
    }
  }, [message, duration, kind, hovered, focused])

  if (message === null || !host) return null

  return createPortal(
      <div
        role={kind === 'error' ? 'alert' : 'status'}
        onMouseEnter={() => setHovered(true)}
        onMouseLeave={() => setHovered(false)}
        onFocusCapture={() => setFocused(true)}
        onBlurCapture={event => { if (!event.currentTarget.contains(event.relatedTarget)) setFocused(false) }}
        className={`toast-card toast-card--${kind} pointer-events-auto flex w-max max-w-full shrink-0 items-center gap-2.5 rounded-lg border border-line border-l-4 bg-bg/95 px-4 py-3 backdrop-blur-md transition-all duration-300 ${
          kind === 'error' ? 'border-l-danger' : 'border-l-ok'
        } ${shown ? 'translate-y-0 opacity-100' : '-translate-y-3 opacity-0'}${appearance ? ` ${appearance}` : ' rukksh-surface'}`}
      >
        {kind === 'error' ? (
          <AppIcon name="alert" className="h-4 w-4 shrink-0 text-danger" />
        ) : (
          <AppIcon name="success" className="h-4 w-4 shrink-0 text-ok" />
        )}
        <div className="scrollbar-slim max-h-[45dvh] min-w-0 flex-1 select-text overflow-y-auto whitespace-pre-wrap break-words text-sm leading-relaxed text-fg">{message}</div>
        <button type="button" aria-label="关闭通知" onClick={() => onClose()} className="flex h-8 w-8 shrink-0 items-center justify-center rounded-md text-muted transition hover:bg-fg/10 hover:text-fg focus-visible:outline-2 focus-visible:outline-accent"><AppIcon name="close" size={15} /></button>
      </div>,
    host,
  )
}
