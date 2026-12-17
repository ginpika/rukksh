export const codingPickerHref = '#/coding?start=1'

export function codingHref({ projectId, runId, globalProjectId, agentId, chatSessionId }: {
  projectId?: string
  runId?: string
  chatSessionId?: string
  agentId?: string
  globalProjectId?: string
}) {
  const params = new URLSearchParams()
  if (projectId) params.set('project', projectId)
  if (runId) params.set('run', runId)
  if (globalProjectId) params.set('globalProject', globalProjectId)
  if (agentId) params.set('agent', agentId)
  if (chatSessionId) params.set('chat', chatSessionId)
  return `#/coding${params.size ? `?${params}` : ''}`
}
