/** The everyday Rukksh surface. Existing specialist tools live in Dashboard. */
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type MouseEvent as ReactMouseEvent, type ReactNode, type SetStateAction } from 'react'
import { createPortal, flushSync } from 'react-dom'
import { ArrowDown, Check, ChevronDown, CircleStop, Copy, Folder, FolderOpen, History, MessageSquare, PanelLeftOpen, Paperclip, PenLine, Plus, Search, Trash2, X } from 'lucide-react'
import { ApiError, archiveSession, bindSessionProject, branchSession, clearSessions, deleteSession, pinSession, renameSession, rewindSession, getChatAttachment, requestJson, createSession, getSettings, listMaPeers, listProjects, listSessions, sessionMessages, sessionPreviews, updateSessionConfig, type MaPeer, type Project, type ReasoningEffort, type SessionItem, type SessionMessage, type SettingsView } from '../../api/client'
import type { GroupView } from '../../api/groups'
import { CORE_AGENT_ID, isCodingAgent, sortAgentPeers } from '../../api/agentRuntime'
import { routeFromHash } from '../../shell/routes'
import { AppIcon } from '../../components/AppIcon'
import AgentMessageReceipt from '../../components/AgentMessageReceipt'
import ChatMarkdown from '../../components/ChatMarkdown'
import UserQuestionCard from '../../components/UserQuestionCard'
import { RukkshAppearanceButton } from '../../components/RukkshAppearance'
import { useRememberedState } from '../../components/windowState'
import { chatAttachmentAccept, chatAttachmentFormats, chatAttachmentInfo, chatAttachmentMaxFiles, chatAttachmentSelectionError } from '../../components/chatAttachments'
import { registerChatOpener } from '../../components/chatOpener'
import { subscribeSessionEvents } from '../../components/sessionEvents'
import { AGENT_MESSAGE_SENT, backfillSettledReply, isBackgroundReply, mergeAgentMessageReceipts, mergeLiveChat, positionStopNotices } from '../../components/settledChat'
import { questionTurn } from '../../components/userQuestion'
import { attachLive, clearLive, getLive, setActiveChatSession, startChat, steerActiveChat, stopChat, useLiveChat, type ChatMsg, type LiveChat } from '../../components/chatLive'
import LiveAgentAvatar, { type AvatarActivity } from '../../components/LiveAgentAvatar'
import { chatScope } from '../../components/agentExpressions'
import { useSiteSettings } from '../../site/siteStore'
import { CodingSurface as HomeCoding } from '../Coding'
import { useChatCoding } from './useChatCoding'
import ChatChangeCard from './ChatChangeCard'
import { codingStatus } from '../coding/state'
import ProjectNotice from './ProjectNotice'
import { useProjectNotices } from './useProjectNotices'
import AgentActivityDialog from './AgentActivityDialog'
import ProjectAgentDialog from './ProjectAgentDialog'
import ConversationHistoryDialog from './ConversationHistoryDialog'
import { DASHBOARD_HOME_HREF } from '../dashboard/dashboardTabs'
import AgentSidebar, { type AgentPreview } from './AgentSidebar'
import ChatAttachmentPreviews, { AttachmentLabel } from './ChatAttachmentPreviews'
import ComposerActivity from './ComposerActivity'
import ComposerControls from './ComposerControls'
import ReplyProgress, { ActionGroups } from './ReplyProgress'
import { actionTimeline } from './actionGroups'
import ComposerEmojiPicker from './ComposerEmojiPicker'
import ComposerContext from './ComposerContext'
import ComposerModelPicker from './ComposerModelPicker'
import HomeSearch from './HomeSearch'
import { interactionTime } from './homeSearchModel'
import HomeCreateDialog from './HomeCreateDialog'
import HomeCreateProjectDialog from './HomeCreateProjectDialog'
import HomeRenameSessionDialog from './HomeRenameSessionDialog'
import { readSidebarView, writeSidebarView, type SidebarView } from './sidebarView'
import ConfirmDialog from './ConfirmDialog'
import { useChatConfirmation } from './useChatConfirmation'
import GroupChatPane from './GroupChatPane'
import GroupConfigModal from './GroupConfigModal'
import { useGroupChats } from './useGroupChats'
import { useDictation } from './useDictation'
import { useWelcomeSlogan } from './useWelcomeSlogan'
import './agent.css'

type CodingTarget = { agentId: string; chatSessionId?: string; projectId?: string; params: URLSearchParams }

function homeCodingTarget(hash: string): CodingTarget | null {
  if (routeFromHash(hash) !== '/') return null
  const params = new URLSearchParams(hash.split('?')[1])
  const id = params.get('codingRun'), agentId = params.get('agent')
  if (!id || !agentId || !params.get('project')) return null
  params.set('run', id)
  return { agentId, params }
}

const LAST_SESSION_KEY = 'rukksh.agent.lastSession'
const LAST_GROUP_KEY = 'rukksh.agent.lastGroup'

function readHomeTarget(hash: string): { groupId: string | null; groupProject: string | null } {
  const query = routeFromHash(hash) === '/' ? hash.split('?', 2)[1] : undefined
  const params = new URLSearchParams(query)
  return {
    groupId: params.get('group') || null,
    groupProject: params.get('groupProject') || null,
  }
}

function clearHomeHashQuery() {
  if (routeFromHash(window.location.hash) !== '/' || !window.location.hash.includes('?')) return
  const params = new URLSearchParams(window.location.hash.split('?', 2)[1] ?? '')
  if (!params.has('group') && !params.has('groupProject')) return
  try {
    window.history.replaceState(window.history.state, '', '#/')
  } catch {
    /* ignore restricted History API */
  }
}
type ComposerDrafts = Record<string, string>
type AttachmentDrafts = Record<string, File[]>
const NO_FILES: File[] = []
const sessionDraftKey = (id: string) => `session:${id}`
const newDraftKey = (agentId: string | null) => `new:${agentId ?? CORE_AGENT_ID}`

function writeComposerDraft(drafts: ComposerDrafts, key: string, value: string): ComposerDrafts {
  if ((drafts[key] ?? '') === value) return drafts
  const next = { ...drafts }
  if (value) next[key] = value
  else delete next[key]
  return next
}

function writeAttachmentDraft(drafts: AttachmentDrafts, key: string, files: File[]): AttachmentDrafts {
  if (drafts[key] === files || (!drafts[key] && !files.length)) return drafts
  const next = { ...drafts }
  if (files.length) next[key] = files
  else delete next[key]
  return next
}

type ViewMsg = ChatMsg & { at?: string | null }
type ComposerPreference = { modelId: string; effort?: ReasoningEffort }
function toViewMsg(row: SessionMessage, index: number, rows: SessionMessage[]): ViewMsg {
  const previous = rows[index - 1]
  const estimatedMs = row.role === 'assistant' && !row.kind && previous?.role === 'user' && !previous.kind
    && row.createdAt && previous.createdAt && row.trace?.at(-1)?.progressMs == null
    ? Date.parse(row.createdAt) - Date.parse(previous.createdAt) : undefined
  return { id: row.id, agentId: row.agentId, role: row.role === 'user' ? 'user' : 'assistant', content: row.content,
    estimatedMs: estimatedMs != null && estimatedMs > 0 ? estimatedMs : undefined,
    attachments: row.attachments, stopped: row.stopped,
    reasoning: row.reasoning ?? undefined, trace: row.trace ?? undefined, kind: row.kind ?? undefined,
    subagent: row.subagent ?? undefined, at: row.createdAt }
}
function newestFirst(a: SessionItem, b: SessionItem) { return interactionTime(b) - interactionTime(a) }
function dayBucket(time: number): string {
  if (!time) return '更早'
  const now = new Date()
  const today = new Date(now.getFullYear(), now.getMonth(), now.getDate())
  const yesterday = new Date(today); yesterday.setDate(today.getDate() - 1)
  return time >= today.getTime() ? '今天' : time >= yesterday.getTime() ? '昨天' : '更早'
}
function sessionTitle(session: SessionItem): string { return session.title?.trim() || '新对话' }
function agentOf(session: SessionItem): string | null { return !session.agentId || session.agentId === CORE_AGENT_ID ? null : session.agentId }
function previewSnippet(value?: string | null): string | undefined {
  return value?.replace(/\s+/g, ' ').trim().slice(0, 220) || undefined
}

/** 手机端点气泡进全屏阅读时，气泡内的链接、按钮、表单控件与正在进行的文本选择保持原行为。 */
function canExpandBubble(event: ReactMouseEvent<HTMLElement>): boolean {
  const selection = window.getSelection()
  /* 只让行「在这只气泡里」的选择：别处的残留选区不该把点按吞掉 */
  if (selection && !selection.isCollapsed && selection.anchorNode && event.currentTarget.contains(selection.anchorNode)) return false
  const target = event.target
  return !(target instanceof Element && target.closest(
    'a, button, input, textarea, select, summary, label, [contenteditable="true"], [role="button"]',
  ))
}

