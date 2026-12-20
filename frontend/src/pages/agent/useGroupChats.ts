import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { ApiError, type TraceSegment } from '../../api/client'
import {
  compactGroup,
  createGroup,
  deleteGroup,
  getGroupMessageContext,
  listGroupMessages,
  listGroups,
  rewindGroup,
  stopGroup,
  streamGroupChat,
  updateGroup,
  type GroupMessageView,
  type GroupRoutingMode,
  type GroupView,
} from '../../api/groups'
import { acknowledgeTurn, clearExpressions, groupScope, showExpression } from '../../components/agentExpressions'
import { appendEvent, historyPage, rewindPreview } from '../groupTimeline'
import type { ConfirmChatAction } from './useChatConfirmation'
import type { GroupConfigPayload } from './GroupConfigModal'

export type LiveGroupSpeaker = {
  working: boolean
  peerId: string
  peerName: string
  avatar: string | null
  role: string | null
  content: string
  trace: TraceSegment[]
}

export type GroupContextModal = { title: string; text: string }

const NO_MESSAGES: GroupMessageView[] = []
const NO_PASSES: string[] = []

function errMsg(e: unknown): string {
  if (e instanceof ApiError) {
    try {
      const parsed = JSON.parse(e.body) as { message?: string; error?: string }
      if (parsed.message || parsed.error) return parsed.message || parsed.error || e.message
    } catch {
      /* 非 JSON */
    }
    return e.body || `请求失败（${e.status}）`
  }
  return e instanceof Error ? e.message : String(e)
}

function prettyJson(raw: string): string {
  try {
    return JSON.stringify(JSON.parse(raw), null, 2)
  } catch {
    return raw
  }
}

function useKeyedMap<T>(initial: T) {
  const [map, setMap] = useState<Map<string, T>>(() => new Map())
  const get = useCallback((key: string | null): T => {
    if (!key) return initial
    return map.has(key) ? map.get(key)! : initial
  }, [map, initial])
  const set = useCallback((key: string, next: T | ((prev: T) => T)) => {
    setMap(prev => {
      const old = prev.has(key) ? prev.get(key)! : initial
      const value = typeof next === 'function' ? (next as (v: T) => T)(old) : next
      const copy = new Map(prev)
      copy.set(key, value)
      return copy
    })
  }, [initial])
  return [get, set] as const
}

