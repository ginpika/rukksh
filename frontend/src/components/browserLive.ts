import { useEffect, useSyncExternalStore } from 'react'
import { ApiError } from '../api/client'
import {
  liveBrowserViews,
  streamBrowserEvents,
  type BrowserEvent,
  type LiveBrowserView,
} from '../api/webSnapshots'

export type BrowserActionEntry = {
  id: string
  actor: 'user' | 'agent' | 'system'
  agentId: string | null
  action: string
  detail: string
  x: number | null
  y: number | null
  at: number
}

export type LiveBrowserSession = LiveBrowserView & {
  muted: boolean
  /** Monotonic pulse counter bumped whenever an Agent performs an action on this tab. */
  agentPulse: number
  /** Recent operation history (newest first, capped at 30). */
  actionLog: BrowserActionEntry[]
}

const MAX_ACTION_LOG = 30

const sessions = new Map<string, LiveBrowserSession>()
let orderedCache: LiveBrowserSession[] = []

const storeListeners = new Set<() => void>()
const lifecycleListeners = new Set<{
  onOpened?: (session: LiveBrowserSession) => void
  onClosed?: (browserId: string) => void
}>()

function rebuildCache(): void {
  orderedCache = Array.from(sessions.values())
}

function emit(): void {
  rebuildCache()
  storeListeners.forEach(listener => listener())
}

function subscribeStore(listener: () => void): () => void {
  storeListeners.add(listener)
  return () => { storeListeners.delete(listener) }
}

function appendLog(
  existing: BrowserActionEntry[],
  entry: BrowserActionEntry | null,
): BrowserActionEntry[] {
  if (!entry || !entry.detail) return existing
  const head = existing[0]
  if (head && head.actor === entry.actor && head.action === entry.action
    && head.detail === entry.detail && Math.abs(head.at - entry.at) < 400) {
    return existing
  }
  return [entry, ...existing].slice(0, MAX_ACTION_LOG)
}

export function upsertLiveBrowserView(view: LiveBrowserView): LiveBrowserSession {
  const prev = sessions.get(view.browserId)
  const isNew = !prev
  const entry: BrowserActionEntry | null = view.lastAction && view.lastDetail
    ? {
        id: `${view.updatedAt}-${view.lastAction}`,
        actor: view.lastActor ?? view.ownerKind,
        agentId: view.agentId,
        action: view.lastAction,
        detail: view.lastDetail,
        x: view.lastX,
        y: view.lastY,
        at: view.updatedAt,
      }
    : null
  const next: LiveBrowserSession = {
    ...view,
    muted: prev?.muted ?? false,
    elements: view.elements?.length ? view.elements : (prev?.elements ?? []),
    screenshot: view.screenshot ?? prev?.screenshot ?? null,
    viewportWidth: view.viewportWidth ?? prev?.viewportWidth ?? 1280,
    viewportHeight: view.viewportHeight ?? prev?.viewportHeight ?? 800,
    agentPulse: prev?.agentPulse ?? (view.lastActor === 'agent' ? 1 : 0),
    actionLog: appendLog(prev?.actionLog ?? [], entry),
  }
  sessions.set(view.browserId, next)
  emit()
  if (isNew) {
    lifecycleListeners.forEach(l => l.onOpened?.(next))
  }
  return next
}

export function muteLiveBrowser(browserId: string, muted: boolean): void {
  const session = sessions.get(browserId)
  if (!session) return
  sessions.set(browserId, { ...session, muted })
  emit()
}

export function patchLiveBrowserViewport(
  browserId: string,
  viewportWidth: number,
  viewportHeight: number,
  screenshot: string | null,
): void {
  const session = sessions.get(browserId)
  if (!session) return
  sessions.set(browserId, {
    ...session,
    viewportWidth,
    viewportHeight,
    screenshot: screenshot ?? session.screenshot,
  })
  emit()
}

export function removeLiveBrowser(browserId: string): void {
  if (!sessions.delete(browserId)) return
  emit()
  lifecycleListeners.forEach(l => l.onClosed?.(browserId))
}

