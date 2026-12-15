import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react'
import {
  codingChildren, codingError, codingEvents, codingRun, codingSession, codingSessionRuns, streamCodingEvents,
  type CodingChild, type CodingEvent, type CodingRun, type CodingSession,
} from '../../api/coding'
import { mergeCodingEvents } from './state'

/** Both views follow the same run. A hidden home view yields its connection to the IDE. */
export function useCodingFeed(runId: string, projectId: string, memberId: string | undefined,
  paused: boolean, onChange: (run: CodingRun) => void) {
  const [source, setSource] = useState({ runId, projectId, memberId })
  const [loaded, setLoaded] = useState<CodingRun | null>(null)
  const [events, setEvents] = useState<CodingEvent[]>([])
  const [children, setChildren] = useState<CodingChild[]>([])
  const [session, setSession] = useState<CodingSession | null>(null)
  const [history, setHistory] = useState<CodingRun[]>([])
  const [pollError, setPollError] = useState('')
  const [childError, setChildError] = useState('')
  const [sessionError, setSessionError] = useState('')
  const [revision, setRevision] = useState(0)
  const cursor = useRef(0)
  const selected = useRef(runId)
  const update = useCallback((next: CodingRun) => {
    if (selected.current !== next.id) return
    setLoaded(prev => prev?.id === next.id && prev.updatedAt > next.updatedAt ? prev : next)
    onChange(next)
  }, [onChange])

  // Reset before the first paint of a different task, including its review and child history.
  if (source.runId !== runId || source.projectId !== projectId || source.memberId !== memberId) {
    setSource({ runId, projectId, memberId })
    setLoaded(null)
    setEvents([])
    setChildren([])
    setSession(null)
    setHistory([])
    setPollError('')
    setSessionError('')
    setChildError('')
  }
  useLayoutEffect(() => {
    selected.current = runId
    cursor.current = 0
  }, [runId, projectId, memberId])

  useEffect(() => {
    if (!runId || paused) return
    const controller = new AbortController()
    const { signal } = controller
    let timer: number | undefined
    let connected = false
    const receive = (rows: CodingEvent[]) => {
      if (signal.aborted || !rows.length) return
      const batch = rows.filter(row => !row.runId || row.runId === runId)
      if (!batch.length) return
      for (const row of batch) cursor.current = Math.max(cursor.current, row.id)
      setEvents(prev => mergeCodingEvents(prev, batch))
    }
    const refresh = async () => {
      try {
        const [next, rows] = await Promise.all([codingRun(runId), codingEvents(runId, cursor.current)])
        if (signal.aborted) return
        if (next.repositoryId !== projectId || (memberId && next.agentId && next.agentId !== memberId)) {
          setPollError('任务与当前项目或成员不匹配')
          return
        }
        setPollError('')
        update(next)
        receive(rows)
        if (!connected) {
          connected = true
          void streamCodingEvents(runId, cursor.current, signal, row => receive([row]))
            .catch(() => undefined).finally(() => { connected = false })
        }
      } catch (error) {
        if (!signal.aborted) setPollError(codingError(error))
      }
      if (!signal.aborted) timer = window.setTimeout(refresh, 2200)
    }
    void refresh()
    return () => { controller.abort(); window.clearTimeout(timer) }
  }, [runId, projectId, memberId, paused, update])

  const run = loaded?.id === runId ? loaded : null
  const ready = !!run
  useEffect(() => {
    if (!ready || paused) return
    let stopped = false
    let timer: number | undefined
    const refresh = async () => {
      const [items, conversation] = await Promise.allSettled([codingChildren(runId), codingSession(runId)])
      if (stopped) return
      if (items.status === 'fulfilled') { setChildren(items.value); setChildError('') }
      else setChildError(codingError(items.reason))
      if (conversation.status === 'fulfilled' && conversation.value.id) {
        setSession(conversation.value)
        try {
          const previous = await codingSessionRuns(conversation.value.id)
          if (!stopped) { setHistory(previous); setSessionError('') }
        } catch (error) { if (!stopped) setSessionError(codingError(error)) }
      } else if (conversation.status === 'rejected') setSessionError(codingError(conversation.reason))
      if (!stopped) timer = window.setTimeout(refresh, 3000)
    }
    void refresh()
    return () => { stopped = true; window.clearTimeout(timer) }
  }, [ready, runId, revision, paused])

  return { run, events, children, childError, session, history, sessionError, pollError, update,
    refreshChildren: () => setRevision(value => value + 1) }
}