/** 全屏阅读层在历史栈里那一格的标记：手机返回手势先消费这一格，不会直接退出页面。 */
const READER_HISTORY_KEY = 'rukkshAgentReader'
export default function AgentHome({ connErr, occluded = false, userSlot, homeLocation, openDashboard }: {
  homeLocation: { hash: string }
  openDashboard: (href: string) => void
  connErr?: string | null
  occluded?: boolean
  userSlot?: (settings: SettingsView | null | undefined) => ReactNode
}) {
  const { slogan, randomize: randomizeSlogan } = useWelcomeSlogan()
  const [coding, setCoding] = useState<CodingTarget | null>(() => homeCodingTarget(homeLocation.hash))
  const [sessions, setSessions] = useState<SessionItem[]>([])
  const [peers, setPeers] = useState<MaPeer[]>([])
  const [projects, setProjects] = useState<Project[]>([])
  const [peersLoading, setPeersLoading] = useState(true)
  const [peersError, setPeersError] = useState(false)
  const [previews, setPreviews] = useState<Record<string, string>>({})
  const [selectedAgentId, setSelectedAgentId] = useRememberedState<string | null>('agent:home-selection', null)
  const [initialCoding] = useState(Boolean(coding))
  const [initialHashTarget] = useState(() => readHomeTarget(homeLocation.hash))
  const [activeMode, setActiveMode] = useState<'agent' | 'group'>(() => {
    if (initialHashTarget.groupId || initialHashTarget.groupProject) return 'group'
    if (!window.localStorage.getItem(LAST_SESSION_KEY) && window.localStorage.getItem(LAST_GROUP_KEY)) return 'group'
    return 'agent'
  })
  const [selectedGroupId, setSelectedGroupId] = useState<string | null>(() => {
    if (initialHashTarget.groupId) return initialHashTarget.groupId
    if (initialHashTarget.groupProject) return null
    if (!window.localStorage.getItem(LAST_SESSION_KEY)) return window.localStorage.getItem(LAST_GROUP_KEY)
    return null
  })
  const [projectGroupTarget, setProjectGroupTarget] = useState<string | null>(() => initialHashTarget.groupProject)
  const [explicitGroup, setExplicitGroup] = useState(Boolean(initialHashTarget.groupId || initialHashTarget.groupProject))
  const [lastHomeLocation, setLastHomeLocation] = useState(homeLocation)
  const [createAgentOpen, setCreateAgentOpen] = useState(false)
  const [createProjectOpen, setCreateProjectOpen] = useState(false)
  const [renamingSession, setRenamingSession] = useState<SessionItem | null>(null)
  const [busySessionIds, setBusySessionIds] = useState<Set<string>>(() => new Set())
  const [sidebarView, setSidebarView] = useState<SidebarView>(() => readSidebarView())
  const [waitingHeadReveal, setWaitingHeadReveal] = useState(false)
  const [groupModal, setGroupModal] = useState<null | { mode: 'create'; defaultProject: string } | { mode: 'edit'; group: GroupView }>(null)
  const [settings, setSettings] = useState<SettingsView | null>(null)
  const [settingsLoading, setSettingsLoading] = useState(true)
  const [settingsError, setSettingsError] = useState(false)
  const [modelId, setModelId] = useState('')
  const [reasoningEffort, setReasoningEffort] = useState<ReasoningEffort | undefined>(undefined)
  const [panelOpen, setPanelOpen] = useState(false)
  const [lookup, setLookup] = useState<{ key: string; query: string }>()
  const [original, setOriginal] = useState<{ id: string; message: number }>()
  const [newOptions, setNewOptions] = useRememberedState<Record<string, { project: string; advanced?: boolean; autoCompact?: boolean }>>('agent:new-options', {})
  // Switching the recipient of an unsent message should keep this draft and leave the other Agent's draft alone.
  const [draftSlot, setDraftSlot] = useRememberedState<string | null>('agent:active-draft-slot', null)
  const optionsKey = draftSlot ?? newDraftKey(selectedAgentId)
  const { project = '', advanced: draftAdvanced = false, autoCompact: draftAutoCompact = true } = newOptions[optionsKey] ?? {}
  const [savingMode, setSavingMode] = useState<{ id: string; showCot?: boolean; autoCompact?: boolean } | null>(null)
  const [evidence, setEvidence] = useState<{ session: string; message: number; sections: string[] } | null>(null)
  const [sessionId, setSessionId] = useState<string | null>(null)
  const [msgs, setMsgs] = useState<ViewMsg[]>([])
  const [loading, setLoading] = useState(false)
  const [creating, setCreating] = useState(false)
  const [drafts, setDrafts] = useRememberedState<ComposerDrafts>('agent:composer-drafts', {})
  const [attachmentDrafts, setAttachmentDrafts] = useState<AttachmentDrafts>({})
  const draftKey = sessionId ? sessionDraftKey(sessionId) : optionsKey
  const text = drafts[draftKey] ?? ''
  const files = attachmentDrafts[draftKey] ?? NO_FILES
  const setText = useCallback((action: SetStateAction<string>) => {
    setDrafts(current => {
      const value = typeof action === 'function' ? action(current[draftKey] ?? '') : action
      return writeComposerDraft(current, draftKey, value)
    })
  }, [draftKey, setDrafts])
  const [query, setQuery] = useState('')
  const [historyOpen, setHistoryOpen] = useState(false)
  const [clearConfirm, setClearConfirm] = useState<{ agentId: string | null; agentName: string; clearableCount: number; runningCount: number } | null>(null)
  const [clearingHistory, setClearingHistory] = useState(false)
  const [searchOpen, setSearchOpen] = useState(false)
  /** 手机端点开的气泡：全屏阅读层的数据（null=未打开）；桌面布局不启用。 */
  const [reader, setReader] = useState<{ message: ViewMsg; index: number } | null>(null)
  const readerRef = useRef<HTMLElement>(null)
  const readerCloseRef = useRef<HTMLButtonElement>(null)
  const readerTriggerRef = useRef<HTMLElement | null>(null)
  /** 历史栈顶是不是阅读层压入的那一格（用于区分主动关闭与手机返回手势）。 */
  const readerHistoryActive = useRef(false)
  /** 收起全屏阅读层：有历史格就后退一格把页面交还给对话，没有则只关层。 */
  const closeReader = useCallback(() => {
    if (readerHistoryActive.current) {
      readerHistoryActive.current = false
      window.history.back()
    }
    setReader(null)
  }, [])
  const [sessionsError, setSessionsError] = useState(false)
  const [messageError, setMessageError] = useState(false)
  const [toast, setToast] = useState<string | null>(null)
  const [toastAction, setToastAction] = useState<{ forToast: string; label: string; onClick: () => void } | null>(null)
  const activeToastAction = toast && toastAction?.forToast === toast ? toastAction : null
  const notifyWithAction = useCallback((message: string, action: { label: string; onClick: () => void }) => {
    setToast(message)
    setToastAction({ forToast: message, ...action })
  }, [])
  const [confirmAction, actionDialog] = useChatConfirmation(JSON.stringify([
    occluded, activeMode, selectedGroupId, projectGroupTarget, sessionId, selectedAgentId,
  ]))
  const groupChats = useGroupChats({
    confirmAction,
    selectedGroupId,
    projectTarget: projectGroupTarget,
    enabled: activeMode === 'group',
    onNotify: setToast,
  })
  const [copied, setCopied] = useState<number | null>(null)
  const [narrow, setNarrow] = useState(() => window.matchMedia('(max-width: 760px)').matches)
  const [drawerOpen, setDrawerOpen] = useState(false)
  const sidebarOpen = !narrow || drawerOpen
  const [awayFromBottom, setAwayFromBottom] = useState(false)
  const live = useLiveChat(sessionId)
  const busy = live?.running ?? false
  const uploadingAttachments = busy && !!live?.userAttachments?.length && live.userMessageId == null
  const currentRef = useRef<string | null>(null)
  const selectedAgentRef = useRef(selectedAgentId)
  const sessionsRef = useRef<SessionItem[]>([])
  const requests = useRef({ sessions: 0, history: 0 })
  const settledRef = useRef<LiveChat | null>(null)
  const creatingRef = useRef(false)
  const followBottom = useRef(true)
  const scrollRef = useRef<HTMLDivElement>(null)
  const mainRef = useRef<HTMLElement>(null)
  const sideRef = useRef<HTMLElement>(null)
  const menuRef = useRef<HTMLButtonElement>(null)
  const taRef = useRef<HTMLTextAreaElement>(null)
  const copyTimer = useRef<number | undefined>(undefined)
  const historyRef = useRef<HTMLDivElement>(null)
  const historyButtonRef = useRef<HTMLButtonElement>(null)
  const clearHistoryButtonRef = useRef<HTMLButtonElement>(null)
  const composerPreferences = useRef(new Map<string, ComposerPreference>())
  const optionsKeyRef = useRef(optionsKey)
  const preferenceRef = useRef<ComposerPreference>({ modelId: '' })
  useLayoutEffect(() => {
    optionsKeyRef.current = optionsKey
    preferenceRef.current = { modelId, effort: reasoningEffort }
  }, [modelId, reasoningEffort, optionsKey])
  const fileRef = useRef<HTMLInputElement>(null)
  const dictationOwner = useRef<string | null>(null)
  const dictation = useDictation({
    onText: transcript => {
      const owner = currentRef.current ?? `new:${selectedAgentRef.current ?? CORE_AGENT_ID}`
      if (dictationOwner.current !== owner) return
      setText(previous => `${previous}${previous && !/\s$/.test(previous) ? ' ' : ''}${transcript}`)
    },
    onError: setToast,
  })
  useEffect(() => {
    if (document.activeElement === document.body) mainRef.current?.focus({ preventScroll: true })
    const pending = requests.current
    return () => {
      pending.history++
      pending.sessions++
    }
  }, [])
  const toggleDictation = () => {
    if (!dictation.listening) dictationOwner.current = currentRef.current ?? `new:${selectedAgentRef.current ?? CORE_AGENT_ID}`
    dictation.toggle()
  }
  const stopDictation = dictation.stop
  useEffect(() => { stopDictation() }, [sessionId, selectedAgentId, stopDictation])

  const rememberPreferences = useCallback(() => {
    composerPreferences.current.set(currentRef.current ?? optionsKeyRef.current, preferenceRef.current)
  }, [])
  const restorePreferences = useCallback((key: string, fallbackModelId = '') => {
    const preference = composerPreferences.current.get(key) ?? { modelId: fallbackModelId }
    preferenceRef.current = preference
    setModelId(preference.modelId); setReasoningEffort(preference.effort)
  }, [])
  const reloadSettings = useCallback(() => {
    void getSettings().then(value => { setSettings(value); setSettingsError(false) })
      .catch(() => setSettingsError(true)).finally(() => setSettingsLoading(false))
  }, [])
  useEffect(reloadSettings, [reloadSettings])

  const selectIdentity = useCallback((id: string | null, slot: string | null = null) => {
    setDraftSlot(slot)
    selectedAgentRef.current = id
    setSelectedAgentId(id)
  }, [setSelectedAgentId, setDraftSlot])
  const peersVersion = useRef(0)
  const reloadPeers = useCallback((quiet = false) => {
    const version = ++peersVersion.current
    void listMaPeers().then(list => {
      if (version === peersVersion.current) { setPeers(sortAgentPeers(list)); setPeersError(false) }
    }).catch(() => {
      if (!quiet && version === peersVersion.current) setPeersError(true)
    }).finally(() => { if (version === peersVersion.current) setPeersLoading(false) })
  }, [])
  useEffect(() => reloadPeers(), [reloadPeers])
  useEffect(() => {
    void listProjects().then(setProjects).catch(() => { /* Projects remain optional in chat views. */ })
  }, [])

  // Quietly refresh peers, projects and models after returning from the Dashboard window.
  const wasOccludedRef = useRef(occluded)
  useEffect(() => {
    const wasOccluded = wasOccludedRef.current
    wasOccludedRef.current = occluded
    if (!wasOccluded || occluded) return
    let active = true
    reloadPeers(true)
    void listProjects().then(list => {
      if (!active) return
      setProjects(list)
      // Draft conversations have no server-side session to detach during project deletion.
      const ids = new Set(list.map(item => item.id))
      setNewOptions(previous => {
        const stale = Object.entries(previous).filter(([, option]) => option.project && !ids.has(option.project))
        if (!stale.length) return previous
        const next = { ...previous }
        for (const [key, option] of stale) next[key] = { ...option, project: '' }
        return next
      })
    }).catch(() => { /* Keep existing projects when offline. */ })
    void getSettings().then(value => {
      if (active) { setSettings(value); setSettingsError(false) }
    }).catch(() => { /* Keep existing settings when offline. */ })
    return () => { active = false }
  }, [occluded, reloadPeers, setNewOptions])

  // Apply a new home target before revealing the chat, including repeated visits to the same project.
  if (homeLocation !== lastHomeLocation) {
    setLastHomeLocation(homeLocation)
    const target = homeCodingTarget(homeLocation.hash)
    setCoding(target && coding?.agentId === target.agentId && coding.params.get('run') === target.params.get('run')
      ? { ...coding, params: target.params } : target)
    const { groupId, groupProject } = readHomeTarget(homeLocation.hash)
    if (groupId || groupProject) {
      setExplicitGroup(true)
      setActiveMode('group')
      setSelectedGroupId(groupId)
      setProjectGroupTarget(groupProject)
      setHistoryOpen(false)
      setPanelOpen(false)
    }
  }

  const { metaState, groups: sidebarGroups, loadMeta: reloadGroups, isGroupStreaming } = groupChats
  const missingGroup = metaState === 'ready' && selectedGroupId && !sidebarGroups.some(g => g.id === selectedGroupId)
  if (homeLocation === lastHomeLocation && activeMode === 'group' && !projectGroupTarget && !explicitGroup && missingGroup) {
    setSelectedGroupId(null)
    setActiveMode('agent')
  }
  useEffect(() => {
    if (metaState !== 'ready' || explicitGroup || projectGroupTarget) return
    const remembered = window.localStorage.getItem(LAST_GROUP_KEY)
    if (remembered && !sidebarGroups.some(g => g.id === remembered)) window.localStorage.removeItem(LAST_GROUP_KEY)
  }, [metaState, sidebarGroups, explicitGroup, projectGroupTarget])

  const reloadSessions = useCallback(() => {
    const version = ++requests.current.sessions
    void listSessions().then(list => {
      if (requests.current.sessions !== version) return
      sessionsRef.current = list; setSessions(list); setSessionsError(false)
    }).catch(() => { if (requests.current.sessions === version) setSessionsError(true) })
    void sessionPreviews().then(result => { if (requests.current.sessions === version) setPreviews(result) })
      .catch(() => { /* Older backends can still show a conversation title. */ })
  }, [])
  useEffect(reloadSessions, [reloadSessions])
  /* 手机系统返回（含全面屏手势）：消费阅读层压入的历史格，先收起全屏层。
     监听常驻组件生命周期；只有阅读层自己那格在栈顶时才处理，普通返回交给浏览器。 */
  useEffect(() => {
    const onPopState = () => {
      if (!readerHistoryActive.current) return
      readerHistoryActive.current = false
      setReader(null)
    }
    window.addEventListener('popstate', onPopState)
    return () => window.removeEventListener('popstate', onPopState)
  }, [])
  useEffect(() => {
    const media = window.matchMedia('(max-width: 760px)')
    const change = () => {
      setNarrow(media.matches)
      setDrawerOpen(false)
      /* 全屏阅读只服务手机布局：拉宽窗口时收起，避免阅读层悬挂在桌面布局上 */
      if (!media.matches) closeReader()
    }
    media.addEventListener('change', change)
    return () => media.removeEventListener('change', change)
  }, [closeReader])

  /* 阅读层打开期间：锁住背景滚动、Esc 收起、Tab 在层内循环，关闭后把焦点还给被点的那只气泡。 */
  useEffect(() => {
    if (!reader || occluded) return
    const trigger = readerTriggerRef.current
    const previousOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    const onKey = (event: KeyboardEvent) => {
      if (event.defaultPrevented || !(event.target instanceof Node) || !readerRef.current?.contains(event.target)) return
      if (event.key === 'Escape') {
        event.preventDefault()
        closeReader()
        return
      }
      if (event.key !== 'Tab') return
      const items = Array.from(readerRef.current?.querySelectorAll<HTMLElement>(
        'a[href], button:not(:disabled), input:not(:disabled), textarea:not(:disabled), select:not(:disabled), [tabindex]:not([tabindex="-1"])',
      ) ?? []).filter(element => element.offsetParent !== null)
      if (!items.length) return
      const first = items[0], last = items[items.length - 1]
      if (event.shiftKey && document.activeElement === first) {
        event.preventDefault(); last.focus()
      } else if (!event.shiftKey && document.activeElement === last) {
        event.preventDefault(); first.focus()
      }
    }
    document.addEventListener('keydown', onKey)
    const raf = requestAnimationFrame(() => readerCloseRef.current?.focus({ preventScroll: true }))
    return () => {
      cancelAnimationFrame(raf)
      document.removeEventListener('keydown', onKey)
      document.body.style.overflow = previousOverflow
      if (trigger?.isConnected) trigger.focus({ preventScroll: true })
    }
  }, [closeReader, reader, occluded])

  const closeSidebar = useCallback(() => {
    setDrawerOpen(false)
    if (window.matchMedia('(max-width: 760px)').matches) {
      requestAnimationFrame(() => menuRef.current?.focus({ preventScroll: true }))
    }
  }, [])

  const closeNarrowSidebar = useCallback(() => {
    if (!window.matchMedia('(max-width: 760px)').matches) return
    if (sideRef.current?.contains(document.activeElement)) closeSidebar()
    else setDrawerOpen(false)
  }, [closeSidebar])

  const openSession = useCallback((id: string) => {
    if (creatingRef.current) return
    setCoding(null)
    closeReader()
    rememberPreferences()
    setExplicitGroup(false)
    setActiveMode('agent')
    setProjectGroupTarget(null)
    window.localStorage.removeItem(LAST_GROUP_KEY)
    clearHomeHashQuery()
    setEvidence(null)
    setPanelOpen(false)
    const snapshot = getLive(id)
    const settled = snapshot && !snapshot.running ? snapshot : null
    if (settled) clearLive(id)
    const known = sessionsRef.current.find(session => session.id === id)
    if (known) selectIdentity(agentOf(known))
    restorePreferences(id, known?.modelId ?? '')
    setHistoryOpen(false)
    currentRef.current = id
    const version = ++requests.current.history
    setSessionId(id); setMsgs([]); setLoading(true); setMessageError(false)
    followBottom.current = true; setAwayFromBottom(false)
    window.localStorage.setItem(LAST_SESSION_KEY, id)
    closeNarrowSidebar()
    // Notifications and restoration can arrive before the session list. Resolve
    // the Agent before exposing the conversation as ready for another message.
    const identity = known ? Promise.resolve(known) : listSessions().then(list => {
      const found = list.find(session => session.id === id)
      if (!found) throw new Error('会话不存在')
      if (currentRef.current === id && requests.current.history === version) {
        sessionsRef.current = list; setSessions(list)
      }
      return found
    })
    void Promise.all([sessionMessages(id), identity]).then(([rows, session]) => {
      if (currentRef.current !== id || requests.current.history !== version) return
      selectIdentity(agentOf(session))
      restorePreferences(id, session.modelId ?? '')
      const history = rows.map(toViewMsg)
      setMsgs(settled?.error ? mergeLiveChat(history, settled) : history)
      if (settled?.error) setToast(`上次回复未完成：${settled.error}`)
      setSessions(list => list.map(s => s.id === id ? { ...s, unread: false } : s))
    }).catch(() => {
      if (currentRef.current !== id || requests.current.history !== version) return
      if (settled) { setMsgs(mergeLiveChat([], settled)); setToast('暂时无法加载完整历史，已保留最近的回复') }
      else setMessageError(true)
    }).finally(() => {
      if (currentRef.current === id && requests.current.history === version) setLoading(false)
    })
    if (!snapshot) void attachLive(id)
  }, [closeReader, closeNarrowSidebar, selectIdentity, rememberPreferences, restorePreferences])

  useEffect(() => {
    const session = sessions.find(item => item.id === sessionId)
    if (session) selectIdentity(agentOf(session))
  }, [sessions, sessionId, selectIdentity])

  useEffect(() => {
    const { groupId, groupProject } = initialHashTarget
    if (groupId || groupProject || initialCoding) return
    const last = window.localStorage.getItem(LAST_SESSION_KEY)
    if (last) openSession(last)
  }, [openSession, initialHashTarget, initialCoding])
  useEffect(() => {
    registerChatOpener(openSession)
    return () => registerChatOpener(null)
  }, [openSession])

  const newChat = useCallback(() => {
    if (creatingRef.current) return
    setCoding(null)
    closeReader()
    const active = currentRef.current ? sessionsRef.current.find(session => session.id === currentRef.current) : null
    if (currentRef.current && !active && !messageError) { setToast('正在读取 Agent 信息，请稍后再试'); return }
    rememberPreferences()
    setPanelOpen(false)
    setEvidence(null)
    setExplicitGroup(false)
    setActiveMode('agent')
    setProjectGroupTarget(null)
    window.localStorage.removeItem(LAST_GROUP_KEY)
    clearHomeHashQuery()
    selectIdentity(active ? agentOf(active) : selectedAgentRef.current)
    currentRef.current = null; requests.current.history++
    composerPreferences.current.set(`new:${selectedAgentRef.current ?? CORE_AGENT_ID}`, preferenceRef.current)
    randomizeSlogan()
    // An empty new chat starts with defaults.
    const nextKey = newDraftKey(selectedAgentRef.current)
    if (!drafts[nextKey] && !attachmentDrafts[nextKey]?.length) {
      setNewOptions(prev => ({ ...prev, [nextKey]: { project: '' } }))
    }
    setSessionId(null); setMsgs([]); setLoading(false); setMessageError(false)
    setHistoryOpen(false); setQuery('')
    followBottom.current = true; setAwayFromBottom(false)
    window.localStorage.removeItem(LAST_SESSION_KEY)
    setDrawerOpen(false)
    requestAnimationFrame(() => taRef.current?.focus())
  }, [closeReader, selectIdentity, rememberPreferences, randomizeSlogan, messageError, drafts, attachmentDrafts, setNewOptions])

  const startNewChatInProject = useCallback((projectId: string) => {
    if (creatingRef.current) return
    setCoding(null)
    closeReader()
    rememberPreferences()
    setPanelOpen(false)
    setEvidence(null)
    setExplicitGroup(false)
    setActiveMode('agent')
    setProjectGroupTarget(null)
    window.localStorage.removeItem(LAST_GROUP_KEY)
    clearHomeHashQuery()
    selectIdentity(null)
    currentRef.current = null; requests.current.history++
    const nextKey = newDraftKey(null)
    restorePreferences(nextKey)
    randomizeSlogan()
    setNewOptions(prev => ({
      ...prev,
      [nextKey]: {
        project: projectId,
        advanced: prev[nextKey]?.advanced,
        autoCompact: prev[nextKey]?.autoCompact,
      },
    }))
    setSessionId(null); setMsgs([]); setLoading(false); setMessageError(false)
    setHistoryOpen(false); setQuery('')
    followBottom.current = true; setAwayFromBottom(false)
    window.localStorage.removeItem(LAST_SESSION_KEY)
    setDrawerOpen(false)
    requestAnimationFrame(() => taRef.current?.focus())
  }, [closeReader, selectIdentity, rememberPreferences, restorePreferences, randomizeSlogan, setNewOptions])

  const handleChangeSidebarView = useCallback((next: SidebarView) => {
    const reducedMotion = typeof window !== 'undefined' && window.matchMedia?.('(prefers-reduced-motion: reduce)').matches
    setWaitingHeadReveal(sidebarView === 'agent-minimal' && next !== 'agent-minimal' && sidebarOpen && !narrow && !reducedMotion)
    setSidebarView(next)
    writeSidebarView(next)
    setHistoryOpen(false)
    if (next === 'project' && activeMode === 'group') {
      setExplicitGroup(false)
      setActiveMode('agent')
      setProjectGroupTarget(null)
      window.localStorage.removeItem(LAST_GROUP_KEY)
      clearHomeHashQuery()
    }
  }, [activeMode, narrow, sidebarOpen, sidebarView])

  useEffect(() => {
    if (!waitingHeadReveal) return
    const timer = window.setTimeout(() => setWaitingHeadReveal(false), 320)
    return () => window.clearTimeout(timer)
  }, [waitingHeadReveal])

  const selectAgent = useCallback((id: string | null) => {
    if (creatingRef.current) return
    setCoding(null)
    closeReader()
    const peer = peers.find(item => item.id === id)
    if (peer && isCodingAgent(peer)) { openDashboard('#/coding'); return }
    setExplicitGroup(false)
    setActiveMode('agent')
    setProjectGroupTarget(null)
    window.localStorage.removeItem(LAST_GROUP_KEY)
    clearHomeHashQuery()
    const recent = [...sessionsRef.current].filter(session => agentOf(session) === id)
      .sort(newestFirst)[0]
    if (recent) { openSession(recent.id); return }
    rememberPreferences()
    setPanelOpen(false)
    currentRef.current = null; requests.current.history++
    selectIdentity(id); setSessionId(null); setMsgs([]); setLoading(false); setMessageError(false)
    restorePreferences(`new:${id ?? CORE_AGENT_ID}`)
    randomizeSlogan()
    setHistoryOpen(false); setQuery(''); followBottom.current = true; setAwayFromBottom(false)
    window.localStorage.removeItem(LAST_SESSION_KEY)
    closeNarrowSidebar()
  }, [closeReader, closeNarrowSidebar, peers, openDashboard, openSession, selectIdentity, rememberPreferences, restorePreferences, randomizeSlogan])

  const selectGroup = useCallback((id: string) => {
    if (creatingRef.current) return
    setCoding(null)
    closeReader()
    rememberPreferences()
    setExplicitGroup(false)
    setPanelOpen(false)
    setHistoryOpen(false)
    setActiveMode('group')
    setSelectedGroupId(id)
    setProjectGroupTarget(null)
    window.localStorage.setItem(LAST_GROUP_KEY, id)
    window.localStorage.removeItem(LAST_SESSION_KEY)
    clearHomeHashQuery()
    closeNarrowSidebar()
  }, [closeReader, closeNarrowSidebar, rememberPreferences])

  const handleDeleteGroup = useCallback(async (group: GroupView): Promise<boolean> => {
    const deleted = await groupChats.deleteExistingGroup(group)
    if (!deleted) return false
    if (window.localStorage.getItem(LAST_GROUP_KEY) === group.id) {
      window.localStorage.removeItem(LAST_GROUP_KEY)
    }
    if (activeMode === 'group' && (groupChats.activeGroupId === group.id || selectedGroupId === group.id)) {
      // A project deep link must stay scoped even after deleting its last group.
      if (projectGroupTarget) {
        setSelectedGroupId(null)
        return true
      }
      const next = groupChats.groups.find(g => g.id !== group.id)
      if (next) {
        selectGroup(next.id)
      } else {
        setSelectedGroupId(null)
        setProjectGroupTarget(null)
        setActiveMode('agent')
      }
    }
    return true
  }, [groupChats, activeMode, selectedGroupId, selectGroup, projectGroupTarget])

  useEffect(() => {
    if (!historyOpen || clearConfirm) return
    const onPointer = (event: PointerEvent) => {
      if (!historyRef.current?.contains(event.target as Node) && !historyButtonRef.current?.contains(event.target as Node)) setHistoryOpen(false)
    }
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') { setHistoryOpen(false); historyButtonRef.current?.focus() }
    }
    document.addEventListener('pointerdown', onPointer)
    document.addEventListener('keydown', onKey)
    return () => { document.removeEventListener('pointerdown', onPointer); document.removeEventListener('keydown', onKey) }
  }, [historyOpen, clearConfirm])

  const deferredDelivery = useRef<string | null>(null)
  const refreshHistory = useCallback((id: string, receipt: boolean) => {
    const version = requests.current.history
    void sessionMessages(id).then(rows => {
      if (currentRef.current !== id || requests.current.history !== version) return
      if (receipt) setMsgs(previous => mergeAgentMessageReceipts(previous, rows))
      else if (!getLive(id)?.running) {
        setMsgs(rows.map(toViewMsg))
        setSessions(list => list.map(item => item.id === id ? { ...item, unread: false } : item))
      }
    }).catch(() => { /* A later delivery or reopening can retry the request. */ })
  }, [])
  useEffect(() => {
    if (occluded || activeMode !== 'agent') return
    const id = deferredDelivery.current
    deferredDelivery.current = null
    if (id && currentRef.current === id && !getLive(id)?.running) refreshHistory(id, false)
  }, [occluded, activeMode, refreshHistory])
  // Keep background delivery visible without replacing a newer turn with a stale history request.
  useEffect(() => subscribeSessionEvents(event => {
    if (event.kind === 'todo') return
    if ((event.kind === 'delivered' || event.kind === 'project_work') && sidebarGroups.some(group => group.id === event.sessionId)) {
      if (!isGroupStreaming(event.sessionId)) void reloadGroups()
      return
    }
    const receipt = event.kind === AGENT_MESSAGE_SENT
    if (!receipt) reloadSessions()
    const id = currentRef.current
    if (!id || event.sessionId !== id || (!receipt && (event.kind !== 'delivered' || getLive(id)?.running))) return
    if (!receipt && (occluded || activeMode !== 'agent')) { deferredDelivery.current = id; return }
    refreshHistory(id, receipt)
  }), [reloadSessions, sidebarGroups, reloadGroups, isGroupStreaming, activeMode, occluded, refreshHistory])

  useEffect(() => {
    if (!live || live.running || settledRef.current === live || loading) return
    settledRef.current = live
    const id = live.sessionId
    setMsgs(previous => mergeLiveChat(previous, live).filter(m => m.role === 'user' || m.content.trim()))
    clearLive(id)
    void sessionMessages(id).then(rows => {
      if (currentRef.current !== id || settledRef.current !== live || getLive(id)?.running) return
      setMsgs(previous => backfillSettledReply(previous, live, rows))
    }).catch(() => { /* Retain the completed stream when history is temporarily unavailable. */ })
    reloadSessions()
  }, [live, loading, reloadSessions])
  const failure = live?.error || null
  const [lastFailure, setLastFailure] = useState<string | null>(null)
  if (lastFailure !== failure) {
    setLastFailure(failure)
    if (failure) setToast(`发送失败：${failure}`)
  }
  useEffect(() => {
    if (!toast) return
    const timer = window.setTimeout(() => { setToast(null); setToastAction(null) }, activeToastAction ? 6500 : 4500)
    return () => window.clearTimeout(timer)
  }, [toast, activeToastAction])
  useEffect(() => () => window.clearTimeout(copyTimer.current), [])
  useEffect(() => {
    setActiveChatSession(!coding && activeMode === 'agent' && !occluded ? sessionId : null)
    return () => setActiveChatSession(null)
  }, [activeMode, sessionId, occluded, coding])

  // On phones the history is an actual drawer, including keyboard focus and Escape handling.
  useEffect(() => {
    if (!drawerOpen || !narrow) return
    const aside = sideRef.current
    aside?.querySelector<HTMLElement>('button, a')?.focus()
    const onKey = (event: KeyboardEvent) => {
      if (event.defaultPrevented || (event.target instanceof Element && event.target.closest('dialog[open]'))) return
      if (event.key === 'Escape') {
        event.preventDefault()
        closeSidebar()
      }
      if (event.key !== 'Tab' || !aside) return
      const items = Array.from(aside.querySelectorAll<HTMLElement>('button:not(:disabled), a[href], input:not(:disabled)'))
        .filter(element => element.getClientRects().length > 0 && element.tabIndex >= 0)
      const first = items[0], last = items.at(-1)
      if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last?.focus() }
      else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first?.focus() }
    }
    document.addEventListener('keydown', onKey)
    return () => document.removeEventListener('keydown', onKey)
  }, [narrow, drawerOpen, closeSidebar])

  const inheritedAgent = peers.find(peer => peer.id === (selectedAgentId ?? CORE_AGENT_ID))
  const inheritedModelId = inheritedAgent ? inheritedAgent.modelId || settings?.defaultModelId : undefined
  const effectiveModel = settings?.models?.find(model => model.id === (modelId || inheritedModelId))
  const supportedEffort = reasoningEffort && effectiveModel?.reasoningEfforts?.includes(reasoningEffort) ? reasoningEffort : undefined
  if (settings && (modelId || inheritedModelId) && reasoningEffort && !supportedEffort) {
    setReasoningEffort(undefined)
  }

  const sendText = useCallback(async (raw: string, pendingFiles = NO_FILES) => {
    const value = raw.trim()
    const withAttachments = pendingFiles.length > 0
    if ((!value && !withAttachments) || creatingRef.current || loading || messageError) return
    let id = currentRef.current
    const active = getLive(id)
    if (active?.running && (withAttachments || active.stopping || active.userMessageId == null)) return
    creatingRef.current = true; setCreating(true)
    followBottom.current = true; setAwayFromBottom(false)
    const agentId = selectedAgentRef.current
    try {
      if (id && active?.running && active.userMessageId != null) {
        await steerActiveChat(id, active.userMessageId, value)
        setText(current => current === raw ? '' : current)
        return
      }
      if (!id) {
        const created = await createSession(project || null, false)
        await updateSessionConfig(created.id, { agentId, modelId: modelId || null, promptId: null, showCot: draftAdvanced, autoCompact: draftAutoCompact, showRounds: null })
        setNewOptions(prev => ({ ...prev, [optionsKey]: { project: '' } }))
        id = created.id
        currentRef.current = id; setSessionId(id)
        window.localStorage.setItem(LAST_SESSION_KEY, id)
        const session: SessionItem = { id, memoryOff: false, title: null, agentId, modelId: modelId || null, promptId: null, projectId: project || null, showCot: draftAdvanced, autoCompact: draftAutoCompact, showRounds: null, unread: false, generating: false, updatedAt: new Date().toISOString() }
        sessionsRef.current = [session, ...sessionsRef.current]
        setSessions(sessionsRef.current)
      } else if ((sessionsRef.current.find(session => session.id === id)?.modelId ?? '') !== modelId) {
        await updateSessionConfig(id, { agentId: null, modelId: modelId || '', promptId: null, showCot: null, showRounds: null })
        sessionsRef.current = sessionsRef.current.map(session => session.id === id ? { ...session, modelId: modelId || null } : session)
        setSessions(sessionsRef.current)
      }
      requests.current.history++
      composerPreferences.current.set(id, { modelId, effort: supportedEffort })
      const destination = sessionDraftKey(id)
      setDrafts(current => {
        const latest = current[draftKey] ?? ''
        const remaining = !withAttachments && latest === raw ? '' : latest
        return destination === draftKey
          ? writeComposerDraft(current, draftKey, remaining)
          : writeComposerDraft(writeComposerDraft(current, draftKey, ''), destination, remaining)
      })
      if (withAttachments && destination !== draftKey) {
        setAttachmentDrafts(current =>
          writeAttachmentDraft(writeAttachmentDraft(current, draftKey, NO_FILES), destination, pendingFiles))
      }
      let accepted = false
      startChat({
        sessionId: id, agentId: agentId ?? CORE_AGENT_ID, text: value || '请查看附件。', modelId: modelId || undefined,
        reasoningEffort: supportedEffort, onSettled: settledId => {
          if (!accepted && !withAttachments && getLive(settledId)?.error) {
            setDrafts(prev => prev[destination] ? prev : writeComposerDraft(prev, destination, raw))
          }
          reloadSessions()
        },
        files: withAttachments ? pendingFiles : undefined,
        onAccepted: () => {
          accepted = true
          reloadSessions()
          if (!withAttachments) return
          setAttachmentDrafts(current => writeAttachmentDraft(current, destination,
            (current[destination] ?? NO_FILES).filter(file => !pendingFiles.includes(file))))
          setDrafts(current => (current[destination] ?? '') === raw ? writeComposerDraft(current, destination, '') : current)
        },
      })
    } catch (error) {
      if (active?.running) {
        setToast(error instanceof ApiError && error.status === 409
          ? '当前任务状态已变化，请重新发送'
          : '补充消息未能发送，请稍后重试')
      } else {
        setToast('暂时无法发送，请稍后重试')
      }
    } finally { creatingRef.current = false; setCreating(false) }
  }, [project, draftAdvanced, draftAutoCompact, optionsKey, setNewOptions, loading, messageError, reloadSessions, modelId, supportedEffort, draftKey, setDrafts, setText])

  const addFiles = (selection: FileList | null) => {
    if (!selection?.length || busy || creatingRef.current) return
    const next = [...files, ...selection]
    const error = chatAttachmentSelectionError(next)
    if (error) { setToast(error); return }
    setAttachmentDrafts(current => writeAttachmentDraft(current, draftKey, next))
  }

  const insertEmoji = (emoji: string) => {
    const input = taRef.current
    if (!input || input.disabled) return
    const { value, selectionStart, selectionEnd } = input
    const position = selectionStart + emoji.length
    // Update the controlled input before restoring the caret in the same tap.
    flushSync(() => setText(value.slice(0, selectionStart) + emoji + value.slice(selectionEnd)))
    input.focus({ preventScroll: true })
    input.setSelectionRange(position, position)
  }

  const history = useMemo(() => positionStopNotices(msgs), [msgs])
  const view = useMemo(() => live ? mergeLiveChat(history, live) : history, [history, live])
  const actions = useMemo(() => actionTimeline(view, live?.activeTools), [view, live?.activeTools])
  const title = sessions.find(s => s.id === sessionId)
  const pending = savingMode?.id === sessionId ? savingMode : null
  const advanced = !sessionId ? draftAdvanced : pending?.showCot ?? !!title?.showCot
  const autoCompact = !sessionId ? draftAutoCompact : pending?.autoCompact ?? title?.autoCompact ?? true
  const changeControl = async (key: 'showCot' | 'autoCompact', enabled: boolean) => {
    if (!sessionId) {
      const option = key === 'showCot' ? 'advanced' : key
      setNewOptions(prev => ({
        ...prev,
        [optionsKey]: {
          project,
          advanced: prev[optionsKey]?.advanced,
          autoCompact: prev[optionsKey]?.autoCompact,
          [option]: enabled,
        },
      }))
      return
    }
    setSavingMode({ id: sessionId, [key]: enabled })
    try {
      await updateSessionConfig(sessionId, { agentId: null, modelId: null, promptId: null, showCot: null, showRounds: null, [key]: enabled })
      sessionsRef.current = sessionsRef.current.map(s => s.id === sessionId ? { ...s, [key]: enabled } : s)
      setSessions(sessionsRef.current)
      reloadSessions()
    } catch {
      if (currentRef.current === sessionId) setToast((key === 'showCot' ? '高级模式' : '自动压缩') + '保存失败，请重试')
    } finally { setSavingMode(null) }
  }
  const changeSessionAgent = async (id: string) => {
    const next = id === CORE_AGENT_ID ? null : id
    if (!sessionId) {
      selectIdentity(next, optionsKey)
      return
    }
    await updateSessionConfig(sessionId, {
      agentId: next ?? '', modelId: null, promptId: null, showCot: null, showRounds: null,
    })
    sessionsRef.current = sessionsRef.current.map(s => s.id === sessionId ? { ...s, agentId: next } : s)
    setSessions(sessionsRef.current)
    if (currentRef.current === sessionId) {
      selectIdentity(next)
      setEvidence(null)
    }
    reloadSessions()
  }
  const changes = useChatCoding(selectedAgentId || CORE_AGENT_ID,
    activeMode === 'agent' && !title?.memoryOff && !coding && !occluded ? title?.id : undefined,
    busy, history.at(-1)?.id)
  const empty = !loading && !messageError && view.length === 0
  const notices = useProjectNotices(sessionId, view.findLast(m => m.kind === 'project_work')?.id)
  const latestTurn = view.findLastIndex(m => !isBackgroundReply(m))
  useEffect(() => {
    if (!original || loading) return
    const frame = requestAnimationFrame(() => {
      if (original.id !== sessionId) { setOriginal(undefined); return }
      const item = scrollRef.current?.querySelector<HTMLElement>('[data-message-id="' + original.message + '"]')
      if (!item) { setToast('原消息已不可用'); setOriginal(undefined); return }
      followBottom.current = false
      item.scrollIntoView({ block: 'center' })
    })
    const timer = window.setTimeout(() => setOriginal(undefined), 3500)
    return () => { cancelAnimationFrame(frame); window.clearTimeout(timer) }
  }, [original, loading, sessionId])
  const scrollToBottom = () => {
    const element = scrollRef.current
    if (element) element.scrollTop = element.scrollHeight
    followBottom.current = true; setAwayFromBottom(false)
  }
  useEffect(() => {
    if (followBottom.current && scrollRef.current) scrollRef.current.scrollTop = scrollRef.current.scrollHeight
  }, [view, advanced, loading, notices.receivedAt, changes.layout])
  useEffect(() => {
    const element = taRef.current
    if (element) { element.style.height = '0px'; element.style.height = `${Math.min(element.scrollHeight, 180)}px` }
  }, [text, empty])

  const agentSessions = useMemo(
    () => sessions.filter(s => agentOf(s) === selectedAgentId),
    [sessions, selectedAgentId],
  )
  const runningAgentSessionsCount = useMemo(
    () => agentSessions.filter(s => s.generating || (s.id === sessionId ? live?.running : getLive(s.id)?.running) === true).length,
    [agentSessions, sessionId, live],
  )
  const clearableSessionsCount = agentSessions.length - runningAgentSessionsCount
  const clearHistoryTitle = !agentSessions.length
    ? '暂无历史对话可清空'
    : !clearableSessionsCount
      ? '当前历史对话正在回复中，请先停止后再清空'
      : '清空历史对话'
  const groups = useMemo(() => {
    const search = query.trim().toLowerCase()
    const list = [...agentSessions].filter(s => !search || sessionTitle(s).toLowerCase().includes(search))
      .sort(newestFirst)
    return ['今天', '昨天', '更早'].map(label => ({ label, items: list.filter(s => dayBucket(interactionTime(s)) === label) })).filter(group => group.items.length)
  }, [query, agentSessions])
  const messageAction = async (action: 'rewind' | 'branch' | 'sources', message: ChatMsg, index: number) => {
    if (!sessionId || !message.id || creatingRef.current || busy || loading) return
    const reply = message.id
    if (action === 'sources' && evidence?.message === reply) { setEvidence(null); return }
    if (action === 'rewind') {
      if (text || files.length) { setToast('请先保存或清空当前草稿，避免覆盖'); return }
      if (!await confirmAction({
        title: '回退对话', description: `移除这条及后续共 ${view.length - index} 条消息？本条提问及附件会放回输入框。`,
        note: '已执行的外部操作不会撤销。', confirmLabel: '确认回退',
      })) return
      if (creatingRef.current || currentRef.current !== sessionId || getLive(sessionId)?.running) return
    }
    creatingRef.current = true
    setCreating(true)
    let open: string | undefined
    try {
      if (action === 'branch') {
        open = (await branchSession(sessionId, reply)).id
      } else if (action === 'sources') {
        const sections = await requestJson<string[]>('/api/memory/observation/answers/' + encodeURIComponent(sessionId) + '/' + reply)
        setEvidence({ session: sessionId, message: reply, sections })
      } else {
        const restored = await Promise.all((message.attachments ?? []).map(async (item, i) => {
          const data = await getChatAttachment(sessionId, reply, i, new AbortController().signal)
          return new File([data], item.name, { type: data.type.split(';')[0] })
        }))
        const error = chatAttachmentSelectionError(restored)
        if (error) { setToast(error); return }
        await rewindSession(sessionId, { messageId: reply, keep: index, lastMessageId: view.at(-1)?.id ?? undefined })
        clearLive(sessionId)
        setText(message.content)
        setAttachmentDrafts(current => writeAttachmentDraft(current, draftKey, restored))
        open = sessionId
      }
    } catch (error) {
      setToast(error instanceof ApiError && error.status === 403 ? '查看记忆依据需要管理员权限'
        : action === 'sources' ? '此回复没有可用的请求记录' : '操作未完成，请刷新对话并核对记录')
    } finally {
      creatingRef.current = false
      setCreating(false)
      if (open) { reloadSessions(); openSession(open) }
    }
  }

  const currentProject = sessionId ? title?.projectId : project
  const projectName = currentProject && (projects.find(p => p.id === currentProject)?.name || '已选项目')
  const mainAgent = peers.find(peer => peer.id === CORE_AGENT_ID) ?? null
  const currentAgent = selectedAgentId ? peers.find(peer => peer.id === selectedAgentId) : mainAgent
  const peersById = useMemo(() => new Map(peers.map(peer => [peer.id, peer])), [peers])
  const site = useSiteSettings()
  const agentName = currentAgent?.name || (selectedAgentId ? 'Agent' : site.name)
  const openClearHistoryConfirm = useCallback(() => {
    if (creatingRef.current || clearingHistory || clearableSessionsCount === 0) return
    setClearConfirm({
      agentId: selectedAgentId,
      agentName,
      clearableCount: clearableSessionsCount,
      runningCount: runningAgentSessionsCount,
    })
  }, [clearingHistory, clearableSessionsCount, runningAgentSessionsCount, selectedAgentId, agentName])

  const closeClearHistoryConfirm = useCallback(() => {
    if (clearingHistory) return
    setClearConfirm(null)
    requestAnimationFrame(() => clearHistoryButtonRef.current?.focus({ preventScroll: true }))
  }, [clearingHistory])

  const confirmClearHistory = useCallback(async () => {
    if (!clearConfirm || creatingRef.current || clearingHistory) return
    const target = clearConfirm
    creatingRef.current = true
    setCreating(true)
    setClearingHistory(true)
    try {
      const result = await clearSessions(target.agentId ?? CORE_AGENT_ID)
      const deletedSet = new Set(result.deletedIds ?? [])
      for (const id of deletedSet) {
        clearLive(id)
        composerPreferences.current.delete(id)
      }
      if (deletedSet.size > 0) {
        setDrafts(prev => {
          let changed = false
          const next = { ...prev }
          for (const id of deletedSet) {
            const key = sessionDraftKey(id)
            if (key in next) { delete next[key]; changed = true }
          }
          return changed ? next : prev
        })
        setAttachmentDrafts(prev => {
          let changed = false
          const next = { ...prev }
          for (const id of deletedSet) {
            const key = sessionDraftKey(id)
            if (key in next) { delete next[key]; changed = true }
          }
          return changed ? next : prev
        })
        const storedLast = window.localStorage.getItem(LAST_SESSION_KEY)
        if (storedLast && deletedSet.has(storedLast)) {
          window.localStorage.removeItem(LAST_SESSION_KEY)
        }
        sessionsRef.current = sessionsRef.current.filter(s => !deletedSet.has(s.id))
        setSessions(sessionsRef.current)
        setPreviews(prev => {
          let changed = false
          const next = { ...prev }
          for (const id of deletedSet) {
            if (id in next) { delete next[id]; changed = true }
          }
          return changed ? next : prev
        })
      }
      const activeDeleted = Boolean(currentRef.current && deletedSet.has(currentRef.current))
      if (activeDeleted) {
        closeReader()
        setPanelOpen(false)
        setEvidence(null)
        currentRef.current = null
        requests.current.history++
        const nextKey = newDraftKey(selectedAgentRef.current)
        restorePreferences(nextKey)
        randomizeSlogan()
        if (!drafts[nextKey] && !attachmentDrafts[nextKey]?.length) {
          setNewOptions(prev => ({ ...prev, [nextKey]: { project: '' } }))
        }
        setSessionId(null)
        setMsgs([])
        setLoading(false)
        setMessageError(false)
        followBottom.current = true
        setAwayFromBottom(false)
        window.localStorage.removeItem(LAST_SESSION_KEY)
      }
      setClearConfirm(null)
      setQuery('')
      if (result.skippedRunning === 0) {
        setHistoryOpen(false)
        requestAnimationFrame(() => {
          if (activeDeleted) taRef.current?.focus()
          else historyButtonRef.current?.focus()
        })
      } else {
        requestAnimationFrame(() => {
          historyRef.current?.querySelector<HTMLElement>('input, button:not(:disabled)')?.focus({ preventScroll: true })
        })
      }
      if (result.deletedSessions > 0 && result.skippedRunning > 0) {
        setToast(`已清空 ${result.deletedSessions} 条历史对话，保留 ${result.skippedRunning} 条正在回复的对话`)
      } else if (result.deletedSessions > 0) {
        setToast(`已清空与 ${target.agentName} 的 ${result.deletedSessions} 条历史对话`)
      } else if (result.skippedRunning > 0) {
        setToast('当前历史对话正在回复中，请先停止后再清空')
      } else {
        setToast('没有可清空的历史对话')
      }
      reloadSessions()
    } catch {
      setClearConfirm(null)
      setToast('清空历史对话失败，请稍后重试')
      reloadSessions()
    } finally {
      setClearingHistory(false)
      creatingRef.current = false
      setCreating(false)
    }
  }, [clearConfirm, clearingHistory, setDrafts, closeReader, restorePreferences, randomizeSlogan, drafts, attachmentDrafts, setNewOptions, reloadSessions])
  const composerDisabled = loading || messageError
  const composerPlaceholder = dictation.listening ? '正在听你说…' : uploadingAttachments ? '正在接收附件…'
    : busy ? '继续提问或调整当前任务…' : `和 ${agentName} 一起工作`
  const last = view[latestTurn]
  const avatarActivity: AvatarActivity = live?.stopping ? 'idle'
    : busy ? live?.activeTools.length ? 'working' : live?.content ? 'speaking' : 'thinking'
    : last && !last.stopped && questionTurn(last) ? 'waiting' : 'idle'
  const avatarBadge = <LiveAgentAvatar className="sl-chat__agent-avatar" size={narrow ? 26 : 31} direction="front"
    agentId={selectedAgentId ?? CORE_AGENT_ID} avatar={currentAgent?.avatar} animateIdle={!occluded}
    scope={sessionId ? chatScope(sessionId) : null} activity={avatarActivity} />
  const recentSessions = useMemo(() => sessions.toSorted(newestFirst), [sessions])
  const agentPreviews = useMemo(() => {
    const result: Record<string, AgentPreview> = {}
    for (const session of recentSessions) {
      const key = agentOf(session) ?? CORE_AGENT_ID
      const current = result[key]
      const snapshot = getLive(session.id)
      const local = session.id === sessionId ? view.findLast(message => message.kind !== AGENT_MESSAGE_SENT)?.content : snapshot?.content
      const running = session.generating || snapshot?.running === true
      if (!current) result[key] = { sessionId: session.id, lastInteractionAt: interactionTime(session), text: previewSnippet(local) || previewSnippet(previews[session.id]) || previewSnippet(session.title), unread: Boolean(session.unread), running }
      else { current.unread ||= Boolean(session.unread); current.running ||= running }
    }
    return result
  }, [recentSessions, previews, sessionId, view])
  const copy = async (content: string, index: number) => {
    try {
      await navigator.clipboard.writeText(content)
      setCopied(index); window.clearTimeout(copyTimer.current)
      copyTimer.current = window.setTimeout(() => setCopied(null), 1800)
    } catch { setToast('复制失败，请手动选择文字复制') }
  }
  const openReader = useCallback((message: ViewMsg, index: number, trigger: HTMLElement) => {
    if (!message.content) return
    readerTriggerRef.current = trigger
    /* 压一格同地址历史：手机返回手势先回到这格之前的对话页，由 popstate 收起全屏层，
       而不是被浏览器当成「退出页面」。同地址保证路由不跳转、hashchange 不触发。 */
    if (!readerHistoryActive.current) {
      try {
        const previous = window.history.state
        const base = previous && typeof previous === 'object' ? previous : {}
        window.history.pushState({ ...base, [READER_HISTORY_KEY]: true }, '')
        readerHistoryActive.current = true
      } catch {
        /* 极端环境下 History API 不可用：层照常打开，只是返回手势会按浏览器默认行为离开页面 */
        readerHistoryActive.current = false
      }
    }
    setReader({ message, index })
  }, [])

  const isSessionRunningNow = useCallback((session: SessionItem) => {
    return session.generating || (session.id === sessionId ? live?.running : getLive(session.id)?.running) === true
  }, [sessionId, live])

  const runSessionAction = useCallback(async (id: string, task: () => Promise<void>) => {
    if (busySessionIds.has(id)) return
    setBusySessionIds(prev => {
      const next = new Set(prev)
      next.add(id)
      return next
    })
    try {
      await task()
    } finally {
      setBusySessionIds(prev => {
        if (!prev.has(id)) return prev
        const next = new Set(prev)
        next.delete(id)
        return next
      })
    }
  }, [busySessionIds])

  const handleTogglePinSession = useCallback((session: SessionItem) => {
    const nextPinned = !session.pinned
    void runSessionAction(session.id, async () => {
      try {
        const updated = await pinSession(session.id, nextPinned)
        const pinned = updated?.pinned ?? nextPinned
        const pinnedAt = updated && 'pinnedAt' in updated ? updated.pinnedAt : (pinned ? Date.now() : null)
        sessionsRef.current = sessionsRef.current.map(item =>
          item.id === session.id ? { ...item, ...updated, pinned, pinnedAt } : item,
        )
        setSessions(sessionsRef.current)
      } catch (error) {
        setToast(error instanceof ApiError && error.status === 409
          ? '当前会话状态已变化，请稍后重试'
          : (nextPinned ? '置顶会话失败，请稍后重试' : '取消置顶失败，请稍后重试'))
        reloadSessions()
      }
    })
  }, [runSessionAction, setToast, reloadSessions])

  const handleSaveSessionRename = useCallback(async (session: SessionItem, nextTitle: string) => {
    const updated = await renameSession(session.id, nextTitle)
    const titleValue = updated?.title ?? nextTitle
    sessionsRef.current = sessionsRef.current.map(item =>
      item.id === session.id ? { ...item, ...updated, title: titleValue } : item,
    )
    setSessions(sessionsRef.current)
    setRenamingSession(null)
    setToast(`已重命名为「${titleValue}」`)
  }, [setToast])

  const handleMoveSessionToProject = useCallback((session: SessionItem, projectId: string) => {
    if (!projectId || session.projectId === projectId) return
    if (isSessionRunningNow(session)) {
      setToast('正在回复中，请先停止后再切换项目')
      return
    }
    const targetName = projects.find(p => p.id === projectId)?.name
    void runSessionAction(session.id, async () => {
      try {
        await bindSessionProject(session.id, projectId)
        sessionsRef.current = sessionsRef.current.map(item =>
          item.id === session.id ? { ...item, projectId } : item,
        )
        setSessions(sessionsRef.current)
        setToast(targetName ? `已移至项目「${targetName}」` : '已移至所选项目')
        reloadSessions()
      } catch (error) {
        setToast(error instanceof ApiError && error.status === 409
          ? '当前会话正在生成，请结束本轮后再切换项目'
          : '移至项目失败，请稍后重试')
        reloadSessions()
      }
    })
  }, [isSessionRunningNow, projects, runSessionAction, setToast, reloadSessions])

  const handleRemoveSessionFromProject = useCallback((session: SessionItem) => {
    if (!session.projectId) return
    if (isSessionRunningNow(session)) {
      setToast('正在回复中，请先停止后再操作')
      return
    }
    const previousName = projects.find(p => p.id === session.projectId)?.name
    void runSessionAction(session.id, async () => {
      try {
        await bindSessionProject(session.id, null)
        sessionsRef.current = sessionsRef.current.map(item =>
          item.id === session.id ? { ...item, projectId: null } : item,
        )
        setSessions(sessionsRef.current)
        setToast(previousName ? `已从项目「${previousName}」中移除` : '已从项目中移除')
        reloadSessions()
      } catch (error) {
        setToast(error instanceof ApiError && error.status === 409
          ? '当前会话正在生成，请结束本轮后再切换项目'
          : '从项目中移除失败，请稍后重试')
        reloadSessions()
      }
    })
  }, [isSessionRunningNow, projects, runSessionAction, setToast, reloadSessions])

  const restoreArchivedSession = useCallback((id: string, label: string, restorePinned: boolean) => {
    void runSessionAction(id, async () => {
      try {
        let restored = await archiveSession(id, false)
        if (restorePinned) {
          restored = await pinSession(id, true)
        }
        if (restored?.id) {
          sessionsRef.current = [restored, ...sessionsRef.current.filter(item => item.id !== restored.id)]
          setSessions(sessionsRef.current)
        }
        reloadSessions()
        setToast(`已恢复「${label}」`)
      } catch {
        setToast('恢复会话失败，请稍后重试')
        reloadSessions()
      }
    })
  }, [runSessionAction, reloadSessions, setToast])

  const handleArchiveSession = useCallback((session: SessionItem) => {
    if (isSessionRunningNow(session)) {
      setToast('正在回复中，请先停止后再归档')
      return
    }
    const label = sessionTitle(session)
    const wasPinned = Boolean(session.pinned)
    void runSessionAction(session.id, async () => {
      try {
        await archiveSession(session.id, true)
        if (window.localStorage.getItem(LAST_SESSION_KEY) === session.id) {
          window.localStorage.removeItem(LAST_SESSION_KEY)
        }
        sessionsRef.current = sessionsRef.current.filter(item => item.id !== session.id)
        setSessions(sessionsRef.current)
        setPreviews(prev => {
          if (!(session.id in prev)) return prev
          const next = { ...prev }
          delete next[session.id]
          return next
        })
        if (currentRef.current === session.id) {
          newChat()
        }
        notifyWithAction(`已归档「${label}」`, {
          label: '撤销',
          onClick: () => restoreArchivedSession(session.id, label, wasPinned),
        })
      } catch (error) {
        setToast(error instanceof ApiError && error.status === 409
          ? '请先停止当前回复再归档会话'
          : '归档会话失败，请稍后重试')
        reloadSessions()
      }
    })
  }, [isSessionRunningNow, runSessionAction, setToast, newChat, notifyWithAction, restoreArchivedSession, reloadSessions])

  const handleDeleteSession = useCallback(async (session: SessionItem) => {
    if (isSessionRunningNow(session)) {
      setToast('正在回复中，请先停止后再删除')
      return
    }
    const label = sessionTitle(session)
    if (!await confirmAction({
      title: '删除对话',
      description: `删除「${label}」的所有消息和草稿？已关联的待办会保留。此操作无法撤销。`,
      note: '已执行的外部操作不会撤销。',
      confirmLabel: '确认删除对话',
    })) return
    await runSessionAction(session.id, async () => {
      try {
        await deleteSession(session.id)
        clearLive(session.id)
        composerPreferences.current.delete(session.id)
        const key = sessionDraftKey(session.id)
        setDrafts(prev => writeComposerDraft(prev, key, ''))
        setAttachmentDrafts(prev => writeAttachmentDraft(prev, key, NO_FILES))
        if (window.localStorage.getItem(LAST_SESSION_KEY) === session.id) {
          window.localStorage.removeItem(LAST_SESSION_KEY)
        }
        sessionsRef.current = sessionsRef.current.filter(item => item.id !== session.id)
        setSessions(sessionsRef.current)
        setPreviews(prev => {
          if (!(session.id in prev)) return prev
          const next = { ...prev }
          delete next[session.id]
          return next
        })
        if (currentRef.current === session.id) {
          newChat()
        }
        setToast(`已删除「${label}」`)
        reloadSessions()
      } catch (error) {
        setToast(error instanceof ApiError && error.status === 409
          ? '请先停止当前回复再删除会话'
          : '删除对话失败，请稍后重试')
        reloadSessions()
      }
    })
  }, [isSessionRunningNow, setToast, confirmAction, runSessionAction, setDrafts, newChat, reloadSessions])

  const modalModels = useMemo(
    () => (settings?.models ?? []).map(model => ({ id: model.id, name: model.name })),
    [settings],
  )
  const temporaryActive = Boolean(sessionId && title?.memoryOff)
  const enterCoding = (project?: string, run?: string) => {
    const params = new URLSearchParams()
    if (project) params.set('project', project)
    if (run) params.set('run', run)
    setHistoryOpen(false)
    setCoding({ agentId: selectedAgentId || CORE_AGENT_ID, chatSessionId: sessionId || undefined,
      projectId: currentProject || undefined, params })
  }

  return (
    <div data-tauri-drag-region className={`rukksh-surface sl-chat${sidebarOpen ? ' is-sidebar-open' : ''}${sidebarView === 'agent-minimal' ? ' is-sidebar-minimal' : ''}${activeMode === 'agent' && empty ? ' is-welcome' : ''}`}>
      {narrow && sidebarOpen && <button type="button" className="sl-chat__scrim" tabIndex={-1} aria-label="关闭会话列表" onClick={closeSidebar} />}
      <aside
        className="sl-chat__side"
        id="rukksh-history"
        ref={sideRef}
        inert={!sidebarOpen || reader !== null}
        aria-label="会话导航"
        role={narrow && sidebarOpen ? 'dialog' : undefined}
        aria-modal={narrow && sidebarOpen ? true : undefined}
        onTransitionEnd={event => {
          if (waitingHeadReveal && event.target === sideRef.current && event.propertyName === 'width') {
            setWaitingHeadReveal(false)
          }
        }}
      >
        <AgentSidebar
          sidebarView={sidebarView}
          delayHeadActions={waitingHeadReveal}
          mainAgent={mainAgent}
          agents={peers.filter(peer => peer.id !== CORE_AGENT_ID)}
          groups={groupChats.groups}
          projects={projects}
          sessions={recentSessions}
          sessionsError={sessionsError}
          activeMode={coding ? 'agent' : activeMode}
          selectedAgentId={coding ? (coding.agentId === CORE_AGENT_ID ? null : coding.agentId) : selectedAgentId}
          selectedGroupId={groupChats.activeGroupId ?? selectedGroupId}
          currentProjectId={currentProject || null}
          previews={agentPreviews}
          sessionId={coding ? null : sessionId}
          avatarActivity={coding ? 'idle' : avatarActivity}
          loading={peersLoading}
          error={peersError}
          groupsLoading={groupChats.metaState === 'loading'}
          groupsError={groupChats.metaState === 'error'}
          isGroupRunning={group => group.running || groupChats.isGroupStreaming(group.id)}
          isGroupLocked={groupChats.isGroupLocked}
          isSessionRunning={isSessionRunningNow}
          isSessionBusy={id => busySessionIds.has(id)}
          disabled={creating}
          narrow={narrow}
          sidebarOpen={sidebarOpen}
          occluded={occluded}
          searchOpen={searchOpen}
          onChangeSidebarView={handleChangeSidebarView}
          onOpenDashboard={() => openDashboard(DASHBOARD_HOME_HREF)}
          disableGroup={peers.length === 0}
          userSlot={userSlot?.(settings ?? (settingsLoading ? undefined : null))}
          onSelectAgent={selectAgent}
          onSelectGroup={selectGroup}
          onSelectSession={openSession}
          onNewChat={() => startNewChatInProject('')}
          onNewProjectChat={startNewChatInProject}
          onTogglePinSession={handleTogglePinSession}
          onRenameSession={session => setRenamingSession(session)}
          onMoveSessionToProject={handleMoveSessionToProject}
          onRemoveSessionFromProject={handleRemoveSessionFromProject}
          onArchiveSession={handleArchiveSession}
          onDeleteSession={session => { void handleDeleteSession(session) }}
          onDeleteGroup={group => { void handleDeleteGroup(group) }}
          onOpenSearch={() => { setHistoryOpen(false); setDrawerOpen(false); setSearchOpen(true) }}
          onCreate={kind => {
            setHistoryOpen(false)
            setDrawerOpen(false)
            if (kind === 'project') setCreateProjectOpen(true)
            else if (kind === 'agent') setCreateAgentOpen(true)
            else setGroupModal({ mode: 'create', defaultProject: '' })
          }}
          onReload={() => { setPeersLoading(true); reloadPeers() }}
          onReloadGroups={() => { void groupChats.loadMeta() }}
          onReloadSessions={reloadSessions}
          onClose={closeSidebar}
        />
      </aside>

      <main ref={mainRef} className="sl-chat__main" aria-label={activeMode === 'group' ? '群聊' : '对话'} tabIndex={-1} inert={reader !== null || (narrow && sidebarOpen)}>
        {coding ? (
            <HomeCoding key={coding.agentId + ':' + (coding.chatSessionId || '')}
              home={{ ...coding, paused: occluded, close: () => setCoding(null) }} params={coding.params}
              navigate={href => setCoding(current => current === coding
                ? { ...current, params: new URLSearchParams(href.split('?')[1]) } : current)} />
        ) : activeMode === 'group' ? (
          <GroupChatPane key={groupChats.activeGroupId ?? selectedGroupId}
            occluded={occluded}
            controller={groupChats}
            activeGroupId={groupChats.activeGroupId ?? selectedGroupId}
            projectTarget={projectGroupTarget}
            peers={peers}
            projects={projects}
            narrow={narrow}
            sidebarOpen={sidebarOpen}
            menuRef={menuRef}
            connErr={connErr}
            onOpenSidebar={() => { setHistoryOpen(false); setDrawerOpen(true) }}
            onOpenCreateGroup={(defaultProject = '') => setGroupModal({ mode: 'create', defaultProject })}
            onOpenEditGroup={group => setGroupModal({ mode: 'edit', group })}
          />
        ) : (<>
        <header className="sl-chat__header" data-tauri-drag-region>
          {narrow && <button ref={menuRef} type="button" className={`sl-chat__icon sl-chat__menubtn${sidebarOpen ? ' is-hidden' : ''}`} title="展开会话列表" aria-label="展开会话列表" aria-expanded={sidebarOpen} aria-controls="rukksh-history" onClick={() => { setHistoryOpen(false); setDrawerOpen(true) }}><PanelLeftOpen size={19} /></button>}
          {sidebarView === 'project' ? (
            <button
              type="button"
              className="sl-chat__heading sl-chat__agent-heading sl-chat__project-heading"
              title="切换 Agent"
              aria-label={`${projectName || (temporaryActive ? '临时对话' : '未绑定项目')}，切换 Agent，当前为${agentName}`}
              aria-haspopup="dialog"
              disabled={creating || loading || (!!sessionId && !title)}
              onClick={() => { setHistoryOpen(false); setPanelOpen(true) }}
            >
              <span className={`sl-chat__project-badge${projectName ? ' is-bound' : ''}`} aria-hidden="true">
                {projectName ? <FolderOpen size={narrow ? 15 : 16} /> : <Folder size={narrow ? 15 : 16} />}
              </span>
              <span className="sl-chat__agent-title">
                <strong>{projectName || (temporaryActive ? '临时对话' : '未绑定项目')}</strong>
                <small>{busy ? '处理中…' : (title ? sessionTitle(title) : '新对话')}</small>
              </span>
              {busy && <span className="sl-chat__running" aria-hidden="true" />}
              <ChevronDown size={14} />
            </button>
          ) : (
            <button type="button" className="sl-chat__heading sl-chat__agent-heading" title="Agent 动态" aria-label={`${agentName} 的 Agent 动态`}
              aria-haspopup="dialog" disabled={creating || loading || (!!sessionId && !title)}
              onClick={() => { setHistoryOpen(false); setPanelOpen(true) }}>
              {avatarBadge}
              <span className="sl-chat__agent-title"><strong>{agentName}</strong><small>{busy ? '处理中…' : <>{projectName && `${projectName} · `}{title ? sessionTitle(title) : '新对话'}</>}</small></span>
              {busy && <span className="sl-chat__running" aria-hidden="true" />}
              <ChevronDown size={14} />
            </button>
          )}
          <div className="sl-chat__headtools">
            {sessionId && title?.memoryOff && <span className="sl-memory-switch is-active is-readonly"><span className="sl-memory-switch__dot" aria-hidden="true" /><span>临时</span></span>}
            {sidebarView !== 'project' && (
              <button ref={historyButtonRef} type="button" className="sl-chat__icon" title="历史对话" aria-label="历史对话" aria-expanded={historyOpen} aria-controls="rukksh-agent-history" onClick={() => { setHistoryOpen(!historyOpen); setQuery('') }}><History size={18} /></button>
            )}
            <button type="button" className="sl-chat__icon" title="新对话" aria-label="新对话" disabled={creating} onClick={newChat}><PenLine size={18} /></button>
            <RukkshAppearanceButton />
          </div>
        </header>
        {lookup?.key === draftKey && !temporaryActive && !occluded && <ConversationHistoryDialog key={draftKey}
          initialQuery={lookup.query} session={title} sessions={sessions} confirmAction={confirmAction}
          scopeName={s => (peersById.get(s.agentId || CORE_AGENT_ID)?.name ?? s.agentId ?? '主控体') + ' · ' +
            (s.projectId ? projects.find(p => p.id === s.projectId)?.name ?? s.projectId : '未绑定项目')}
          onClose={() => setLookup(undefined)}
          onOpen={(id, message) => { setLookup(undefined); openSession(id); setOriginal({ id, message }) }} />}
        {panelOpen && !occluded && (sidebarView === 'project'
          ? <ProjectAgentDialog key={draftKey} projectName={projectName || (temporaryActive ? '临时对话' : '未绑定项目')}
              peers={peers} loading={peersLoading} failed={peersError} agentId={selectedAgentId ?? CORE_AGENT_ID}
              agentName={agentName} existing={!!sessionId} running={busy || !!title?.generating}
              onChange={changeSessionAgent} onClose={() => setPanelOpen(false)} />
          : <AgentActivityDialog key={draftKey} sessionId={sessionId} temporary={temporaryActive}
              agentId={selectedAgentId ?? CORE_AGENT_ID} agentName={agentName} avatar={currentAgent?.avatar}
              activity={avatarActivity} groups={actions.groups} onClose={() => setPanelOpen(false)} />
        )}
        {sidebarView !== 'project' && historyOpen && <div ref={historyRef} className="sl-chat__historypanel" id="rukksh-agent-history" role="dialog" aria-label={`${agentName} 的历史对话`}>
          <div className="sl-chat__historypanel-head">
            <span>与 {agentName} 的对话</span>
            <div className="sl-chat__historypanel-actions">
              <button
                ref={clearHistoryButtonRef}
                type="button"
                className="sl-chat__icon sl-chat__icon--danger"
                title={clearHistoryTitle}
                aria-label="清空历史对话"
                disabled={creating || clearingHistory || clearableSessionsCount === 0}
                onClick={openClearHistoryConfirm}
              >
                <Trash2 size={15} />
              </button>
              <button
                type="button"
                className="sl-chat__icon"
                title="关闭历史对话"
                aria-label="关闭历史对话"
                onClick={() => { setHistoryOpen(false); historyButtonRef.current?.focus() }}
              >
                <X size={16} />
              </button>
            </div>
          </div>
          <label className="sl-chat__historypanel-search"><Search size={15} /><input autoFocus aria-label="搜索历史对话" placeholder="搜索对话…" value={query} onChange={event => setQuery(event.target.value)} /></label>
          <button type="button" className="sl-chat__historypanel-new" onClick={newChat} disabled={creating}><Plus size={16} />新对话</button>
          {!temporaryActive && <button type="button" className="sl-chat__history-link" disabled={creating || loading || (!!sessionId && !title)}
            onClick={() => { setHistoryOpen(false); setLookup({ key: draftKey, query }) }}><Search size={14} />跨会话查阅与原文引用</button>}
          <div className="sl-chat__historypanel-list scrollbar-slim">
            {sessionsError ? <div className="sl-chat__nohistory">暂时无法加载历史<button type="button" onClick={reloadSessions}>重新加载</button></div>
              : !groups.length && <p className="sl-chat__nohistory">{query ? '没有找到相关对话' : '还没有历史对话，开始聊聊吧。'}</p>}
            {groups.map(group => <div className="sl-chat__group" key={group.label}><p>{group.label}</p>{group.items.map(session => <button type="button" key={session.id} disabled={creating} aria-current={session.id === sessionId ? 'page' : undefined} className={`sl-chat__session${session.id === sessionId ? ' is-active' : ''}`} onClick={() => openSession(session.id)}><MessageSquare size={15} /><span>{sessionTitle(session)}</span>{(session.generating || session.unread) && <i className={session.generating ? 'is-running' : undefined} aria-label={session.generating ? '正在回复' : '未读消息'} />}</button>)}</div>)}
          </div>
        </div>}
        {(temporaryActive || connErr) && (
          <div className={`sl-chat__banners${temporaryActive ? ' is-temporary' : ''}`}>
            {temporaryActive && <div className="sl-chat__banner" role="status">不使用个人记忆与经验，停用跨任务委派。聊天历史、附件与工具执行记录仍会保存。</div>}
            {connErr && <div className="sl-chat__banner" role="status">暂时连接不上服务，请检查后端是否已启动。</div>}
          </div>
        )}
        <div className="sl-chat__body scrollbar-slim">
          {empty ? <div className="sl-chat__welcome">
            <h1>{slogan.replaceAll('{agent}', agentName)}</h1>
          </div> : <div className="sl-chat__scroll scrollbar-slim" ref={scrollRef} onScroll={() => {
            const element = scrollRef.current
            if (!element) return
            const away = element.scrollHeight - element.scrollTop - element.clientHeight > 100
            followBottom.current = !away; setAwayFromBottom(away)
          }} aria-busy={loading}>
            {loading ? <div className="sl-chat__loading" role="status"><span className="sl-chat__thinking"><i /><i /><i /></span>正在打开对话</div>
              : messageError ? <div className="sl-chat__loading" role="status">暂时无法打开这段对话。<button type="button" onClick={() => sessionId && openSession(sessionId)}>重新加载</button></div>
              : <div className="sl-chat__thread" role="log" aria-label="对话消息">
                {view.map((message, index) => {
                  if (message.kind === 'project_work' && message.id && sessionId) {
                    return <ProjectNotice key={message.id} messageId={message.id} session={sessionId} notices={notices} />
                  }
                  if (message.kind === AGENT_MESSAGE_SENT) {
                    return sessionId ? <AgentMessageReceipt key={message.id} sessionId={sessionId} content={message.content} peers={peersById} /> : null
                  }
                  const groups = actions.before.get(message)
                  const activity = groups && <ActionGroups groups={groups} sessionId={sessionId} advanced={advanced} />
                  if (message.kind === 'progress') {
                    return <article key={message.id} data-message-id={message.id} className="sl-chat__turn sl-chat__turn--assistant is-progress" aria-label={`${agentName} 的进展`}>
                      {activity}
                      <div className="sl-chat__update">{message.content}</div>
                      {message.stopped && <span className="sl-chat__stopped" role="status"><CircleStop size={15} aria-hidden="true" />你已停止生成</span>}
                    </article>
                  }
                  const turn = message.stopped ? null : questionTurn(message)
                  /* 手机端：点气泡直接进全屏阅读。流式中的回复先不开放，避免点开时内容还在长；
                     气泡里的链接 / 按钮 / 输入控件和文本选择由 canExpandBubble 让行。 */
                  const expandable = narrow && Boolean(message.content) && !message.streaming
                  const expand = expandable
                    ? (event: ReactMouseEvent<HTMLElement>) => {
                        if (canExpandBubble(event)) openReader(message, index, event.currentTarget)
                      }
                    : undefined
                  const messageKey = message.replyTo != null ? `reply-${message.replyTo}` : message.id ?? `live-${index}`
                  return <article key={messageKey} data-message-id={message.id} className={`sl-chat__turn sl-chat__turn--${message.role}${original && original.id === sessionId && message.id === original.message ? ' is-history-target' : ''}`} aria-label={message.role === 'user' ? '你的消息' : `${agentName} 的回复`}>
                    {activity}
                    {advanced && message.role === 'assistant' && <ReplyProgress message={message}
                      activeTools={message.streaming ? live?.activeTools : undefined} />}
                    {message.role === 'user' ? <div className={`sl-chat__bubble${expandable ? ' is-expandable' : ''}`} onClick={expand} title={expandable ? '点按全屏查看' : undefined} tabIndex={expandable ? -1 : undefined}>
                      <ChatAttachmentPreviews attachments={message.attachments} sessionId={sessionId} messageId={message.id} />{message.content}
                    </div> :
                      <div className={`sl-chat__answer${expandable ? ' is-expandable' : ''}`} onClick={expand} title={expandable ? '点按全屏查看' : undefined} tabIndex={expandable ? -1 : undefined}>
                        {turn ? <>{turn.before && <ChatMarkdown content={turn.before} />}<UserQuestionCard key={JSON.stringify(turn.question)} question={turn.question} active={!busy && !creating && !loading && !live?.error && index === latestTurn} onAnswer={sendText} />{turn.after && <ChatMarkdown content={turn.after} />}</>
                          : message.streaming ? message.content ? <div className="sl-chat__stream">{message.content}</div> : advanced || groups ? null : <span className="sl-chat__thinking" aria-hidden="true"><i /><i /><i /></span>
                          : <ChatMarkdown content={message.content} />}
                      </div>}
                    {message.role === 'assistant' && message.id && !message.streaming &&
                      changes.byReply.get(message.id)?.map(card =>
                        <ChatChangeCard key={card.id + card.artifactHash + card.status} card={card} refresh={changes.refresh} />)}
                    {!temporaryActive && title && message.role === 'assistant' && !message.streaming &&
                      message.trace?.some(segment => segment.type === 'tool' && ['search_conversations', 'read_conversation', 'reference_conversation'].includes(segment.name ?? '')) &&
                      <button className="sl-chat__history-link" onClick={() => setLookup({ key: draftKey, query: '' })}><History size={14} />查看本对话的查阅记录与引用</button>}
                    {message.stopped && <span className="sl-chat__stopped" role="status">
                      <CircleStop size={15} aria-hidden="true" />你已停止生成
                    </span>}
                    {((message.role === 'assistant' && message.content && !message.streaming) || (message.id && !message.streaming && !busy && !isBackgroundReply(message))) && (
                      <div className="sl-chat__message-actions sl-history-actions">
                        {message.role === 'assistant' && message.content && !message.streaming && (
                          <button type="button" className="sl-chat__icon" aria-label={copied === index ? '已复制回复' : '复制回复'} title={copied === index ? '已复制' : '复制回复'} onClick={() => void copy(message.content, index)}>{copied === index ? <Check size={14} /> : <Copy size={14} />}</button>
                        )}
                        {message.id && !message.streaming && !busy && !isBackgroundReply(message) && (
                          message.role === 'user'
                            ? <button type="button" disabled={creating} onClick={() => void messageAction('rewind', message, index)}>回退重发</button>
                            : <><button type="button" disabled={creating} onClick={() => void messageAction('branch', message, index)}>从这里分支</button>
                              {!title?.memoryOff && <button type="button" disabled={creating} onClick={() => void messageAction('sources', message, index)}>回答依据</button>}</>
                        )}
                      </div>
                    )}
                    {evidence?.session === sessionId && evidence?.message === message.id && evidence &&
                      <aside className="sl-evidence"><strong>请求中提供的记忆与经验</strong>
                        <p>经验来源按实际提交记录列出。请求摘录仅在留存时显示，无法确认模型是否采纳。</p>
                        {evidence.sections.map((section, i) => <pre key={i} className="scrollbar-slim">{section}</pre>)}
                        {!evidence.sections.length && <p>未找到已留存的标记段落。</p>}
                        <a href={'#/multi-agent/' + encodeURIComponent(selectedAgentId || CORE_AGENT_ID)}>前往成员详情审阅经验</a>
                      </aside>}
                  </article>
                })}
              </div>}
          </div>}
          <div className="sl-chat__composearea">
            {awayFromBottom && !empty && <button type="button" className="sl-chat__jump" aria-label="回到最新消息" onClick={scrollToBottom}><ArrowDown size={15} /><span>最新消息</span></button>}
            {toast && (
              <div className={`sl-chat__toast${toast.includes('失败') || toast.includes('错误') ? ' is-error' : ''}`} role="status">
                <span>{toast}</span>
                {activeToastAction && (
                  <button
                    type="button"
                    className="sl-chat__toast-action"
                    onClick={() => {
                      const run = activeToastAction.onClick
                      setToast(null)
                      setToastAction(null)
                      run()
                    }}
                  >
                    {activeToastAction.label}
                  </button>
                )}
                <button type="button" className="sl-chat__toast-close" aria-label="关闭提示" onClick={() => { setToast(null); setToastAction(null) }}>
                  <X size={14} />
                </button>
              </div>
            )}
            {changes.progress && (changes.progress.mode === 'INTERACTIVE' ? <button type="button" className="sl-code-progress"
              onClick={() => enterCoding(changes.progress?.repositoryId, changes.progress?.id)}>
              <AppIcon name="code" size={15} /> 编程 · {codingStatus(changes.progress)}
              <AppIcon name="chevron-right" size={14} />
            </button> : <span className="sl-code-progress" role="status">
              <AppIcon name="code" size={15} /> 编程 · {codingStatus(changes.progress)}
            </span>)}
            <ComposerActivity key={sessionId} agentName={agentName} avatar={avatarBadge} live={live} />
            <form className={`sl-chat__composer${busy ? ' is-busy' : ''}`} onSubmit={event => { event.preventDefault(); void sendText(text, files) }}>
              {files.length > 0 && <ul className="sl-chat__attachments" aria-label="待发送附件">
                {files.map((file, index) => <li className="sl-chat__attachment" key={index}>
                  <AttachmentLabel attachment={chatAttachmentInfo(file)} />
                  <button type="button" aria-label={`移除附件 ${file.name}`} title="移除附件" disabled={creating || uploadingAttachments}
                    onClick={() => setAttachmentDrafts(current => writeAttachmentDraft(current, draftKey,
                      (current[draftKey] ?? NO_FILES).filter((_, i) => i !== index)))}><X size={14} /></button>
                </li>)}
              </ul>}
              <textarea ref={taRef} className="scrollbar-slim" rows={1} value={text} onChange={event => setText(event.target.value)}
                onKeyDown={event => {
                  if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing && event.keyCode !== 229 && !narrow) {
                    event.preventDefault(); void sendText(text, files)
                  }
                }} placeholder={composerPlaceholder} aria-label={`给 ${agentName} 发消息`} disabled={composerDisabled} />
              <div className="sl-chat__composerbar">
                <div className="sl-chat__compose-left">
                  {!occluded && (
                    <input ref={fileRef} type="file" accept={chatAttachmentAccept} multiple hidden
                      onChange={event => { addFiles(event.currentTarget.files); event.currentTarget.value = '' }} />
                  )}
                  <button type="button" className="sl-chat__attach" aria-label="添加附件"
                    title={`添加附件（${chatAttachmentFormats}）`} disabled={busy || creating || loading || messageError || files.length >= chatAttachmentMaxFiles}
                    onClick={() => fileRef.current?.click()}><Paperclip size={17} aria-hidden="true" /></button>
                  <ComposerEmojiPicker key={composerDisabled ? 'disabled' : draftKey} disabled={composerDisabled} onSelect={insertEmoji} />
                  <ComposerControls key={`controls:${draftKey}`} advanced={advanced} autoCompact={autoCompact} onChange={changeControl}
                    disabled={creating || loading || !!savingMode} />
                </div>
                <div className={`sl-chat__compose-right${dictation.supported ? '' : ' without-dictation'}`}>
                <ComposerContext key={JSON.stringify([draftKey, effectiveModel?.id])} sessionId={sessionId} model={effectiveModel}
                  draft={text} hasFiles={files.length > 0} history={history} busy={busy}
                  paused={loading || settingsLoading || panelOpen || lookup?.key === draftKey || occluded} />
                <ComposerModelPicker models={settings?.models?.map(model => ({ id: model.id, name: model.name, model: model.model, efforts: model.reasoningEfforts })) ?? []}
                  value={modelId} inheritedModelId={inheritedModelId} inheritedLabel={settings?.models?.find(model => model.id === inheritedModelId)?.name?.trim() || '跟随 Agent'}
                  effort={supportedEffort} onModelChange={value => { setModelId(value); setReasoningEffort(undefined) }} onEffortChange={setReasoningEffort}
                  disabled={busy || creating || loading} loading={settingsLoading} error={settingsError} onRetry={() => { setSettingsLoading(true); reloadSettings() }} />
                {dictation.supported && <button type="button" className={`sl-chat__dictate${dictation.listening ? ' is-listening' : ''}`} title={dictation.listening ? '结束听写' : '语音输入'} aria-label={dictation.listening ? '结束听写' : '语音输入'} aria-pressed={dictation.listening} disabled={creating || loading || messageError} onClick={toggleDictation}><AppIcon name="microphone" /></button>}
                {busy && !uploadingAttachments && <button
                  type="button"
                  className="sl-chat__send is-stop"
                  title={live?.stopping ? '正在停止回复' : '停止回复'}
                  aria-label={live?.stopping ? '正在停止回复' : '停止回复'}
                  disabled={live?.stopping || live?.userMessageId == null}
                  onClick={() => sessionId && stopChat(sessionId)}
                ><AppIcon name="stop" size={14} /></button>}
                {!busy && !text.trim() && !files.length && dictation.supported
                  ? <button type="button" className={`sl-chat__send${dictation.listening ? ' is-listening' : ''}`} title={dictation.listening ? '结束听写' : '语音输入'} aria-label={dictation.listening ? '结束听写' : '语音输入'} disabled={creating || loading || messageError} onClick={toggleDictation}><AppIcon name={dictation.listening ? 'stop' : 'dictation'} size={dictation.listening ? 12 : 16} /></button>
                  : <button
                    type="submit"
                    className="sl-chat__send"
                    title={busy ? '发送到当前任务' : '发送消息'}
                    aria-label="发送消息"
                    disabled={(!text.trim() && !files.length) || creating || loading || messageError || (busy && (files.length > 0 || live?.stopping || live?.userMessageId == null))}
                  ><AppIcon name="arrow-up" /></button>}
                </div>
              </div>
            </form>
          </div>
        </div>
        </>)}
      </main>

      {actionDialog}
      {!occluded && clearConfirm && (
        <ConfirmDialog
          id="rukksh-clear-history-confirm"
          title="清空历史对话"
          description={
            <>
              确定要清空与「<strong>{clearConfirm.agentName}</strong>」的全部 {clearConfirm.clearableCount} 条历史对话吗？
              所有消息、附件与未发送草稿都将永久删除，无法恢复。
            </>
          }
          note={
            clearConfirm.runningCount > 0
              ? `另有 ${clearConfirm.runningCount} 条正在回复中的对话会被保留，不受本次清空影响。`
              : '已执行的外部操作与已保存的个人记忆不会被撤销。'
          }
          cancelLabel="取消"
          confirmLabel="确认清空"
          busyLabel="正在清空…"
          busy={clearingHistory}
          onCancel={closeClearHistoryConfirm}
          onConfirm={() => { void confirmClearHistory() }}
        />
      )}
      {!occluded && searchOpen && <HomeSearch
        sessions={sessions} groups={groupChats.groups} projects={projects} peers={peers}
        creating={creating}
        onClose={() => {
          setSearchOpen(false)
          if (narrow) requestAnimationFrame(() => menuRef.current?.focus({ preventScroll: true }))
        }}
        onSelect={target => {
          setSearchOpen(false)
          switch (target.kind) {
            case 'new': newChat(); break
            case 'session': openSession(target.id); break
            case 'group': selectGroup(target.id); break
            case 'agent': selectAgent(target.id === CORE_AGENT_ID ? null : target.id); break
            case 'dashboard': openDashboard(target.id); break
          }
        }}
      />}
      {!occluded && createProjectOpen && (
        <HomeCreateProjectDialog
          onCreated={created => {
            setProjects(prev => [created, ...prev.filter(p => p.id !== created.id)])
            setCreateProjectOpen(false)
            startNewChatInProject(created.id)
            setToast(`已创建项目「${created.name}」`)
          }}
          onClose={() => setCreateProjectOpen(false)}
        />
      )}
      {!occluded && renamingSession && (
        <HomeRenameSessionDialog
          key={renamingSession.id}
          session={renamingSession}
          onSave={nextTitle => handleSaveSessionRename(renamingSession, nextTitle)}
          onClose={() => setRenamingSession(null)}
        />
      )}
      {!occluded && createAgentOpen && (
        <HomeCreateDialog
          onCreated={peer => {
            if (peersLoading || peersError) { setPeersLoading(true); reloadPeers() }
            else peersVersion.current++
            setPeers(prev => sortAgentPeers([...prev.filter(p => p.id !== peer.id), peer]))
            setCreateAgentOpen(false)
            selectAgent(peer.id)
            requestAnimationFrame(() => taRef.current?.focus())
          }}
          onClose={() => setCreateAgentOpen(false)}
        />
      )}
      {groupModal && (
        <GroupConfigModal
          occluded={occluded}
          key={groupModal.mode === 'create' ? `new:${groupModal.defaultProject}` : groupModal.group.id}
          title={groupModal.mode === 'create' ? '新建群聊' : '编辑群聊配置'}
          initial={groupModal.mode === 'create' ? null : groupModal.group}
          defaultProject={groupModal.mode === 'create' ? groupModal.defaultProject : ''}
          peers={peers}
          projects={projects}
          models={modalModels}
          deleteDisabled={groupModal.mode === 'edit' ? groupChats.isGroupLocked(groupModal.group) : false}
          onDelete={groupModal.mode === 'edit' ? handleDeleteGroup : undefined}
          onClose={() => setGroupModal(null)}
          onSubmit={async payload => {
            if (groupModal.mode === 'create') {
              const created = await groupChats.createNewGroup(payload)
              if (created) {
                setGroupModal(null)
                selectGroup(created.id)
              }
            } else {
              const updated = await groupChats.updateExistingGroup(groupModal.group.id, payload)
              if (updated) setGroupModal(null)
            }
          }}
        />
      )}

      {/* 手机端气泡的全屏阅读层：铺满视口、独立滚动，关闭后焦点回到被点开的那只气泡。
          挂到 body 上，避免被会话页的 overflow 与层叠上下文裁掉。 */}
      {!occluded && reader && createPortal(
        <section
          ref={readerRef}
          className="rukksh-surface sl-chat__reader"
          role="dialog"
          aria-modal="true"
          aria-labelledby="sl-chat-reader-title"
        >
          <header className="sl-chat__reader-head">
            <button
              ref={readerCloseRef}
              type="button"
              className="sl-chat__icon"
              aria-label="收起全屏视图"
              title="收起全屏视图"
              onClick={closeReader}
            >
              <ChevronDown size={20} />
            </button>
            <span id="sl-chat-reader-title" className="sl-chat__reader-title">
              {reader.message.role === 'user' ? '你的消息' : `${agentName} 的回复`}
            </span>
            <button
              type="button"
              className="sl-chat__icon"
              aria-label={copied === reader.index ? '已复制全文' : '复制全文'}
              title={copied === reader.index ? '已复制' : '复制全文'}
              onClick={() => void copy(reader.message.content, reader.index)}
            >
              {copied === reader.index ? <Check size={17} /> : <Copy size={17} />}
            </button>
          </header>
          <div className="sl-chat__reader-scroll scrollbar-slim">
            <div className={`sl-chat__reader-body${reader.message.role === 'user' ? ' is-user' : ''}`}>
              {reader.message.role === 'user'
                ? <><ChatAttachmentPreviews attachments={reader.message.attachments} sessionId={sessionId} messageId={reader.message.id} />
                  <p className="sl-chat__reader-text">{reader.message.content}</p></>
                : <div className="sl-chat__reader-markdown"><ChatMarkdown content={reader.message.content} /></div>}
            </div>
          </div>
        </section>,
        document.body,
      )}
    </div>
  )
}
