import { apiFetch } from './desktop'
import { clientContext } from './clientEnvironment'
import { ApiError, requestJson, type TraceSegment } from './client'

export type ProjectWorkspaceBinding = {
  projectId: string
  repositoryId: string
  workspaceId: string | null
  workspaceName: string
  directory: string | null
  root: string | null
  enabled: boolean
}

export function listProjectWorkspaceBindings(signal?: AbortSignal): Promise<ProjectWorkspaceBinding[]> {
  return requestJson<ProjectWorkspaceBinding[]>('/api/projects/workspace-bindings', { signal })
}

export function listProjectWorkspaces(): Promise<{ id: string; name: string; kind: string; enabled: boolean; workdir: string | null }[]> {
  return requestJson('/api/projects/workspaces')
}

export function bindProjectWorkspace(
  projectId: string,
  body: { workspaceId: string; directory: string; create?: boolean; name?: string },
): Promise<ProjectWorkspaceBinding> {
  return requestJson<ProjectWorkspaceBinding>(`/api/projects/${encodeURIComponent(projectId)}/workspace`, {
    method: 'PUT',
    body: JSON.stringify(body),
  })
}

export type GroupRoutingMode = 'auto' | 'all' | 'round_robin' | 'mention'

export const GROUP_ROUTING_OPTIONS: { value: GroupRoutingMode; label: string; hint: string }[] = [
  { value: 'auto', label: '智能选人', hint: '自动挑选最合适的 1–2 位成员回应，@点名永远优先' },
  { value: 'all', label: '全员轮流', hint: '群内每位成员依次发言，无补充可静默 [PASS]' },
  { value: 'round_robin', label: '轮询应答', hint: '按名册顺序轮流由下一位成员回应' },
  { value: 'mention', label: '仅 @提及', hint: '仅回应被 @点名 的成员（未点名时由首位成员应答）' },
]

export type GroupMemberBrief = {
  id: string
  name: string
  avatar: string | null
  role: string | null
  roleColor: string | null
  modelId: string | null
}

export type GroupView = {
  id: string
  title: string | null
  projectId: string | null
  modelId: string | null
  routingMode: GroupRoutingMode
  memberIds: string[]
  members: GroupMemberBrief[]
  messageCount: number
  compacted: boolean
  memoryOff?: boolean
  running: boolean
  lastInteractionAt?: number
  createdAt: number
  updatedAt: number | null
}

export type GroupMessageView = {
  id: number
  sessionId: string
  role: 'user' | 'peer' | 'assistant' | 'event'
  peerId: string | null
  peerName: string | null
  content: string
  reasoning: string | null
  trace: TraceSegment[] | null
  kind: string | null
  createdAt: number
}

export type GroupTurnResult = {
  sessionId: string
  userMessageId: number
  speakers: string[]
  speeches: number
  stopped: boolean
}

export type GroupCompactResult = {
  sessionId: string
  compacted: boolean
  compactedMessages: number
  cutoffMessageId: number
}

export function listGroups(): Promise<GroupView[]> {
  return requestJson<GroupView[]>('/api/groups')
}

export function createGroup(req: {
  memoryOff?: boolean
  title?: string | null
  memberIds?: string[]
  projectId?: string | null
  modelId?: string | null
  routingMode?: GroupRoutingMode
}): Promise<GroupView> {
  return requestJson<GroupView>('/api/groups', {
    method: 'POST',
    body: JSON.stringify(req),
  })
}