export function useGroupChats({
  selectedGroupId,
  projectTarget,
  enabled,
  confirmAction,
  onNotify,
}: {
  selectedGroupId: string | null
  projectTarget: string | null
  enabled: boolean
  confirmAction: ConfirmChatAction
  onNotify: (msg: string) => void
}) {
  const [groups, setGroups] = useState<GroupView[]>([])
  const [metaState, setMetaState] = useState<'loading' | 'ready' | 'error'>('loading')
  const metaVersion = useRef(0)
  const expressionStreams = useRef(new Map<string, AbortSignal>())
  const requests = useRef(new Map<string, number>())

  const [getMessages, setMessages] = useKeyedMap<GroupMessageView[]>(NO_MESSAGES)
  const [getLive, setLive] = useKeyedMap<LiveGroupSpeaker | null>(null)
  const [getPasses, setPasses] = useKeyedMap<string[]>(NO_PASSES)
  const [getStreaming, setStreaming] = useKeyedMap<boolean>(false)
  const [getStopping, setStopping] = useKeyedMap<boolean>(false)
  const [getSavingRouting, setSavingRouting] = useKeyedMap<boolean>(false)
  const [getCompacting, setCompacting] = useKeyedMap<boolean>(false)
  const [getLoading, setLoading] = useKeyedMap<boolean>(true)
  const [getLoadFailed, setLoadFailed] = useKeyedMap<boolean>(false)
  const [getHasOlder, setHasOlder] = useKeyedMap<boolean>(false)
  const [getInput, setInput] = useKeyedMap<string>('')
  const [getContextModal, setContextModal] = useKeyedMap<GroupContextModal | null>(null)

  const notifyRef = useRef(onNotify)
  useEffect(() => {
    notifyRef.current = onNotify
  }, [onNotify])

  const loadMeta = useCallback(async () => {
    const version = ++metaVersion.current
    try {
      const list = await listGroups()
      if (version !== metaVersion.current) return
      setMetaState('ready')
      setGroups(list)
    } catch (e) {
      if (version !== metaVersion.current) return
      setMetaState('error')
      notifyRef.current(errMsg(e))
    }
  }, [])

  useEffect(() => {
    void loadMeta()
  }, [loadMeta])

  const loadMessages = useCallback(async (id: string, before?: number) => {
    const seq = (requests.current.get(id) ?? 0) + 1
    requests.current.set(id, seq)
    setLoading(id, true)
    try {
      setLoadFailed(id, false)
      const rows = await listGroupMessages(id, before)
      if (requests.current.get(id) !== seq) return
      const page = historyPage(id, rows, before)
      setHasOlder(id, page.hasOlder)
      setMessages(id, prev => [...page.messages, ...(before ? prev : [])])
    } catch (e) {
      if (requests.current.get(id) !== seq) return
      if (!before) setLoadFailed(id, true)
      notifyRef.current(errMsg(e))
    } finally {
      if (requests.current.get(id) === seq) setLoading(id, false)
    }
  }, [setLoading, setLoadFailed, setHasOlder, setMessages])

  const activeGroup = useMemo(() => {
    if (!enabled) return null
    if (projectTarget) {
      if (selectedGroupId) {
        const direct = groups.find(g => g.id === selectedGroupId && g.projectId === projectTarget)
        if (direct) return direct
      }
      return groups.find(g => g.projectId === projectTarget) ?? null
    }
    if (!selectedGroupId) return null
    return groups.find(g => g.id === selectedGroupId) ?? null
  }, [enabled, projectTarget, selectedGroupId, groups])

  const activeGroupId = activeGroup?.id ?? null
  const activeStreaming = getStreaming(activeGroupId)

  // A refreshed tab has no local SSE reader. Follow the server until the run settles.
  useEffect(() => {
    if (!activeGroup?.running || activeStreaming) return
    const timer = window.setInterval(() => void loadMeta(), 3000)
    return () => window.clearInterval(timer)
  }, [activeGroup?.running, activeStreaming, loadMeta])

  useEffect(() => {
    if (activeGroupId && !activeStreaming) {
      setContextModal(activeGroupId, null)
      void loadMessages(activeGroupId)
    }
  }, [activeGroupId, activeStreaming, activeGroup?.running, activeGroup?.messageCount, loadMessages, setContextModal])

  const isGroupStreaming = useCallback((id: string) => getStreaming(id), [getStreaming])
  const isGroupLocked = useCallback((group: GroupView) => {
    const id = group.id
    return getStreaming(id) || !!group.running || getCompacting(id) || getSavingRouting(id)
  }, [getStreaming, getCompacting, getSavingRouting])

  const sendMessage = useCallback(async (group: GroupView, rawInput: string) => {
    const text = rawInput.trim()
    const streamId = group.id
    if (!text) return
    if (isGroupLocked(group) || getLoading(streamId) || getLoadFailed(streamId)) return

    let accepted = false
    let speaker: string | null = null
    const scope = groupScope(streamId)
    clearExpressions(scope)
    requests.current.set(streamId, (requests.current.get(streamId) ?? 0) + 1)
    setPasses(streamId, NO_PASSES)
    setStreaming(streamId, true)
    const ac = new AbortController()
    expressionStreams.current.set(streamId, ac.signal)
    const canReact = () => expressionStreams.current.get(streamId) === ac.signal
    const markInteraction = (msg: GroupMessageView) => {
      if (msg.sessionId !== streamId) return
      setGroups(prev => prev.map(g => g.id === streamId ? { ...g, lastInteractionAt: msg.createdAt } : g))
      setMessages(streamId, prev => appendEvent(streamId, prev, msg))
    }

    try {
      await streamGroupChat(
        streamId,
        { input: text, routingMode: group.routingMode ?? 'auto' },
        {
          onUserMessage: msg => {
            if (msg.sessionId !== streamId) return
            accepted = true
            setInput(streamId, prev => (prev === rawInput ? '' : prev))
            markInteraction(msg)
          },
          onSpeakerStart: s => {
            speaker = s.peerId
            if (canReact()) acknowledgeTurn(scope, speaker)
            setLive(streamId, {
              working: false,
              peerId: s.peerId,
              peerName: s.peerName,
              avatar: s.avatar || null,
              role: s.role || null,
              content: '',
              trace: [],
            })
          },
          onExpression: (peerId, face) => {
            if (peerId === speaker && canReact()) showExpression(scope, peerId, face)
          },
          onRound: peerId => {
            setLive(streamId, prev => prev?.peerId === peerId ? { ...prev, working: false } : prev)
          },
          onReasoning: (_peerId, delta) => {
            setLive(streamId, prev => {
              if (!prev) return prev
              const nextTrace = prev.trace.slice()
              const last = nextTrace[nextTrace.length - 1]
              if (last && last.type === 'reasoning') {
                nextTrace[nextTrace.length - 1] = { ...last, text: (last.text ?? '') + delta }
              } else {
                nextTrace.push({ type: 'reasoning', text: delta, name: null, args: null, round: null })
              }
              return { ...prev, trace: nextTrace }
            })
          },
          onContent: (_peerId, delta) => {
            setLive(streamId, prev => (prev ? { ...prev, content: prev.content + delta } : prev))
          },
          onTool: (peerId, name, args) => {
            setLive(streamId, prev =>
              prev?.peerId === peerId
                ? {
                    ...prev,
                    working: true,
                    trace: [...prev.trace, { type: 'tool', text: null, name, args, round: null }],
                  }
                : prev,
            )
          },
          onProgress: msg => {
            if (msg.sessionId !== streamId || msg.kind !== 'progress') return
            markInteraction(msg)
            setLive(streamId, prev => prev && prev.peerId === msg.peerId ? { ...prev, content: '' } : prev)
          },
          onSpeakerEnd: msg => {
            speaker = null
            setLive(streamId, null)
            markInteraction(msg)
          },
          onPass: p => {
            speaker = null
            setLive(streamId, null)
            setPasses(streamId, prev => [...prev, p.peerName])
          },
          onDone: result => { if (result.stopped) clearExpressions(scope) },
          onError: msg => { clearExpressions(scope); notifyRef.current(msg) },
        },
        ac.signal,
      )
      if (!accepted) notifyRef.current('未确认发送成功，已保留草稿，请核对群聊记录。')
    } catch (e) {
      clearExpressions(scope)
      if (!(e instanceof DOMException && e.name === 'AbortError')) {
        notifyRef.current(errMsg(e))
      }
    } finally {
      setLive(streamId, null)
      if (canReact()) expressionStreams.current.delete(streamId)
      setStreaming(streamId, false)
      void loadMeta()
    }
  }, [isGroupLocked, getLoading, getLoadFailed, setPasses, setStreaming, setInput, setMessages, setLive, loadMeta])

  const stop = useCallback(async (groupId: string) => {
    if (getStopping(groupId)) return
    setStopping(groupId, true)
    const stream = expressionStreams.current.get(groupId)
    try {
      const result = await stopGroup(groupId)
      if (result.stopped && stream === expressionStreams.current.get(groupId)) {
        expressionStreams.current.delete(groupId)
        clearExpressions(groupScope(groupId))
      }
      notifyRef.current(result.stopped ? '已请求停止当前群聊发言' : '没有正在运行的发言')
      void loadMeta()
    } catch (e) {
      notifyRef.current(errMsg(e))
    } finally {
      setStopping(groupId, false)
    }
  }, [getStopping, setStopping, loadMeta])

  const compact = useCallback(async (group: GroupView) => {
    const id = group.id
    if (isGroupLocked(group)) return
    setCompacting(id, true)
    try {
      const res = await compactGroup(id)
      if (res.compacted) {
        notifyRef.current(`已压缩 ${res.compactedMessages} 条早期消息`)
        await loadMeta()
      } else {
        notifyRef.current('当前群聊较短，暂无需压缩')
      }
    } catch (e) {
      notifyRef.current(errMsg(e))
    } finally {
      setCompacting(id, false)
    }
  }, [isGroupLocked, setCompacting, loadMeta])

  const rewind = useCallback(async (group: GroupView, msg: GroupMessageView) => {
    const id = group.id
    if (msg.sessionId !== id || isGroupLocked(group) || getLoading(id) || msg.role !== 'user') return
    const currentMsgs = getMessages(id)
    const preview = rewindPreview(id, currentMsgs, msg)
    if (!preview) return
    if (getInput(id)) {
      notifyRef.current('请先保存或清空本群草稿，避免覆盖')
      return
    }
    const { last, count } = preview
    if (!last || !await confirmAction({
      title: '回退群聊', description: `从「${group.title || '当前群聊'}」移除这条及后续共 ${count} 条消息？`,
      note: '本条消息会放回输入框，已执行的外部操作不会撤销。', confirmLabel: '确认回退',
    })) return
    setLoading(id, true)
    requests.current.set(id, (requests.current.get(id) ?? 0) + 1)
    try {
      await rewindGroup(id, msg.id, last)
      setMessages(id, prev => prev.filter(m => m.id < msg.id))
      setInput(id, msg.content)
      notifyRef.current('已回退到该条消息')
      void loadMeta()
    } catch (e) {
      notifyRef.current(errMsg(e))
    } finally {
      void loadMessages(id)
    }
  }, [confirmAction, isGroupLocked, getLoading, setLoading, getMessages, setMessages, getInput, setInput, loadMeta, loadMessages])

  const inspectContext = useCallback(async (groupId: string, msg: GroupMessageView) => {
    if (msg.sessionId !== groupId) return
    try {
      const res = await getGroupMessageContext(groupId, msg.id)
      if (!res.context) {
        notifyRef.current('该消息没有留存原始请求上下文')
        return
      }
      setContextModal(groupId, { title: `${msg.peerName ?? '成员'} 的原始调用上下文`, text: prettyJson(res.context) })
    } catch (e) {
      notifyRef.current(errMsg(e))
    }
  }, [setContextModal])

  const updateRouting = useCallback(async (group: GroupView, mode: GroupRoutingMode) => {
    if (isGroupLocked(group)) return
    const id = group.id
    setSavingRouting(id, true)
    try {
      const updated = await updateGroup(id, { routingMode: mode })
      metaVersion.current++
      setGroups(prev => prev.map(g => (g.id === updated.id ? updated : g)))
    } catch (e) {
      notifyRef.current(errMsg(e))
    } finally {
      setSavingRouting(id, false)
    }
  }, [isGroupLocked, setSavingRouting])

  const createNewGroup = useCallback(async (payload: GroupConfigPayload): Promise<GroupView | null> => {
    try {
      const created = await createGroup(payload)
      metaVersion.current++
      setGroups(prev => [created, ...prev])
      notifyRef.current('群聊已创建')
      return created
    } catch (e) {
      notifyRef.current(errMsg(e))
      return null
    }
  }, [])

  const updateExistingGroup = useCallback(async (groupId: string, payload: GroupConfigPayload): Promise<GroupView | null> => {
    try {
      const updated = await updateGroup(groupId, payload)
      metaVersion.current++
      setGroups(prev => prev.map(g => (g.id === updated.id ? updated : g)))
      notifyRef.current('群聊配置已更新')
      return updated
    } catch (e) {
      notifyRef.current(errMsg(e))
      return null
    }
  }, [])

  const deleteExistingGroup = useCallback(async (group: GroupView): Promise<boolean> => {
    if (group.running || isGroupLocked(group)) return false
    if (!await confirmAction({
      title: '删除群聊', description: `删除「${group.title || '未命名群聊'}」和全部群聊记录？此操作无法撤销。`,
      confirmLabel: '确认删除群聊',
    })) return false
    try {
      await deleteGroup(group.id)
      metaVersion.current++
      setGroups(prev => prev.filter(g => g.id !== group.id))
      void loadMeta()
      notifyRef.current('已删除群聊')
      return true
    } catch (e) {
      notifyRef.current(errMsg(e))
      return false
    }
  }, [confirmAction, isGroupLocked, loadMeta])

  const activeState = {
    messages: getMessages(activeGroupId),
    live: getLive(activeGroupId),
    passes: getPasses(activeGroupId),
    streaming: activeStreaming,
    stopping: getStopping(activeGroupId),
    savingRouting: getSavingRouting(activeGroupId),
    compacting: getCompacting(activeGroupId),
    loading: getLoading(activeGroupId),
    loadFailed: getLoadFailed(activeGroupId),
    hasOlder: getHasOlder(activeGroupId),
    input: getInput(activeGroupId),
    contextModal: getContextModal(activeGroupId),
  }

  return {
    groups,
    metaState,
    loadMeta,
    activeGroupId,
    activeGroup,
    activeState,
    setInput,
    setContextModal,
    loadMessages,
    sendMessage,
    stop,
    compact,
    rewind,
    inspectContext,
    updateRouting,
    createNewGroup,
    updateExistingGroup,
    deleteExistingGroup,
    isGroupStreaming,
    isGroupLocked,
  }
}

export type GroupChatsController = ReturnType<typeof useGroupChats>
