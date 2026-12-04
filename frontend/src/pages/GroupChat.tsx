import { useCallback, useEffect, useMemo, useRef, useState, type KeyboardEvent } from 'react'
import ReactMarkdown from 'react-markdown'
import remarkGfm from 'remark-gfm'
import {
  ApiError,
  getSettings,
  listMaPeers,
  listProjects,
  type MaPeer,
  type Project,
  type TraceSegment,
} from '../api/client'
import {
  GROUP_ROUTING_OPTIONS,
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
} from '../api/groups'
import { AppIcon } from '../components/AppIcon'
import PageBoundary from '../components/PageBoundary'
import PeerAvatar from '../components/PeerAvatar'
import RukkshPage from '../components/RukkshPage'
import Toast from '../components/Toast'

type LiveSpeaker = {
  peerId: string
  peerName: string
  avatar: string | null
  role: string | null
  content: string
  trace: TraceSegment[]
}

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

function fmtTime(ts: number): string {
  const d = new Date(ts)
  if (Number.isNaN(d.getTime())) return ''
  const p = (n: number) => String(n).padStart(2, '0')
  return `${p(d.getHours())}:${p(d.getMinutes())}`
}

function detectMention(value: string, caret: number): { start: number; query: string } | null {
  const before = value.slice(0, caret)
  const at = before.lastIndexOf('@')
  if (at < 0) return null
  const query = before.slice(at + 1)
  if (/\s/.test(query)) return null
  return { start: at, query }
}

function prettyJson(raw: string): string {
  try {
    return JSON.stringify(JSON.parse(raw), null, 2)
  } catch {
    return raw
  }
}

export default function GroupChat() {
  return (
    <RukkshPage title="群聊" backHref="#/dashboard" backLabel="返回 Dashboard">
      <PageBoundary>
        <GroupChatWorkspace />
      </PageBoundary>
    </RukkshPage>
  )
}

