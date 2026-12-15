import { useCallback, useRef, useState, type ReactNode } from 'react'
import ConfirmDialog from './ConfirmDialog'

export type ConfirmOptions = {
  title: string
  description: ReactNode
  note?: ReactNode
  cancelLabel?: string
  confirmLabel?: string
  danger?: boolean
}

type PendingConfirm = ConfirmOptions & {
  resolve: (accepted: boolean) => void
}

/** 异步确认弹窗钩子：替代浏览器原生 window.confirm，保持 Rukksh 统一视觉风格。 */
export function useConfirmDialog() {
  const [pending, setPending] = useState<PendingConfirm | null>(null)
  const pendingRef = useRef<PendingConfirm | null>(null)

  const settle = useCallback((accepted: boolean) => {
    const current = pendingRef.current
    pendingRef.current = null
    setPending(null)
    current?.resolve(accepted)
  }, [])

  const confirm = useCallback((options: ConfirmOptions): Promise<boolean> => {
    if (pendingRef.current) {
      pendingRef.current.resolve(false)
      pendingRef.current = null
    }
    return new Promise<boolean>(resolve => {
      const next: PendingConfirm = { ...options, resolve }
      pendingRef.current = next
      setPending(next)
    })
  }, [])

  const dialog = pending ? (
    <ConfirmDialog
      title={pending.title}
      description={pending.description}
      note={pending.note}
      cancelLabel={pending.cancelLabel}
      confirmLabel={pending.confirmLabel}
      danger={pending.danger ?? true}
      onCancel={() => settle(false)}
      onConfirm={() => settle(true)}
    />
  ) : null

  return { confirm, dialog }
}
