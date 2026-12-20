import { useSyncExternalStore } from 'react'
import { EXPRESSIONS, type ExpressionId } from '@meowsora/bloub'

export const chatScope = (id: string) => 'chat:' + id
export const groupScope = (id: string) => 'group:' + id
type Reaction = ExpressionId | 'wide'
type Entry = { face: Reaction; timer: number }
const active = new Map<string, Map<string, Entry>>()
const listeners = new Set<() => void>()
const emit = () => listeners.forEach(listener => listener())
function subscribe(listener: () => void) {
  listeners.add(listener)
  return () => { listeners.delete(listener) }
}

// Reactions outlive a fast successful reply, but never enter the transcript or replay snapshot.
function show(scope: string, agentId: string, face: Reaction, duration: number) {
  const peers = active.get(scope) ?? new Map<string, Entry>()
  active.set(scope, peers)
  window.clearTimeout(peers.get(agentId)?.timer)
  const timer = window.setTimeout(() => {
    if (peers.get(agentId)?.timer !== timer) return
    peers.delete(agentId)
    if (!peers.size) active.delete(scope)
    emit()
  }, duration)
  peers.set(agentId, { face, timer })
  emit()
}

export function acknowledgeTurn(scope: string, agentId: string) {
  show(scope, agentId, 'wide', 650)
}

export function showExpression(scope: string, agentId: string, value: string) {
  const face = EXPRESSIONS.find(preset => preset.id === value)
  if (face && agentId) show(scope, agentId, face.id, 4000)
}

export function clearExpressions(scope: string) {
  const peers = active.get(scope)
  if (!peers) return
  peers.forEach(entry => window.clearTimeout(entry.timer))
  active.delete(scope)
  emit()
}

export function useExpression(scope: string | null, agentId: string) {
  return useSyncExternalStore(subscribe, () => scope ? active.get(scope)?.get(agentId)?.face : undefined,
    () => undefined)
}
