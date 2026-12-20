import { useEffect, useLayoutEffect, useMemo, useRef, useState, type KeyboardEvent, type RefObject } from 'react'
import { ArrowDown, PanelLeftOpen, SlidersHorizontal } from 'lucide-react'
import type { MaPeer, Project } from '../../api/client'
import { GROUP_ROUTING_OPTIONS, type GroupRoutingMode, type GroupView } from '../../api/groups'
import { AppIcon } from '../../components/AppIcon'
import ChatMarkdown from '../../components/ChatMarkdown'
import PeerAvatar from '../../components/PeerAvatar'
import LiveAgentAvatar, { type AvatarActivity } from '../../components/LiveAgentAvatar'
import { groupScope } from '../../components/agentExpressions'
import { RukkshAppearanceButton } from '../../components/RukkshAppearance'
import { Select } from '../../components/Select'
import GroupAvatar from './GroupAvatar'
import type { GroupChatsController } from './useGroupChats'
import './groupPane.css'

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

function ContextInspectorDialog({
  title,
  text,
  onClose,
}: {
  title: string
  text: string
  onClose: () => void
}) {
  const dialogRef = useRef<HTMLDialogElement>(null)
  const backdropPress = useRef(false)

  useLayoutEffect(() => {
    const dialog = dialogRef.current
    dialog?.showModal()
    return () => {
      dialog?.close()
    }
  }, [])

  return (
    <dialog
      ref={dialogRef}
      className="rukksh-surface sl-gcontext"
      aria-label={title}
      onCancel={event => {
        event.preventDefault()
        onClose()
      }}
      onPointerDown={event => {
        backdropPress.current = event.target === event.currentTarget
      }}
      onClick={event => {
        if (backdropPress.current && event.target === event.currentTarget) onClose()
      }}
    >
      <div className="sl-gcontext__box">
        <header className="sl-gcontext__head">
          <h3>{title}</h3>
          <button type="button" className="sl-gcontext__close" aria-label="关闭" title="关闭（Esc）" onClick={onClose}>
            <AppIcon name="close" size={16} />
          </button>
        </header>
        <pre className="sl-gcontext__pre scrollbar-slim">{text}</pre>
      </div>
    </dialog>
  )
}

