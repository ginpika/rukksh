import type { GroupMessageView } from '../api/groups'

export function historyPage(id: string, rows: GroupMessageView[], before?: number) {
  const page = rows.filter(m => m.sessionId === id && (!before || m.id < before))
  return { hasOlder: page.length > 60, messages: page.slice(-60) }
}

export function appendEvent(id: string, previous: GroupMessageView[], event: GroupMessageView) {
  if (event.sessionId !== id) return previous
  return [...previous.filter(m => m.id !== event.id), event].sort((a, b) => a.id - b.id)
}

export function rewindPreview(id: string, rows: GroupMessageView[], target: GroupMessageView) {
  if (target.sessionId !== id || target.role !== 'user' || rows.some(m => m.sessionId !== id)) return null
  const index = rows.findIndex(m => m.id === target.id && m.role === 'user')
  if (index < 0) return null
  return { last: rows[rows.length - 1].id, count: rows.length - index }
}
