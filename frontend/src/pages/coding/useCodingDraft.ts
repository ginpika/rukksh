import { useCallback, useEffect, useMemo, useSyncExternalStore } from 'react'
import { codingRequestKey, type CodingRun } from '../../api/coding'

type Draft = { input: string; model: string; attempt?: number; reviewChoice?: { enabled: boolean; attempt: number } }
type Channel = {
  draft: Draft
  request?: { fingerprint: string; id: string }
  listeners: Set<() => void>
  follow?: (run: CodingRun) => void
}

// Only mounted views share unsent text. Neither the URL nor browser storage receives the draft.
const channels = new Map<string, Channel>()

export function useCodingDraft(key: string, seed?: Omit<Draft, 'model'>, follow?: (run: CodingRun) => void) {
  const initial = useMemo<Draft>(() => ({ input: seed?.input ?? '', model: '' }), [seed])
  const subscribe = useCallback((notify: () => void) => {
    const channel = channels.get(key) ?? { draft: initial, listeners: new Set<() => void>() }
    channels.set(key, channel)
    channel.listeners.add(notify)
    return () => {
      channel.listeners.delete(notify)
      if (!channel.listeners.size) channels.delete(key)
    }
  }, [key, initial])
  const draft = useSyncExternalStore(subscribe, () => channels.get(key)?.draft ?? initial)
  useEffect(() => {
    const channel = channels.get(key)
    if (!channel || !follow) return
    channel.follow = follow
    return () => { if (channel.follow === follow) delete channel.follow }
  }, [key, follow, initial])
  const edit = useCallback((patch: Partial<Draft>) => {
    const channel = channels.get(key)
    if (!channel) return
    if (patch.attempt !== undefined && (channel.draft.attempt ?? -1) >= patch.attempt) return
    channel.draft = { ...channel.draft, ...patch }
    channel.listeners.forEach(notify => notify())
  }, [key])
  // A lost response can be retried from the other view. Keep the key until both views leave.
  const requestId = (body: object) => {
    const channel = channels.get(key)
    if (!channel) throw new Error('编程会话已切换，请确认当前任务')
    const fingerprint = JSON.stringify(body)
    if (channel.request?.fingerprint !== fingerprint) channel.request = { fingerprint, id: codingRequestKey() }
    return channel.request.id
  }
  return { ...draft, edit, requestId, started: (run: CodingRun) => channels.get(key)?.follow?.(run) }
}