function GroupChatWorkspace() {
  const [groups, setGroups] = useState<GroupView[]>([])
  const [peers, setPeers] = useState<MaPeer[]>([])
  const [projects, setProjects] = useState<Project[]>([])
  const [models, setModels] = useState<{ id: string; name: string }[]>([])
  const [activeId, setActiveId] = useState<string | null>(null)
  const [messages, setMessages] = useState<GroupMessageView[]>([])
  const [live, setLive] = useState<LiveSpeaker | null>(null)
  const [passes, setPasses] = useState<string[]>([])
  const [busy, setBusy] = useState(false)
  const [compacting, setCompacting] = useState(false)
  const [input, setInput] = useState('')
  const [mention, setMention] = useState<{ start: number; query: string; index: number } | null>(null)
  const [createOpen, setCreateOpen] = useState(false)
  const [editOpen, setEditOpen] = useState(false)
  const [contextModal, setContextModal] = useState<{ title: string; text: string } | null>(null)
  const [toast, setToast] = useState<{ msg: string; kind?: 'ok' | 'err' } | null>(null)
  const [expandedTrace, setExpandedTrace] = useState<Set<number>>(new Set())

  const abortRef = useRef<AbortController | null>(null)
  const inputRef = useRef<HTMLTextAreaElement>(null)
  const bottomRef = useRef<HTMLDivElement>(null)

  const notify = useCallback((msg: string, kind: 'ok' | 'err' = 'ok') => setToast({ msg, kind }), [])

  const activeGroup = useMemo(() => groups.find(g => g.id === activeId) ?? null, [groups, activeId])
  const peerById = useMemo(() => {
    const map = new Map<string, MaPeer>()
    for (const p of peers) map.set(p.id, p)
    return map
  }, [peers])
  const projectById = useMemo(() => {
    const map = new Map<string, Project>()
    for (const p of projects) map.set(p.id, p)
    return map
  }, [projects])

  const loadMeta = useCallback(async () => {
    try {
      const [gList, pList, projList, settings] = await Promise.all([
        listGroups(),
        listMaPeers(),
        listProjects(),
        getSettings(),
      ])
      setGroups(gList)
      setPeers(pList)
      setProjects(projList)
      setModels(settings.models.map(m => ({ id: m.id, name: m.name })))

      const hashParams = new URLSearchParams(window.location.hash.split('?')[1] ?? '')
      const urlGroup = hashParams.get('id')
      const urlProject = hashParams.get('project')
      setActiveId(prev => {
        if (prev && gList.some(g => g.id === prev)) return prev
        if (urlGroup && gList.some(g => g.id === urlGroup)) return urlGroup
        if (urlProject) {
          const match = gList.find(g => g.projectId === urlProject)
          if (match) return match.id
        }
        return gList[0]?.id ?? null
      })
    } catch (e) {
      notify(errMsg(e), 'err')
    }
  }, [notify])

  const loadMessages = useCallback(async (id: string) => {
    try {
      setMessages(await listGroupMessages(id))
    } catch (e) {
      notify(errMsg(e), 'err')
    }
  }, [notify])

  useEffect(() => {
    void loadMeta()
  }, [loadMeta])

  useEffect(() => {
    if (!activeId) {
      setMessages([])
      return
    }
    setPasses([])
    void loadMessages(activeId)
  }, [activeId, loadMessages])

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ behavior: 'smooth', block: 'end' })
  }, [messages.length, live?.content, live?.trace.length])

  const mentionCandidates = useMemo(() => {
    if (!mention || !activeGroup) return []
    const q = mention.query.toLowerCase()
    return activeGroup.members.filter(m => !q || m.name.toLowerCase().includes(q))
  }, [mention, activeGroup])

  const syncMention = (value: string, caret: number) => {
    const hit = detectMention(value, caret)
    if (!hit) {
      setMention(null)
      return
    }
    setMention(prev => ({
      start: hit.start,
      query: hit.query,
      index: prev && prev.query === hit.query ? prev.index : 0,
    }))
  }

  const applyMention = (name: string) => {
    if (!mention) return
    const caret = mention.start + 1 + mention.query.length
    const before = input.slice(0, mention.start)
    const next = `${before}@${name} ${input.slice(caret)}`
    setInput(next)
    setMention(null)
    const pos = before.length + name.length + 2
    requestAnimationFrame(() => {
      const el = inputRef.current
      if (!el) return
      el.focus()
      el.setSelectionRange(pos, pos)
    })
  }

  const handleSend = async () => {
    const text = input.trim()
    if (!text || busy) return
    let targetId = activeId
    if (!targetId) {
      if (peers.length === 0) {
        notify('请先在「智能体」页创建成员', 'err')
        return
      }
      try {
        const created = await createGroup({ memberIds: peers.map(p => p.id), routingMode: 'auto' })
        setGroups(prev => [created, ...prev])
        setActiveId(created.id)
        targetId = created.id
      } catch (e) {
        notify(errMsg(e), 'err')
        return
      }
    }

    setInput('')
    setMention(null)
    setPasses([])
    setBusy(true)
    const ac = new AbortController()
    abortRef.current = ac

    try {
      await streamGroupChat(
        targetId,
        { input: text, routingMode: activeGroup?.routingMode ?? 'auto' },
        {
          onUserMessage: msg => {
            setMessages(prev => [...prev.filter(m => m.id !== msg.id), msg])
          },
          onSpeakerStart: s => {
            setLive({
              peerId: s.peerId,
              peerName: s.peerName,
              avatar: s.avatar || null,
              role: s.role || null,
              content: '',
              trace: [],
            })
          },
          onReasoning: (_peerId, delta) => {
            setLive(prev => {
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
            setLive(prev => (prev ? { ...prev, content: prev.content + delta } : prev))
          },
          onTool: (_peerId, name, args) => {
            setLive(prev =>
              prev
                ? {
                    ...prev,
                    trace: [...prev.trace, { type: 'tool', text: null, name, args, round: null }],
                  }
                : prev,
            )
          },
          onSpeakerEnd: msg => {
            setLive(null)
            setMessages(prev => [...prev.filter(m => m.id !== msg.id), msg])
          },
          onPass: p => {
            setLive(null)
            setPasses(prev => [...prev, p.peerName])
          },
          onError: msg => notify(msg, 'err'),
        },
        ac.signal,
      )
      await loadMeta()
    } catch (e) {
      if (!(e instanceof DOMException && e.name === 'AbortError')) {
        notify(errMsg(e), 'err')
      }
    } finally {
      setLive(null)
      setBusy(false)
      abortRef.current = null
    }
  }

  const handleStop = async () => {
    if (!activeId) return
    try {
      await stopGroup(activeId)
      notify('已停止当前群聊发言')
    } catch (e) {
      notify(errMsg(e), 'err')
    }
  }

  const handleCompact = async () => {
    if (!activeId || compacting || busy) return
    setCompacting(true)
    try {
      const res = await compactGroup(activeId)
      if (res.compacted) {
        notify(`已压缩 ${res.compactedMessages} 条早期消息，进入新上下文 Epoch`)
        await loadMeta()
      } else {
        notify('当前群聊较短，暂无需压缩')
      }
    } catch (e) {
      notify(errMsg(e), 'err')
    } finally {
      setCompacting(false)
    }
  }

  const handleRewind = async (msg: GroupMessageView) => {
    if (!activeId || busy) return
    try {
      await rewindGroup(activeId, msg.id)
      setMessages(prev => prev.filter(m => m.id < msg.id))
      setInput(msg.content)
      notify('已回退到该条消息')
      inputRef.current?.focus()
    } catch (e) {
      notify(errMsg(e), 'err')
    }
  }

  const handleDeleteGroup = async (id: string) => {
    try {
      await deleteGroup(id)
      setGroups(prev => {
        const next = prev.filter(g => g.id !== id)
        if (activeId === id) setActiveId(next[0]?.id ?? null)
        return next
      })
      notify('已删除群聊')
    } catch (e) {
      notify(errMsg(e), 'err')
    }
  }

  const handleInspectContext = async (msg: GroupMessageView) => {
    if (!activeId) return
    try {
      const res = await getGroupMessageContext(activeId, msg.id)
      if (!res.context) {
        notify('该消息没有留存原始请求上下文', 'err')
        return
      }
      setContextModal({ title: `${msg.peerName ?? '成员'} 的原始调用上下文`, text: prettyJson(res.context) })
    } catch (e) {
      notify(errMsg(e), 'err')
    }
  }

  const handleQuickRouting = async (mode: GroupRoutingMode) => {
    if (!activeGroup) return
    try {
      const updated = await updateGroup(activeGroup.id, { routingMode: mode })
      setGroups(prev => prev.map(g => (g.id === updated.id ? updated : g)))
    } catch (e) {
      notify(errMsg(e), 'err')
    }
  }

  const onComposerKeyDown = (e: KeyboardEvent<HTMLTextAreaElement>) => {
    if (mention && mentionCandidates.length > 0) {
      if (e.key === 'ArrowDown') {
        e.preventDefault()
        setMention(m => (m ? { ...m, index: (m.index + 1) % mentionCandidates.length } : null))
        return
      }
      if (e.key === 'ArrowUp') {
        e.preventDefault()
        setMention(m =>
          m ? { ...m, index: (m.index - 1 + mentionCandidates.length) % mentionCandidates.length } : null,
        )
        return
      }
      if (e.key === 'Enter' || e.key === 'Tab') {
        e.preventDefault()
        const target = mentionCandidates[Math.min(mention.index, mentionCandidates.length - 1)]
        if (target) applyMention(target.name)
        return
      }
      if (e.key === 'Escape') {
        e.preventDefault()
        setMention(null)
        return
      }
    }
    if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) {
      e.preventDefault()
      void handleSend()
    }
  }

  const toggleTrace = (id: number) => {
    setExpandedTrace(prev => {
      const next = new Set(prev)
      if (next.has(id)) next.delete(id)
      else next.add(id)
      return next
    })
  }

  return (
    <div className="mx-auto flex h-[calc(100vh-7.5rem)] max-w-7xl gap-4 px-2 pb-4">
      {/* 左侧群聊列表 */}
      <aside className="flex w-72 shrink-0 flex-col rounded-2xl border border-line bg-surface/80 p-3">
        <div className="mb-3 flex items-center justify-between gap-2">
          <h2 className="text-sm font-semibold text-fg">多智能体群聊</h2>
          <button
            type="button"
            onClick={() => setCreateOpen(true)}
            className="inline-flex cursor-pointer items-center gap-1 rounded-lg bg-accent px-2.5 py-1.5 text-xs font-medium text-accent-fg transition hover:opacity-90"
          >
            <AppIcon name="plus" size={14} />
            新建群聊
          </button>
        </div>

        <div className="flex-1 space-y-1.5 overflow-y-auto pr-0.5">
          {groups.length === 0 ? (
            <div className="rounded-xl border border-dashed border-line p-4 text-center text-xs text-muted">
              暂无群聊，点击右上角「新建群聊」挑选成员开始讨论。
            </div>
          ) : (
            groups.map(g => {
              const selected = g.id === activeId
              const proj = g.projectId ? projectById.get(g.projectId) : null
              return (
                <div
                  key={g.id}
                  onClick={() => setActiveId(g.id)}
                  className={`group flex cursor-pointer flex-col gap-1.5 rounded-xl border p-2.5 transition ${
                    selected
                      ? 'border-accent/60 bg-accent/10'
                      : 'border-transparent hover:border-line hover:bg-surface'
                  }`}
                >
                  <div className="flex items-start justify-between gap-2">
                    <span className="line-clamp-1 text-sm font-medium text-fg">
                      {g.title || '未命名群聊'}
                    </span>
                    <button
                      type="button"
                      title="删除群聊"
                      onClick={e => {
                        e.stopPropagation()
                        void handleDeleteGroup(g.id)
                      }}
                      className="cursor-pointer rounded p-0.5 text-muted opacity-0 transition hover:text-red-500 group-hover:opacity-100"
                    >
                      <AppIcon name="trash" size={13} />
                    </button>
                  </div>
                  <div className="flex items-center justify-between gap-2">
                    <div className="flex -space-x-1.5 overflow-hidden">
                      {g.members.slice(0, 5).map(m => (
                        <PeerAvatar key={m.id} name={m.name} avatar={m.avatar} size="h-5 w-5" textClass="text-[10px]" />
                      ))}
                      {g.members.length > 5 && (
                        <span className="flex h-5 w-5 items-center justify-center rounded-full bg-line text-[10px] text-muted">
                          +{g.members.length - 5}
                        </span>
                      )}
                    </div>
                    <span className="text-[11px] text-muted">{g.messageCount} 条</span>
                  </div>
                  {proj && (
                    <div className="truncate text-[11px] text-muted">
                      项目：{proj.name}
                    </div>
                  )}
                </div>
              )
            })
          )}
        </div>
      </aside>

      {/* 右侧主群聊区 */}
      <section className="flex min-w-0 flex-1 flex-col rounded-2xl border border-line bg-surface/70">
        {/* 顶栏 */}
        <header className="flex flex-wrap items-center justify-between gap-2 border-b border-line px-4 py-3">
          <div className="min-w-0">
            <div className="flex items-center gap-2">
              <h3 className="truncate text-base font-semibold text-fg">
                {activeGroup ? activeGroup.title || '未命名群聊' : '选择一个群聊或新建'}
              </h3>
              {activeGroup?.projectId && (
                <span className="rounded-full border border-line bg-bg/60 px-2 py-0.5 text-[11px] text-muted">
                  共享项目记忆：{projectById.get(activeGroup.projectId)?.name ?? activeGroup.projectId}
                </span>
              )}
              {activeGroup?.compacted && (
                <span className="rounded-full bg-accent/15 px-2 py-0.5 text-[11px] text-accent">
                  已 Epoch 压缩
                </span>
              )}
            </div>
            {activeGroup && (
              <div className="mt-1 flex flex-wrap items-center gap-2">
                {activeGroup.members.map(m => (
                  <button
                    key={m.id}
                    type="button"
                    title={`点名 @${m.name}`}
                    onClick={() => {
                      setInput(prev => `${prev}${prev && !prev.endsWith(' ') ? ' ' : ''}@${m.name} `)
                      inputRef.current?.focus()
                    }}
                    className="inline-flex cursor-pointer items-center gap-1 rounded-full border border-line bg-bg/60 px-2 py-0.5 text-xs text-fg transition hover:border-accent/60"
                  >
                    <PeerAvatar name={m.name} avatar={m.avatar} size="h-4 w-4" textClass="text-[10px]" />
                    <span>{m.name}</span>
                    {m.role && (
                      <span className="text-[10px] text-muted">· {m.role}</span>
                    )}
                  </button>
                ))}
              </div>
            )}
          </div>

          {activeGroup && (
            <div className="flex items-center gap-2">
              <select
                aria-label="发言调度策略"
                value={activeGroup.routingMode}
                onChange={e => void handleQuickRouting(e.target.value as GroupRoutingMode)}
                className="rounded-lg border border-line bg-bg px-2.5 py-1.5 text-xs text-fg"
              >
                {GROUP_ROUTING_OPTIONS.map(opt => (
                  <option key={opt.value} value={opt.value}>
                    {opt.label}
                  </option>
                ))}
              </select>
              <button
                type="button"
                disabled={compacting || busy}
                onClick={() => void handleCompact()}
                title="手动触发上下文 Epoch 压缩，恢复 Prompt Cache 命中率"
                className="cursor-pointer rounded-lg border border-line bg-bg px-2.5 py-1.5 text-xs text-fg transition hover:border-accent/60 disabled:opacity-50"
              >
                {compacting ? '压缩中…' : '压缩上下文'}
              </button>
              <button
                type="button"
                onClick={() => setEditOpen(true)}
                className="cursor-pointer rounded-lg border border-line bg-bg px-2.5 py-1.5 text-xs text-fg transition hover:border-accent/60"
              >
                群设置
              </button>
            </div>
          )}
        </header>

        {/* 消息流 */}
        <div className="flex-1 space-y-4 overflow-y-auto px-5 py-4">
          {!activeGroup ? (
            <div className="flex h-full flex-col items-center justify-center gap-3 text-center text-sm text-muted">
              <p>Grok 风格统一多智能体群聊 · 共享时间线 + 共享项目图谱记忆 + @点名接力</p>
              <button
                type="button"
                onClick={() => setCreateOpen(true)}
                className="cursor-pointer rounded-xl bg-accent px-4 py-2 text-sm font-medium text-accent-fg"
              >
                创建第一个群聊
              </button>
            </div>
          ) : messages.length === 0 && !live ? (
            <div className="flex h-full flex-col items-center justify-center gap-2 text-center text-sm text-muted">
              <p>在下方直接提问，或输入 <code className="rounded bg-bg px-1.5 py-0.5">@成员名</code> 点名特定智能体。</p>
              <p className="text-xs">群内成员共享同一条只追加时间线，绑项目后自动共享项目知识图谱记忆。</p>
            </div>
          ) : (
            <>
              {messages.map(msg => {
                if (msg.role === 'event') {
                  return (
                    <div key={msg.id} className="text-center text-xs text-muted">
                      {msg.content}
                    </div>
                  )
                }
                const isUser = msg.role === 'user'
                const peer = msg.peerId ? peerById.get(msg.peerId) : undefined
                const hasTrace = Boolean((msg.trace && msg.trace.length > 0) || msg.reasoning)
                const traceOpen = expandedTrace.has(msg.id)
                return (
                  <div key={msg.id} className={`flex gap-3 ${isUser ? 'justify-end' : 'justify-start'}`}>
                    {!isUser && (
                      <div className="mt-0.5 shrink-0">
                        <PeerAvatar name={msg.peerName ?? '成员'} avatar={peer?.avatar ?? null} size="h-8 w-8" />
                      </div>
                    )}
                    <div className={`max-w-[78%] space-y-1.5 ${isUser ? 'items-end' : 'items-start'}`}>
                      <div className={`flex items-center gap-2 text-xs text-muted ${isUser ? 'justify-end' : ''}`}>
                        {!isUser && (
                          <span className="font-medium text-fg">{msg.peerName ?? '成员'}</span>
                        )}
                        {!isUser && peer?.role && (
                          <span className="rounded bg-bg px-1.5 py-0.5 text-[10px]">{peer.role}</span>
                        )}
                        <span>{fmtTime(msg.createdAt)}</span>
                        {isUser && !busy && (
                          <button
                            type="button"
                            onClick={() => void handleRewind(msg)}
                            className="cursor-pointer text-[11px] hover:text-fg"
                          >
                            回退重发
                          </button>
                        )}
                        {!isUser && (
                          <button
                            type="button"
                            onClick={() => void handleInspectContext(msg)}
                            className="cursor-pointer text-[11px] hover:text-fg"
                          >
                            上下文
                          </button>
                        )}
                      </div>

                      {!isUser && hasTrace && (
                        <div className="rounded-lg border border-line/80 bg-bg/60 px-3 py-1.5 text-xs">
                          <button
                            type="button"
                            onClick={() => toggleTrace(msg.id)}
                            className="flex cursor-pointer items-center gap-1.5 text-muted hover:text-fg"
                          >
                            <span>{traceOpen ? '▾' : '▸'}</span>
                            <span>
                              思考与工具过程
                              {msg.trace ? `（${msg.trace.length} 段）` : ''}
                            </span>
                          </button>
                          {traceOpen && (
                            <div className="mt-2 space-y-2 border-t border-line/60 pt-2 text-xs text-muted">
                              {msg.trace && msg.trace.length > 0 ? (
                                msg.trace.map((seg, i) =>
                                  seg.type === 'tool' ? (
                                    <div key={i} className="rounded bg-surface px-2 py-1 font-mono text-[11px]">
                                      工具调用：{seg.name}({seg.args})
                                    </div>
                                  ) : (
                                    <pre key={i} className="whitespace-pre-wrap font-sans leading-relaxed">
                                      {seg.text}
                                    </pre>
                                  ),
                                )
                              ) : (
                                <pre className="whitespace-pre-wrap font-sans leading-relaxed">{msg.reasoning}</pre>
                              )}
                            </div>
                          )}
                        </div>
                      )}

                      <div
                        className={`rounded-2xl px-4 py-2.5 text-sm leading-relaxed ${
                          isUser
                            ? 'bg-accent text-accent-fg'
                            : 'border border-line bg-bg text-fg'
                        }`}
                      >
                        {isUser ? (
                          <div className="whitespace-pre-wrap">{msg.content}</div>
                        ) : (
                          <div className="prose prose-sm max-w-none dark:prose-invert">
                            <ReactMarkdown remarkPlugins={[remarkGfm]}>{msg.content}</ReactMarkdown>
                          </div>
                        )}
                      </div>
                    </div>
                  </div>
                )
              })}

              {/* 实时流式发言气泡 */}
              {live && (
                <div className="flex gap-3">
                  <div className="mt-0.5 shrink-0">
                    <PeerAvatar name={live.peerName} avatar={live.avatar} size="h-8 w-8" />
                  </div>
                  <div className="max-w-[78%] space-y-1.5">
                    <div className="flex items-center gap-2 text-xs text-muted">
                      <span className="font-medium text-fg">{live.peerName}</span>
                      {live.role && <span className="rounded bg-bg px-1.5 py-0.5 text-[10px]">{live.role}</span>}
                      <span className="animate-pulse text-accent">正在回应…</span>
                    </div>
                    {live.trace.length > 0 && (
                      <div className="rounded-lg border border-line/70 bg-bg/60 px-3 py-1.5 text-xs text-muted">
                        {live.trace.map((seg, i) =>
                          seg.type === 'tool' ? (
                            <div key={i} className="font-mono text-[11px]">
                              正在调用工具：{seg.name}
                            </div>
                          ) : (
                            <div key={i} className="line-clamp-3 whitespace-pre-wrap">
                              {seg.text}
                            </div>
                          ),
                        )}
                      </div>
                    )}
                    <div className="rounded-2xl border border-accent/40 bg-bg px-4 py-2.5 text-sm leading-relaxed text-fg">
                      {live.content ? (
                        <div className="prose prose-sm max-w-none dark:prose-invert">
                          <ReactMarkdown remarkPlugins={[remarkGfm]}>{live.content}</ReactMarkdown>
                        </div>
                      ) : (
                        <span className="text-xs text-muted">思考中…</span>
                      )}
                    </div>
                  </div>
                </div>
              )}

              {passes.length > 0 && (
                <div className="text-center text-xs text-muted">
                  {passes.join('、')} 选择静默让过（[PASS]）
                </div>
              )}
              <div ref={bottomRef} />
            </>
          )}
        </div>

        {/* 输入区 */}
        <div className="relative border-t border-line p-3">
          {mention && mentionCandidates.length > 0 && (
            <div className="absolute bottom-full left-3 mb-2 w-64 rounded-xl border border-line bg-surface p-1.5 shadow-lg">
              {mentionCandidates.map((m, i) => (
                <button
                  key={m.id}
                  type="button"
                  onClick={() => applyMention(m.name)}
                  className={`flex w-full cursor-pointer items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-xs ${
                    i === Math.min(mention.index, mentionCandidates.length - 1)
                      ? 'bg-accent/15 text-fg'
                      : 'text-muted hover:bg-bg'
                  }`}
                >
                  <PeerAvatar name={m.name} avatar={m.avatar} size="h-5 w-5" textClass="text-[10px]" />
                  <span className="font-medium text-fg">{m.name}</span>
                  {m.role && <span className="truncate text-[11px] text-muted">{m.role}</span>}
                </button>
              ))}
            </div>
          )}

          <div className="flex items-end gap-2">
            <textarea
              ref={inputRef}
              rows={2}
              value={input}
              onChange={e => {
                setInput(e.target.value)
                syncMention(e.target.value, e.target.selectionStart ?? e.target.value.length)
              }}
              onKeyDown={onComposerKeyDown}
              placeholder="输入群聊消息，输入 @ 可点名成员；Enter 发送，Shift+Enter 换行"
              className="flex-1 resize-none rounded-xl border border-line bg-bg px-3.5 py-2.5 text-sm text-fg outline-none focus:border-accent"
            />
            {busy ? (
              <button
                type="button"
                onClick={() => void handleStop()}
                className="cursor-pointer rounded-xl bg-red-600 px-4 py-2.5 text-sm font-medium text-white transition hover:bg-red-700"
              >
                停止
              </button>
            ) : (
              <button
                type="button"
                disabled={!input.trim()}
                onClick={() => void handleSend()}
                className="cursor-pointer rounded-xl bg-accent px-4 py-2.5 text-sm font-medium text-accent-fg transition hover:opacity-90 disabled:opacity-40"
              >
                发送
              </button>
            )}
          </div>
        </div>
      </section>

      {/* 新建 / 编辑群聊弹窗 */}
      {(createOpen || (editOpen && activeGroup)) && (
        <GroupConfigModal
          title={createOpen ? '新建群聊' : '编辑群聊配置'}
          initial={createOpen ? null : activeGroup}
          peers={peers}
          projects={projects}
          models={models}
          onClose={() => {
            setCreateOpen(false)
            setEditOpen(false)
          }}
          onSubmit={async payload => {
            try {
              if (createOpen) {
                const created = await createGroup(payload)
                setGroups(prev => [created, ...prev])
                setActiveId(created.id)
                setCreateOpen(false)
                notify('群聊已创建')
              } else if (activeGroup) {
                const updated = await updateGroup(activeGroup.id, payload)
                setGroups(prev => prev.map(g => (g.id === updated.id ? updated : g)))
                setEditOpen(false)
                notify('群聊配置已更新')
              }
            } catch (e) {
              notify(errMsg(e), 'err')
            }
          }}
        />
      )}

      {/* 原始上下文查看弹窗 */}
      {contextModal && (
        <div
          onClick={() => setContextModal(null)}
          className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4"
        >
          <div
            onClick={e => e.stopPropagation()}
            className="flex max-h-[82vh] w-full max-w-4xl flex-col rounded-2xl border border-line bg-surface p-4 shadow-xl"
          >
            <div className="mb-3 flex items-center justify-between">
              <h3 className="text-sm font-semibold text-fg">{contextModal.title}</h3>
              <button
                type="button"
                onClick={() => setContextModal(null)}
                className="cursor-pointer rounded-lg border border-line px-2.5 py-1 text-xs text-muted hover:text-fg"
              >
                关闭
              </button>
            </div>
            <pre className="flex-1 overflow-auto rounded-xl bg-bg p-3 text-xs leading-relaxed text-fg">
              {contextModal.text}
            </pre>
          </div>
        </div>
      )}

      <Toast
        message={toast?.msg ?? null}
        kind={toast?.kind === 'err' ? 'error' : 'success'}
        onClose={() => setToast(null)}
      />
    </div>
  )
}

