import { listMaPeers, requestJson } from './client'

export type WorkGoal = {
  id: string; projectId: string; agentId: string; mode: string; objective: string; sourceSession: string | null
  phase: 'discover' | 'execute' | 'verify' | 'waiting' | 'done'
  version: number; busy: boolean; nextAt: number; paused: boolean; direction: string; error: string | null; updatedAt: number
}
type CodingGrant = { repositoryId: string; command: string; autoApply: boolean }
export type WorkBoard = {
  channel?: { sessionId: string; title: string | null; valid: boolean } | null
  coding?: CodingGrant | null
  runs?: { itemId: number | null; runId: string; artifactHash: string | null; validation: string | null; verdict: string | null }[]
  goal: WorkGoal; project: string; agent: string; automatic: string | null
  items: { id: number; todoId?: string; title: string; reason: string; plan: string; criteria: string; status: string; report: string | null
    evidence: string | null; review: string | null; revisions: number }[]
  decisions: { id: number; kind: string; question: string; recommendation: string; answer: string | null; note: string | null }[]
  attempts: { phase: WorkGoal['phase']; taskId: number | null; startedAt: number; status: string }[]
}
type Proposal = Pick<WorkGoal, 'objective' | 'mode' | 'projectId' | 'agentId'> & { sessionId?: string; todoId?: string; todoVersion?: number; coding?: CodingGrant; reportSession?: string }
export type WorkNotice = {
  messageId: number; goalId: string; version: number; projectId: string; project: string; objective: string
  active: boolean; coding: boolean; decision: WorkBoard['decisions'][number] | null
  report: { title: string; summary: string; plan: string | null; criteria: string | null; evidence: string | null
    review: string | null; delivered: boolean; repositoryId: string | null; runId: string | null }
}
export const approvalLabels: Record<string, string> = {
  apply: '批准应用此版本', review_next: '接受并按建议继续', review: '接受报告并结束', plan: '采纳计划',
  next: '按建议继续', clarify: '按建议继续', conclude: '确认结束',
}
const base = '/api/project-work'
export function readWorkNotices(sessionId: string, signal: AbortSignal) {
  return requestJson<WorkNotice[]>(base + '/messages?' + new URLSearchParams({ sessionId }), { signal })
}
export function routeWork(goal: WorkGoal, sessionId: string) {
  return requestJson<WorkGoal>(base + '/' + encodeURIComponent(goal.id), {
    method: 'POST', body: JSON.stringify({ version: goal.version, action: 'route', sessionId }),
  })
}
export function replyToWork(sessionId: string, card: WorkNotice, action: 'approve' | 'redirect' | 'end', note?: string) {
  return requestJson<WorkGoal>(base + '/' + encodeURIComponent(card.goalId), {
    method: 'POST', body: JSON.stringify({ version: card.version, decisionId: card.decision?.id, action, note,
      messageId: card.messageId, sessionId, advance: action !== 'end' }),
  })
}
export type WorkSummary = Pick<WorkGoal, 'id' | 'projectId' | 'phase' | 'paused' | 'nextAt' | 'updatedAt'> & {
  project: string; agent: string; title: string; itemStatus: string | null; coding?: boolean
}
export function workInbox(signal: AbortSignal) {
  return requestJson<WorkSummary[]>(base + '/inbox', { signal })
}
export function readWork(projectId: string, signal: AbortSignal) {
  return requestJson<WorkBoard[]>(projectId ? base + '?' + new URLSearchParams({ projectId }) : base, { signal })
}
export function createGoal(input: Proposal) {
  return requestJson<WorkGoal>(base, { method: 'POST', body: JSON.stringify(input) })
}
export function actOnGoal(goal: WorkGoal, action: string, decisionId?: number, note?: string) {
  return requestJson<WorkGoal>(base + '/' + encodeURIComponent(goal.id), {
    method: 'POST', body: JSON.stringify({ action, version: goal.version, decisionId, note }),
  })
}
export async function projectLeads(projectId: string, signal: AbortSignal) {
  const [agents, members] = await Promise.all([
    listMaPeers(signal), requestJson<string[]>('/api/projects/' + encodeURIComponent(projectId) + '/members', { signal }),
  ])
  return agents.filter(a => a.id === 'builtin' || members.includes(a.id)).map(a => ({ value: a.id, label: a.name }))
}
