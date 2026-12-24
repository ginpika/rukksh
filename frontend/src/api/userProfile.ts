import { requestJson } from './client'

export type ProfileEntry = {
  id: number
  version: number
  title: string | null
  body: string
  confirmed: boolean
  recent: boolean
  pinned: boolean
  validUntil: number | null
  updatedAt: number
  confidence: number
  evidenceCount: number
}

export type ProfileOverview = {
  enabled: boolean
  entries: ProfileEntry[]
  selectedIds: number[]
  preview: string
  tokens: number
}

const root = '/api/memory/profile'
export const readProfile = (signal: AbortSignal) => requestJson<ProfileOverview>(root, { signal })

export function saveProfile(row: ProfileEntry | null, title: string, body: string, validUntil: number | null) {
  return requestJson<{ id: number }>(row ? root + '/' + row.id : root, {
    method: row ? 'PUT' : 'POST',
    body: JSON.stringify({ title: title.trim() || null, body: body.trim(), validUntil, version: row?.version }),
  })
}

export function excludeProfile(row: ProfileEntry) {
  return requestJson<{ changed: number }>(root + '/' + row.id + '?version=' + row.version, { method: 'DELETE' })
}