function GroupConfigModal({
  title,
  initial,
  peers,
  projects,
  models,
  onClose,
  onSubmit,
}: {
  title: string
  initial: GroupView | null
  peers: MaPeer[]
  projects: Project[]
  models: { id: string; name: string }[]
  onClose: () => void
  onSubmit: (payload: {
    title: string | null
    memberIds: string[]
    projectId: string | null
    modelId: string | null
    routingMode: GroupRoutingMode
  }) => Promise<void>
}) {
  const [name, setName] = useState(initial?.title ?? '')
  const [selected, setSelected] = useState<string[]>(
    initial?.memberIds?.length ? initial.memberIds : peers.map(p => p.id),
  )
  const [projectId, setProjectId] = useState(initial?.projectId ?? '')
  const [modelId, setModelId] = useState(initial?.modelId ?? '')
  const [routingMode, setRoutingMode] = useState<GroupRoutingMode>(initial?.routingMode ?? 'auto')
  const [saving, setSaving] = useState(false)

  const toggleMember = (id: string) => {
    setSelected(prev => (prev.includes(id) ? prev.filter(x => x !== id) : [...prev, id]))
  }

  return (
    <div
      onClick={onClose}
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4"
    >
      <div
        onClick={e => e.stopPropagation()}
        className="w-full max-w-lg space-y-4 rounded-2xl border border-line bg-surface p-5 shadow-xl"
      >
        <h3 className="text-base font-semibold text-fg">{title}</h3>

        <div className="space-y-1">
          <label className="text-xs text-muted">群聊标题（可留空，首句自动生成）</label>
          <input
            value={name}
            onChange={e => setName(e.target.value)}
            placeholder="例如：架构评审群 / 剧情创作群"
            className="w-full rounded-xl border border-line bg-bg px-3 py-2 text-sm text-fg"
          />
        </div>

        <div className="space-y-1.5">
          <label className="text-xs text-muted">选择群成员（已选 {selected.length} 位）</label>
          <div className="grid max-h-48 grid-cols-2 gap-2 overflow-y-auto pr-1">
            {peers.map(p => {
              const checked = selected.includes(p.id)
              return (
                <button
                  key={p.id}
                  type="button"
                  onClick={() => toggleMember(p.id)}
                  className={`flex cursor-pointer items-center gap-2 rounded-xl border p-2 text-left text-xs transition ${
                    checked ? 'border-accent bg-accent/10 text-fg' : 'border-line bg-bg text-muted'
                  }`}
                >
                  <PeerAvatar name={p.name} avatar={p.avatar} size="h-6 w-6" textClass="text-[11px]" />
                  <div className="min-w-0 flex-1">
                    <div className="truncate font-medium text-fg">{p.name}</div>
                    {p.role && <div className="truncate text-[10px] text-muted">{p.role}</div>}
                  </div>
                </button>
              )
            })}
          </div>
        </div>

        <div className="grid grid-cols-2 gap-3">
          <div className="space-y-1">
            <label className="text-xs text-muted">绑定项目（共享项目 Graph Memory）</label>
            <select
              value={projectId}
              onChange={e => setProjectId(e.target.value)}
              className="w-full rounded-xl border border-line bg-bg px-3 py-2 text-xs text-fg"
            >
              <option value="">不绑定项目</option>
              {projects.map(p => (
                <option key={p.id} value={p.id}>
                  {p.name}
                </option>
              ))}
            </select>
          </div>
          <div className="space-y-1">
            <label className="text-xs text-muted">默认兜底模型</label>
            <select
              value={modelId}
              onChange={e => setModelId(e.target.value)}
              className="w-full rounded-xl border border-line bg-bg px-3 py-2 text-xs text-fg"
            >
              <option value="">跟随成员 / 系统默认</option>
              {models.map(m => (
                <option key={m.id} value={m.id}>
                  {m.name}
                </option>
              ))}
            </select>
          </div>
        </div>

        <div className="space-y-1">
          <label className="text-xs text-muted">发言调度模式</label>
          <div className="grid grid-cols-2 gap-2">
            {GROUP_ROUTING_OPTIONS.map(opt => (
              <button
                key={opt.value}
                type="button"
                onClick={() => setRoutingMode(opt.value)}
                className={`cursor-pointer rounded-xl border p-2 text-left transition ${
                  routingMode === opt.value
                    ? 'border-accent bg-accent/10 text-fg'
                    : 'border-line bg-bg text-muted'
                }`}
              >
                <div className="text-xs font-medium text-fg">{opt.label}</div>
                <div className="mt-0.5 text-[10px] text-muted">{opt.hint}</div>
              </button>
            ))}
          </div>
        </div>

        <div className="flex justify-end gap-2 pt-2">
          <button
            type="button"
            onClick={onClose}
            className="cursor-pointer rounded-xl border border-line px-4 py-2 text-xs text-muted hover:text-fg"
          >
            取消
          </button>
          <button
            type="button"
            disabled={saving || selected.length === 0}
            onClick={async () => {
              setSaving(true)
              try {
                await onSubmit({
                  title: name.trim() || null,
                  memberIds: selected,
                  projectId: projectId || null,
                  modelId: modelId || null,
                  routingMode,
                })
              } finally {
                setSaving(false)
              }
            }}
            className="cursor-pointer rounded-xl bg-accent px-4 py-2 text-xs font-medium text-accent-fg disabled:opacity-40"
          >
            {saving ? '保存中…' : '保存'}
          </button>
        </div>
      </div>
    </div>
  )
}