export function applyBrowserEvent(event: BrowserEvent): void {
  if (event.kind === 'closed') {
    removeLiveBrowser(event.browserId)
    return
  }
  const prev = sessions.get(event.browserId)
  if (event.kind === 'metadata') {
    if (!prev || event.at < prev.updatedAt) return
    sessions.set(event.browserId, { ...prev, url: event.url, title: event.title, blocked: event.blocked })
    emit()
    return
  }
  const isNew = !prev
  const entry: BrowserActionEntry = {
    id: `ev-${event.seq}-${event.at}`,
    actor: event.actor,
    agentId: event.agentId,
    action: event.action,
    detail: event.detail,
    x: event.x,
    y: event.y,
    at: event.at,
  }
  const next: LiveBrowserSession = {
    browserId: event.browserId,
    muted: prev?.muted ?? false,
    chatSessionId: event.chatSessionId ?? prev?.chatSessionId ?? null,
    ownerKind: event.ownerKind ?? prev?.ownerKind ?? 'agent',
    agentId: event.agentId ?? prev?.agentId ?? null,
    shared: event.shared,
    url: event.url || prev?.url || '',
    title: event.title || prev?.title || '',
    elements: prev?.elements ?? [],
    blocked: event.blocked,
    screenshot: event.screenshot ?? prev?.screenshot ?? null,
    lastAction: event.action,
    lastDetail: event.detail,
    lastActor: event.actor,
    lastX: event.x,
    lastY: event.y,
    updatedAt: event.at || Date.now(),
    viewportWidth: event.viewportWidth ?? prev?.viewportWidth ?? 1280,
    viewportHeight: event.viewportHeight ?? prev?.viewportHeight ?? 800,
    agentPulse: (prev?.agentPulse ?? 0) + (event.actor === 'agent' ? 1 : 0),
    actionLog: appendLog(prev?.actionLog ?? [], entry),
  }
  sessions.set(event.browserId, next)
  emit()
  if (isNew || event.kind === 'opened') {
    lifecycleListeners.forEach(l => l.onOpened?.(next))
  }
}

export function getLiveBrowsers(): LiveBrowserSession[] {
  return orderedCache
}

export function getLiveBrowser(browserId: string | null): LiveBrowserSession | null {
  if (!browserId) return null
  return sessions.get(browserId) ?? null
}

export function subscribeBrowserLifecycle(handlers: {
  onOpened?: (session: LiveBrowserSession) => void
  onClosed?: (browserId: string) => void
}): () => void {
  lifecycleListeners.add(handlers)
  return () => { lifecycleListeners.delete(handlers) }
}

/* ---------------- App-level SSE lifecycle (ref-counted) ---------------- */

let activeMounts = 0
let streamController: AbortController | null = null
let streamRunning = false

async function syncInitialLiveBrowsers(): Promise<void> {
  try {
    const list = await liveBrowserViews()
    if (!Array.isArray(list)) return
    const aliveIds = new Set(list.map(v => v.browserId))
    for (const id of Array.from(sessions.keys())) {
      if (!aliveIds.has(id)) sessions.delete(id)
    }
    for (const view of list) upsertLiveBrowserView(view)
    emit()
  } catch {
    /* Non-fatal: SSE or explicit open will populate later */
  }
}

function startStreamLoop(): void {
  if (streamRunning) return
  streamRunning = true
  const ac = new AbortController()
  streamController = ac

  void (async () => {
    let backoff = 1200
    try {
      await syncInitialLiveBrowsers()
      while (!ac.signal.aborted && activeMounts > 0) {
        try {
          await streamBrowserEvents({ onEvent: applyBrowserEvent }, ac.signal)
          backoff = 1200
        } catch (err) {
          if (ac.signal.aborted || activeMounts <= 0) break
          // Stop silently on 401/403/404 (not logged in or route not mocked in minimal tests)
          if (err instanceof ApiError && (err.status === 401 || err.status === 403 || err.status === 404)) {
            break
          }
          await new Promise(resolve => setTimeout(resolve, backoff))
          backoff = Math.min(backoff * 1.8, 12_000)
          if (!ac.signal.aborted && activeMounts > 0) {
            await syncInitialLiveBrowsers()
          }
        }
      }
    } finally {
      streamRunning = false
      if (streamController === ac) streamController = null
    }
  })()
}

function stopStreamLoop(): void {
  streamController?.abort()
  streamController = null
}

/** Keep the real-time Playwright SSE connection alive while the app is mounted. */
export function useBrowserLiveStream(enabled = true): void {
  useEffect(() => {
    if (!enabled) return
    activeMounts += 1
    if (activeMounts === 1) startStreamLoop()
    return () => {
      activeMounts = Math.max(0, activeMounts - 1)
      if (activeMounts === 0) stopStreamLoop()
    }
  }, [enabled])
}

export function useLiveBrowsers(): LiveBrowserSession[] {
  return useSyncExternalStore(subscribeStore, getLiveBrowsers)
}

export function useLiveBrowser(browserId: string | null): LiveBrowserSession | null {
  return useSyncExternalStore(subscribeStore, () => getLiveBrowser(browserId))
}

/** Pick the most relevant live browser tab currently driven by an Agent (for the Home live pill). */
export function selectActiveAgentBrowser(list: LiveBrowserSession[]): LiveBrowserSession | null {
  if (!list.length) return null
  const agentDriven = list
    .filter(s => s.ownerKind === 'agent' || s.lastActor === 'agent')
    .sort((a, b) => b.updatedAt - a.updatedAt)
  return agentDriven[0] ?? null
}

export function resetBrowserLiveForTest(): void {
  sessions.clear()
  orderedCache = []
}