export function updateGroup(
  id: string,
  req: {
    title?: string | null
    memberIds?: string[]
    projectId?: string | null
    modelId?: string | null
    routingMode?: GroupRoutingMode
  },
): Promise<GroupView> {
  return requestJson<GroupView>(`/api/groups/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body: JSON.stringify(req),
  })
}

export function deleteGroup(id: string): Promise<{ deleted: boolean; id: string }> {
  return requestJson(`/api/groups/${encodeURIComponent(id)}`, { method: 'DELETE' })
}

export function listGroupMessages(id: string, before?: number): Promise<GroupMessageView[]> {
  return requestJson<GroupMessageView[]>(`/api/groups/${encodeURIComponent(id)}/messages?limit=61${before ? `&before=${before}` : ''}`, undefined, 15000)
}

export function getGroupMessageContext(sessionId: string, messageId: number): Promise<{ messageId: number; context: string | null }> {
  return requestJson(`/api/groups/${encodeURIComponent(sessionId)}/messages/${messageId}/context`)
}

export function rewindGroup(id: string, messageId: number, lastMessageId: number): Promise<{ sessionId: string; removed: number }> {
  return requestJson(`/api/groups/${encodeURIComponent(id)}/rewind`, {
    method: 'POST',
    body: JSON.stringify({ messageId, lastMessageId }),
  })
}

export function compactGroup(id: string, modelId?: string): Promise<GroupCompactResult> {
  const q = modelId ? `?modelId=${encodeURIComponent(modelId)}` : ''
  return requestJson<GroupCompactResult>(`/api/groups/${encodeURIComponent(id)}/compact${q}`, {
    method: 'POST',
  })
}

export function stopGroup(id: string): Promise<{ stopped: boolean }> {
  return requestJson(`/api/groups/${encodeURIComponent(id)}/stop`, { method: 'POST' })
}

export type GroupStreamCallbacks = {
  onSession?: (sessionId: string) => void
  onUserMessage?: (msg: GroupMessageView) => void
  onSpeakerStart?: (speaker: { peerId: string; peerName: string; avatar: string; role: string }) => void
  onReasoning?: (peerId: string, delta: string) => void
  onContent?: (peerId: string, delta: string) => void
  onTool?: (peerId: string, name: string, args: string) => void
  onExpression?: (peerId: string, expression: string) => void
  onRound?: (peerId: string) => void
  onProgress?: (msg: GroupMessageView) => void
  onSpeakerEnd?: (msg: GroupMessageView) => void
  onPass?: (peer: { peerId: string; peerName: string }) => void
  onDone?: (result: GroupTurnResult) => void
  onError?: (message: string) => void
}

export async function streamGroupChat(
  sessionId: string,
  req: { input: string; modelId?: string; routingMode?: GroupRoutingMode; maxHops?: number },
  callbacks: GroupStreamCallbacks,
  signal?: AbortSignal,
): Promise<void> {
  const res = await apiFetch(`/api/groups/${encodeURIComponent(sessionId)}/stream`, {
    method: 'POST',
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream' },
    body: JSON.stringify({ ...req, clientContext: await clientContext() }),
    signal,
  })
  if (!res.ok) {
    throw new ApiError(res.status, await res.text().catch(() => ''))
  }
  if (!res.body) return
  const reader = res.body.getReader()
  const decoder = new TextDecoder()
  let buf = ''
  let eventName = 'message'
  let dataLines: string[] = []

  const flush = () => {
    if (dataLines.length === 0) return
    const raw = dataLines.join('\n')
    const ev = eventName
    eventName = 'message'
    dataLines = []
    if (!raw) return
    try {
      const payload = JSON.parse(raw)
      switch (ev) {
        case 'session':
          callbacks.onSession?.(payload.sessionId)
          break
        case 'user_message':
          callbacks.onUserMessage?.(payload as GroupMessageView)
          break
        case 'speaker_start':
          callbacks.onSpeakerStart?.(payload)
          break
        case 'reasoning':
          callbacks.onReasoning?.(payload.peerId, payload.delta ?? '')
          break
        case 'content':
          callbacks.onContent?.(payload.peerId, payload.delta ?? '')
          break
        case 'tool':
          callbacks.onTool?.(payload.peerId, payload.name ?? '', payload.args ?? '')
          break
        case 'expression':
          callbacks.onExpression?.(payload.peerId, payload.expression)
          break
        case 'round':
          callbacks.onRound?.(payload.peerId)
          break
        case 'progress':
          callbacks.onProgress?.(payload as GroupMessageView)
          break
        case 'speaker_end':
          callbacks.onSpeakerEnd?.(payload as GroupMessageView)
          break
        case 'pass':
          callbacks.onPass?.(payload)
          break
        case 'done':
          callbacks.onDone?.(payload as GroupTurnResult)
          break
        case 'error':
          callbacks.onError?.(payload.message ?? '群聊执行失败')
          break
      }
    } catch {
      /* 忽略非 JSON 心跳或注释行 */
    }
  }

  while (true) {
    const { done, value } = await reader.read()
    if (done) break
    buf += decoder.decode(value, { stream: true })
    let nl: number
    while ((nl = buf.indexOf('\n')) >= 0) {
      const line = buf.slice(0, nl).replace(/\r$/, '')
      buf = buf.slice(nl + 1)
      if (line === '') {
        flush()
      } else if (line.startsWith('event:')) {
        eventName = line.slice(6).trim()
      } else if (line.startsWith('data:')) {
        dataLines.push(line.slice(5).trimStart())
      }
    }
  }
  flush()
}
