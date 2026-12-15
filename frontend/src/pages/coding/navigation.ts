export const codingPickerHref = '#/coding?start=1'

export function codingHref({ projectId, runId, globalProjectId, agentId, chatSessionId, handoff }: {
  projectId?: string
  runId?: string
  chatSessionId?: string
  handoff?: string
  agentId?: string
  globalProjectId?: string
}) {
  const params = new URLSearchParams()
  if (projectId) params.set('project', projectId)
  if (runId) params.set('run', runId)
  if (globalProjectId) params.set('globalProject', globalProjectId)
  if (agentId) params.set('agent', agentId)
  if (chatSessionId) params.set('chat', chatSessionId)
  if (handoff) params.set('handoff', handoff)
  return `#/coding${params.size ? `?${params}` : ''}`
}
