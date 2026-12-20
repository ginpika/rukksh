import { requestJson, type SessionItem } from './client'

export type HistoryHit = {
  sourceId: string
  title: string
  narrative: boolean
  messageId: number
  role: 'user' | 'assistant'
  createdAt: number
  content: string
  offset: number
  totalChars: number
  pinned: boolean
  visitedAt: number
}

type HistoryPage = { messages: HistoryHit[]; nextBeforeId: number | null }
export type HistoryState = {
  enabled: boolean
  included: boolean
  available: boolean
  grants: { id: string; title: string }[]
  visits: HistoryHit[]
}

export function conversationHistory(session?: SessionItem) {
  const root = '/api/conversation-history'
  const target = encodeURIComponent(session?.id ?? '')
  const base = root + '/' + target
  const params = session ? { target: session.id } : undefined
  const at = (hit: HistoryHit, offset: number) => new URLSearchParams({ source: hit.sourceId, offset: String(offset) })
  return {
    state: (signal: AbortSignal) => requestJson<HistoryState>(root + '?' + new URLSearchParams(params), { signal }),
    enable(global: boolean, enabled: boolean) {
      const args = new URLSearchParams({ ...params, global: String(global), enabled: String(enabled) })
      return requestJson<HistoryState>(root + '/enabled?' + args, { method: 'PUT' })
    },
    search(query: string, beforeId?: number) {
      const args = new URLSearchParams({ query })
      if (beforeId) args.set('beforeId', String(beforeId))
      return requestJson<HistoryPage>(base + '/search?' + args)
    },
    read: (hit: HistoryHit, offset: number) =>
      requestJson<HistoryPage>(base + '/messages/' + hit.messageId + '?' + at(hit, offset)),
    pin: (hit: HistoryHit) => requestJson<HistoryState>(base + '/references/' + hit.messageId + '?' + at(hit, hit.offset), { method: 'PUT' }),
    remove: (hit: HistoryHit) => requestJson<HistoryState>(base + '/references/' + hit.messageId, { method: 'DELETE' }),
    grant: (source: SessionItem) => requestJson<HistoryState>(base + '/grants', {
      method: 'POST',
      body: JSON.stringify({
        sourceId: source.id, agentId: source.agentId || 'builtin', projectId: source.projectId ?? null,
        targetAgentId: session?.agentId || 'builtin', targetProjectId: session?.projectId ?? null,
      }),
    }),
    revoke: (id: string) => requestJson<HistoryState>(base + '/grants/' + encodeURIComponent(id), { method: 'DELETE' }),
  }
}