export default function GroupChatPane({
  occluded,
  controller,
  activeGroupId,
  projectTarget,
  peers,
  projects,
  narrow,
  sidebarOpen,
  menuRef,
  connErr,
  onOpenSidebar,
  onOpenCreateGroup,
  onOpenEditGroup,
}: {
  occluded: boolean
  controller: GroupChatsController
  activeGroupId: string | null
  projectTarget: string | null
  peers: MaPeer[]
  projects: Project[]
  narrow: boolean
  sidebarOpen: boolean
  menuRef: RefObject<HTMLButtonElement | null>
  connErr?: string | null
  onOpenSidebar: () => void
  onOpenCreateGroup: (defaultProject?: string) => void
  onOpenEditGroup: (group: GroupView) => void
}) {
  const {
    metaState,
    loadMeta,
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
    isGroupLocked,
  } = controller

  const {
    messages,
    live,
    passes,
    streaming,
    stopping,
    compacting,
    loading,
    loadFailed,
    hasOlder,
    input,
    contextModal,
  } = activeState

  const [mention, setMention] = useState<{ start: number; query: string; index: number } | null>(null)
  const [expandedTrace, setExpandedTrace] = useState<Set<number>>(() => new Set())
  const [awayFromBottom, setAwayFromBottom] = useState(false)
  const followBottom = useRef(true)
  const scrollRef = useRef<HTMLDivElement>(null)
  const inputRef = useRef<HTMLTextAreaElement>(null)

  const peerById = useMemo(() => new Map(peers.map(p => [p.id, p])), [peers])
  const projectById = useMemo(() => new Map(projects.map(p => [p.id, p])), [projects])

  const scope = activeGroupId ? groupScope(activeGroupId) : null
  const activity: AvatarActivity = !live || stopping ? 'idle'
    : live.working ? 'working' : live.content ? 'speaking' : 'thinking'
  const busy = streaming || !!activeGroup?.running
  const locked = activeGroup ? isGroupLocked(activeGroup) : false
  const canSend = !!activeGroup && !locked && !loading && !loadFailed

  useEffect(() => {
    setMention(null)
    followBottom.current = true
    setAwayFromBottom(false)
  }, [activeGroupId])

  const tailId = messages.at(-1)?.id
  useEffect(() => {
    if (followBottom.current && scrollRef.current) {
      scrollRef.current.scrollTop = scrollRef.current.scrollHeight
    }
  }, [activeGroupId, tailId, live?.content, live?.trace.length, passes.length])

  useEffect(() => {
    const el = inputRef.current
    if (el) {
      el.style.height = '0px'
      el.style.height = `${Math.min(el.scrollHeight, 180)}px`
    }
  }, [input, activeGroupId])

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
    if (!mention || !activeGroupId) return
    const caret = mention.start + 1 + mention.query.length
    const before = input.slice(0, mention.start)
    const next = `${before}@${name} ${input.slice(caret)}`
    setInput(activeGroupId, next)
    setMention(null)
    const pos = before.length + name.length + 2
    requestAnimationFrame(() => {
      const el = inputRef.current
      if (!el) return
      el.focus()
      el.setSelectionRange(pos, pos)
    })
  }

  const handleSend = () => {
    if (!activeGroup || !canSend || !input.trim()) return
    setMention(null)
    followBottom.current = true
    setAwayFromBottom(false)
    void sendMessage(activeGroup, input)
  }

  const onComposerKeyDown = (e: KeyboardEvent<HTMLTextAreaElement>) => {
    if (e.nativeEvent.isComposing || e.keyCode === 229) return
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
    if (e.key === 'Enter' && !e.shiftKey) {
      e.preventDefault()
      handleSend()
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

  const scrollToBottom = () => {
    const el = scrollRef.current
    if (el) el.scrollTop = el.scrollHeight
    followBottom.current = true
    setAwayFromBottom(false)
  }

  const projectName = activeGroup?.projectId
    ? projectById.get(activeGroup.projectId)?.name ?? activeGroup.projectId
    : null
  const targetProjectName = projectTarget
    ? projectById.get(projectTarget)?.name ?? projectTarget
    : null

  return (
    <div className="sl-group">
      <header className="sl-group__header" data-tauri-drag-region>
        <div className="sl-group__head-left">
          {narrow && (
            <button
              ref={menuRef}
              type="button"
              className={`sl-chat__icon sl-chat__menubtn${sidebarOpen ? ' is-hidden' : ''}`}
              title="展开会话列表"
              aria-label="展开会话列表"
              aria-expanded={sidebarOpen}
              aria-controls="rukksh-history"
              onClick={onOpenSidebar}
            >
              <PanelLeftOpen size={19} />
            </button>
          )}
          {activeGroup ? (
            <div className="sl-group__identity">
              <GroupAvatar members={activeGroup.members} size="sm" direction="front" />
              <div className="sl-group__title-wrap">
                <div className="sl-group__title-row">
                  <h2 className="sl-group__title">{activeGroup.title || '未命名群聊'}</h2>
                  {busy && <span className="sl-chat__running" aria-hidden="true" />}
                  {activeGroup.memoryOff && <span className="sl-group__tag">临时</span>}
                  {projectName && !activeGroup.memoryOff && (
                    <span className="sl-group__tag">共享项目记忆：{projectName}</span>
                  )}
                  {activeGroup.compacted && (
                    <span className="sl-group__tag is-accent">上下文已压缩</span>
                  )}
                </div>
                <p className="sl-group__subtitle">
                  {busy ? '成员讨论中…' : `${activeGroup.members.length} 位成员`}
                </p>
              </div>
            </div>
          ) : (
            <div className="sl-group__identity">
              <GroupAvatar members={[]} size="sm" />
              <div className="sl-group__title-wrap">
                <h2 className="sl-group__title">
                  {targetProjectName ? `${targetProjectName} · 群聊` : '群聊'}
                </h2>
              </div>
            </div>
          )}
        </div>

        <div className="sl-group__head-tools">
          {activeGroup && (
            <>
              <Select
                label="发言调度策略"
                size="xs"
                align="end"
                menuMinWidth={240}
                className="sl-group__select-wrap"
                disabled={locked}
                value={activeGroup.routingMode}
                onChange={value => void updateRouting(activeGroup, value as GroupRoutingMode)}
                options={GROUP_ROUTING_OPTIONS.map(opt => ({
                  value: opt.value,
                  label: opt.label,
                  description: opt.hint,
                }))}
              />
              <button
                type="button"
                className="sl-group__toolbtn"
                disabled={locked}
                onClick={() => void compact(activeGroup)}
                title="整理早期消息，保留聊天记录"
              >
                {compacting ? '压缩中…' : '压缩上下文'}
              </button>
              <button
                type="button"
                className="sl-group__toolbtn"
                disabled={locked || !peers.length}
                onClick={() => onOpenEditGroup(activeGroup)}
              >
                <SlidersHorizontal size={13} aria-hidden="true" />
                <span>群设置</span>
              </button>
            </>
          )}
          <RukkshAppearanceButton />
        </div>
      </header>

      {activeGroup && activeGroup.members.length > 0 && (
        <div className="sl-group__members scrollbar-hide" aria-label="群成员快捷点名">
          {activeGroup.members.map(m => (
            <button
              key={m.id}
              type="button"
              title={`点名 @${m.name}`}
              disabled={!activeGroupId}
              onClick={() => {
                if (!activeGroupId) return
                setInput(activeGroupId, prev => `${prev}${prev && !prev.endsWith(' ') ? ' ' : ''}@${m.name} `)
                inputRef.current?.focus()
              }}
              className="sl-group__member-chip"
            >
              <LiveAgentAvatar agentId={m.id} avatar={m.avatar} size={20} scope={scope}
                activity={live?.peerId === m.id ? activity : 'idle'} />
              <span>{m.name}</span>
              {m.role && <small>· {m.role}</small>}
            </button>
          ))}
        </div>
      )}

      {activeGroup?.memoryOff && (
        <div className="sl-group__banner" role="status">
          临时群聊 · 不使用记忆与经验，保留消息与工具记录。
        </div>
      )}
      {connErr && (
        <div className="sl-group__banner" role="status">
          暂时连接不上服务，请检查后端是否已启动。
        </div>
      )}

      <div className="sl-group__body">
        <div
          ref={scrollRef}
          className="sl-group__scroll scrollbar-slim"
          onScroll={() => {
            const el = scrollRef.current
            if (!el) return
            const away = el.scrollHeight - el.scrollTop - el.clientHeight > 100
            followBottom.current = !away
            setAwayFromBottom(away)
          }}
          aria-busy={loading}
        >
          {metaState === 'error' && !activeGroup ? (
            <div className="sl-group__empty">
              <p>群聊列表读取失败</p>
              <button type="button" className="sl-group__cta" onClick={() => void loadMeta()}>
                点击重试
              </button>
            </div>
          ) : metaState === 'loading' && !activeGroup ? (
            <div className="sl-chat__loading" role="status">
              <span className="sl-chat__thinking"><i /><i /><i /></span>
              正在读取群聊…
            </div>
          ) : !activeGroup ? (
            <div className="sl-group__empty">
              <p>
                {projectTarget
                  ? `「${targetProjectName}」暂无群聊，请为本项目选择成员。`
                  : activeGroupId
                    ? '找不到指定的群聊，请从左侧重新选择或新建。'
                    : '从左侧选择一个群聊，或点击左上角加号新建群聊。'}
              </p>
              <button
                type="button"
                className="sl-group__cta"
                disabled={!peers.length}
                onClick={() => onOpenCreateGroup(projectTarget ?? '')}
              >
                {projectTarget ? '创建项目群聊' : '创建群聊'}
              </button>
            </div>
          ) : loadFailed ? (
            <div className="sl-group__empty">
              <p>历史加载失败</p>
              <button type="button" className="sl-group__cta" onClick={() => void loadMessages(activeGroup.id)}>
                点击重试
              </button>
            </div>
          ) : loading && messages.length === 0 ? (
            <div className="sl-chat__loading" role="status">
              <span className="sl-chat__thinking"><i /><i /><i /></span>
              正在读取群聊…
            </div>
          ) : messages.length === 0 && !live ? (
            <div className="sl-group__empty">
              <p>
                在下方直接提问，或输入 <code>@成员名</code> 点名特定智能体。
              </p>
              {!activeGroup.memoryOff && <small>绑定项目后成员可以使用共享项目记忆。</small>}
            </div>
          ) : (
            <div className="sl-group__thread" role="log" aria-label="群聊消息">
              {hasOlder && (
                <div className="sl-group__older">
                  <button
                    type="button"
                    disabled={locked || loading}
                    onClick={() => void loadMessages(activeGroup.id, messages[0].id)}
                  >
                    加载更早的消息
                  </button>
                </div>
              )}

              {messages.map(msg => {
                if (msg.role === 'event') {
                  return (
                    <div key={msg.id} className="sl-group__event">
                      {msg.content}
                    </div>
                  )
                }
                const isUser = msg.role === 'user'
                const peer = msg.peerId ? peerById.get(msg.peerId) : undefined
                const progress = msg.kind === 'progress'
                const trace = msg.trace?.filter(step => step.name !== 'speak')
                const hasTrace = Boolean(trace?.length || msg.reasoning)
                const traceOpen = expandedTrace.has(msg.id)
                return (
                  <article
                    key={msg.id}
                    className={`sl-group__msg${isUser ? ' is-user' : ''}`}
                    aria-label={isUser ? '你的消息' : `${msg.peerName ?? '成员'} 的发言`}
                  >
                    {!isUser && (
                      <div className="sl-group__msg-avatar">
                        <PeerAvatar agentId={msg.peerId} name={msg.peerName ?? '成员'} avatar={peer?.avatar ?? null} size="h-8 w-8" />
                      </div>
                    )}
                    <div className="sl-group__msg-col">
                      <div className="sl-group__msg-meta">
                        {!isUser && <span className="sl-group__msg-name">{msg.peerName ?? '成员'}</span>}
                        {!isUser && peer?.role && <span className="sl-group__msg-role">{peer.role}</span>}
                        <span>{fmtTime(msg.createdAt)}</span>
                        {isUser && !locked && !loading && msg.sessionId === activeGroup.id && (
                          <button
                            type="button"
                            className="sl-group__msg-action"
                            onClick={() => void rewind(activeGroup, msg)}
                          >
                            回退重发
                          </button>
                        )}
                        {!isUser && !progress && (
                          <button
                            type="button"
                            className="sl-group__msg-action"
                            onClick={() => void inspectContext(activeGroup.id, msg)}
                          >
                            上下文
                          </button>
                        )}
                      </div>

                      {!isUser && hasTrace && (
                        <div className="sl-group__trace">
                          <button
                            type="button"
                            className="sl-group__trace-toggle"
                            aria-expanded={traceOpen}
                            onClick={() => toggleTrace(msg.id)}
                          >
                            <AppIcon
                              name="chevron-right"
                              size={13}
                              className={`sl-group__trace-chevron${traceOpen ? ' is-open' : ''}`}
                            />
                            <span>
                              思考与工具过程
                              {trace ? `（${trace.length} 段）` : ''}
                            </span>
                          </button>
                          {traceOpen && (
                            <div className="sl-group__trace-body">
                              {trace && trace.length > 0 ? (
                                trace.map((seg, i) =>
                                  seg.type === 'tool' ? (
                                    <div key={i} className="sl-group__trace-tool">
                                      工具调用：{seg.name}({seg.args})
                                    </div>
                                  ) : (
                                    <pre key={i} className="sl-group__trace-text scrollbar-slim">
                                      {seg.text}
                                    </pre>
                                  ),
                                )
                              ) : (
                                <pre className="sl-group__trace-text scrollbar-slim">{msg.reasoning}</pre>
                              )}
                            </div>
                          )}
                        </div>
                      )}

                      <div className={isUser ? 'sl-chat__bubble sl-group__bubble' : 'sl-chat__answer sl-group__answer'}>
                        {progress ? (
                          <div className="sl-chat__update" aria-label="进展">{msg.content}</div>
                        ) : isUser ? (
                          <div className="sl-group__user-text">{msg.content}</div>
                        ) : (
                          <ChatMarkdown content={msg.content} />
                        )}
                      </div>
                    </div>
                  </article>
                )
              })}

              {live && (
                <article className="sl-group__msg">
                  <div className="sl-group__msg-avatar">
                    <LiveAgentAvatar agentId={live.peerId} avatar={live.avatar || peerById.get(live.peerId)?.avatar}
                      size={32} scope={scope} activity={activity} animateIdle={!occluded} />
                  </div>
                  <div className="sl-group__msg-col">
                    <div className="sl-group__msg-meta">
                      <span className="sl-group__msg-name">{live.peerName}</span>
                      {live.role && <span className="sl-group__msg-role">{live.role}</span>}
                      <span className="sl-group__live-status">正在回应…</span>
                    </div>
                    {live.trace.length > 0 && (
                      <div className="sl-group__trace sl-group__trace--live">
                        {live.trace.map((seg, i) =>
                          seg.type === 'tool' ? (
                            <div key={i} className="sl-group__trace-tool">
                              正在调用工具：{seg.name}
                            </div>
                          ) : (
                            <div key={i} className="sl-group__trace-preview">
                              {seg.text}
                            </div>
                          ),
                        )}
                      </div>
                    )}
                    <div className="sl-chat__answer sl-group__answer is-live">
                      {live.content ? (
                        <ChatMarkdown content={live.content} />
                      ) : (
                        <span className="sl-chat__thinking" aria-label="思考中">
                          <i /><i /><i />
                        </span>
                      )}
                    </div>
                  </div>
                </article>
              )}

              {passes.length > 0 && (
                <div className="sl-group__event">
                  {passes.join('、')} 选择静默让过（[PASS]）
                </div>
              )}
            </div>
          )}
        </div>

        {awayFromBottom && activeGroup && messages.length > 0 && (
          <button
            type="button"
            className="sl-chat__jump"
            aria-label="回到最新消息"
            onClick={scrollToBottom}
          >
            <ArrowDown size={16} />
            <span>最新消息</span>
          </button>
        )}

        <div className="sl-chat__composearea">
          <div className="sl-group__composer-wrap">
            {mention && mentionCandidates.length > 0 && (
              <div className="sl-group__mention-menu scrollbar-slim" role="listbox" aria-label="点名成员">
                {mentionCandidates.map((m, i) => (
                  <button
                    key={m.id}
                    type="button"
                    role="option"
                    aria-selected={i === Math.min(mention.index, mentionCandidates.length - 1)}
                    onClick={() => applyMention(m.name)}
                    className={`sl-group__mention-item${
                      i === Math.min(mention.index, mentionCandidates.length - 1) ? ' is-active' : ''
                    }`}
                  >
                    <PeerAvatar agentId={m.id} name={m.name} avatar={m.avatar} size="h-5 w-5" textClass="text-[10px]" bordered={false} />
                    <span className="sl-group__mention-name">{m.name}</span>
                    {m.role && <span className="sl-group__mention-role">{m.role}</span>}
                  </button>
                ))}
              </div>
            )}

            <form
              className={`sl-chat__composer${busy ? ' is-busy' : ''}`}
              onSubmit={e => {
                e.preventDefault()
                handleSend()
              }}
            >
              <textarea
                ref={inputRef}
                rows={1}
                disabled={!activeGroup}
                aria-label="群聊消息"
                value={input}
                onChange={e => {
                  if (!activeGroupId) return
                  setInput(activeGroupId, e.target.value)
                  syncMention(e.target.value, e.target.selectionStart ?? e.target.value.length)
                }}
                onKeyDown={onComposerKeyDown}
                placeholder="输入群聊消息，输入 @ 可点名成员；Enter 发送，Shift+Enter 换行"
              />
              <div className="sl-chat__composerbar">
                <div className="sl-chat__compose-left">
                  {activeGroup && (
                    <button
                      type="button"
                      className="sl-group__at-btn"
                      disabled={!activeGroup.members.length}
                      title="点名群成员"
                      onClick={() => {
                        if (!activeGroupId) return
                        const next = `${input}${input && !/\s$/.test(input) ? ' ' : ''}@`
                        setInput(activeGroupId, next)
                        syncMention(next, next.length)
                        requestAnimationFrame(() => {
                          inputRef.current?.focus()
                          inputRef.current?.setSelectionRange(next.length, next.length)
                        })
                      }}
                    >
                      @ 点名
                    </button>
                  )}
                </div>
                <div className="sl-chat__compose-right">
                  {busy && activeGroup ? (
                    <button
                      type="button"
                      className="sl-group__stop-btn"
                      disabled={stopping}
                      onClick={() => void stop(activeGroup.id)}
                    >
                      <AppIcon name="stop" size={12} />
                      <span>停止</span>
                    </button>
                  ) : (
                    <button
                      type="submit"
                      className="sl-group__send-btn"
                      disabled={!input.trim() || !canSend}
                    >
                      <span>发送</span>
                      <AppIcon name="arrow-up" size={14} />
                    </button>
                  )}
                </div>
              </div>
            </form>
          </div>
        </div>
      </div>

      {!occluded && contextModal && activeGroupId && (
        <ContextInspectorDialog
          title={contextModal.title}
          text={contextModal.text}
          onClose={() => setContextModal(activeGroupId, null)}
        />
      )}
    </div>
  )
}
