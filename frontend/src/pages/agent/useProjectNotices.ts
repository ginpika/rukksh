import { useCallback, useEffect, useState } from 'react'
import { readWorkNotices, type WorkNotice } from '../../api/projectWork'
import { subscribeSessionEvents } from '../../components/sessionEvents'
import { todoError } from '../todo/format'

type Batch = { session: string; data: Map<number, WorkNotice>; receivedAt: number; error?: string }

/** Load all cards for just the open conversation. Recheck on re-entry even if no new messages arrived. */
export function useProjectNotices(session: string | null, lastMarker?: number) {
  const [batch, setBatch] = useState<Batch>()
  const [revision, setRevision] = useState(0)
  const refresh = useCallback(() => setRevision(value => value + 1), [])
  useEffect(() => {
    if (!session || !lastMarker) return
    const controller = new AbortController()
    void readWorkNotices(session, controller.signal).then(rows => {
      if (!controller.signal.aborted) setBatch({ session, data: new Map(rows.map(row => [row.messageId, row])), receivedAt: performance.now() })
    }).catch(e => {
      if (!controller.signal.aborted) setBatch({ session, data: new Map(), receivedAt: 0, error: todoError(e) })
    })
    return () => controller.abort()
  }, [session, lastMarker, revision])
  useEffect(() => {
    if (!session || !lastMarker) return
    const stop = subscribeSessionEvents(event => {
      if (event.sessionId === session && event.kind === 'project_work') refresh()
    })
    const onShow = () => { if (!document.hidden) refresh() }
    document.addEventListener('visibilitychange', onShow)
    return () => { stop(); document.removeEventListener('visibilitychange', onShow) }
  }, [session, lastMarker, refresh])
  const current = batch?.session === session ? batch : undefined
  return { data: current?.data, receivedAt: current?.receivedAt, error: current?.error, loading: !current, refresh }
}
