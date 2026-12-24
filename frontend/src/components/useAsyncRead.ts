import { useEffect, useEffectEvent, useMemo, useState } from 'react'

type Reader<T> = (signal: AbortSignal) => Promise<T>
type Request<T> = { read: Reader<T>; revision: string | number; attempt: number }
type Result<T> = { request: Request<T>; data: T | null; error: string | null }

type Options = {
  revision?: string | number
  keepPrevious?: boolean
  reportError?: (reason: unknown) => string | null
}

/** A stable reader identifies a query. Only its latest attempt may publish a result. */
export function useAsyncRead<T>(read: Reader<T> | null, { revision = 0, keepPrevious, reportError }: Options = {}) {
  const [attempt, setAttempt] = useState(0)
  const request = useMemo(() => read && { read, revision, attempt }, [read, revision, attempt])
  const [result, setResult] = useState<Result<T> | null>(null)
  const describe = useEffectEvent((reason: unknown) => reportError
    ? reportError(reason)
    : reason instanceof Error ? reason.message : String(reason))

  useEffect(() => {
    if (!request) return
    const controller = new AbortController()
    const { signal } = controller
    void request.read(signal).then(data => {
      if (!signal.aborted) setResult({ request, data, error: null })
    }, reason => {
      if (signal.aborted) return
      const error = describe(reason)
      setResult(previous => ({ request, data: keepPrevious ? previous?.data ?? null : null, error }))
    })
    return () => controller.abort()
  }, [request, keepPrevious])

  const current = request === result?.request
  return {
    data: request && (current || keepPrevious) ? result?.data ?? null : null,
    error: current ? result.error : null,
    loading: !!request && !current,
    retry: () => setAttempt(value => value + 1),
  }
}
