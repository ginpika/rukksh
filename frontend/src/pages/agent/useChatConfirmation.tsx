import { useCallback, useLayoutEffect, useRef, useState } from 'react'
import ConfirmDialog from './ConfirmDialog'

type Question = { title: string; description: string; note?: string; confirmLabel: string }
export type ConfirmChatAction = (question: Question) => Promise<boolean>

/** Resolve once. Navigating away cancels the decision even if the home view stays mounted. */
export function useChatConfirmation(scope: string) {
  const [question, setQuestion] = useState<Question | null>(null)
  const pending = useRef<((confirmed: boolean) => void) | null>(null)
  const ask = useCallback<ConfirmChatAction>(next => {
    if (pending.current) return Promise.resolve(false)
    return new Promise(resolve => {
      pending.current = resolve
      setQuestion(next)
    })
  }, [])
  const finish = useCallback((confirmed: boolean) => {
    pending.current?.(confirmed)
    pending.current = null
    setQuestion(null)
  }, [])
  useLayoutEffect(() => () => {
    if (pending.current) finish(false)
  }, [scope, finish])

  const dialog = question && <ConfirmDialog {...question} onCancel={() => finish(false)} onConfirm={() => finish(true)} />
  return [ask, dialog] as const
}
