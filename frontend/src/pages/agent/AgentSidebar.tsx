import { useEffect, useMemo, useRef, useState, type MouseEvent as ReactMouseEvent, type ReactNode, type RefObject } from 'react'
import {
  Archive,
  Bot,
  Check,
  Folder,
  FolderOpen,
  FolderPlus,
  Grid2x2Plus,
  LayoutGrid,
  LayoutList,
  LoaderCircle,
  PanelLeft,
  Pin,
  Plus,
  RefreshCw,
  Search,
  SquarePen,
  Star,
  Trash2,
  UsersRound,
  X,
} from 'lucide-react'
import type { MaPeer, Project, SessionItem } from '../../api/client'
import type { GroupView } from '../../api/groups'
import { CORE_AGENT_ID, isCodingAgent } from '../../api/agentRuntime'
import { useSiteSettings } from '../../site/siteStore'
import LiveAgentAvatar, { type AvatarActivity } from '../../components/LiveAgentAvatar'
import { chatScope } from '../../components/agentExpressions'
import GroupAvatar from './GroupAvatar'
import ProjectSessionMenu from './ProjectSessionMenu'
import {
  activeSidebarSessions,
  pinnedSidebarSessions,
  recentSidebarSessions,
  sessionsByProject,
  visibleSidebarProjects,
  type SidebarView,
} from './sidebarView'
import './agentSidebar.css'

export type AgentPreview = { sessionId: string; lastInteractionAt: number; text?: string; unread?: boolean; running?: boolean }

type CreateKind = 'agent' | 'group' | 'project'

type Props = {
  sidebarView: SidebarView
  delayHeadActions?: boolean
  mainAgent: MaPeer | null
  agents: MaPeer[]
  groups: GroupView[]
  projects: Project[]
  sessions: SessionItem[]
  sessionsError: boolean
  activeMode: 'agent' | 'group'
  selectedAgentId: string | null
  selectedGroupId: string | null
  currentProjectId: string | null
  previews: Record<string, AgentPreview>
  sessionId: string | null
  avatarActivity: AvatarActivity
  loading: boolean
  error: boolean
  groupsLoading: boolean
  groupsError: boolean
  isGroupRunning: (group: GroupView) => boolean
  isGroupLocked: (group: GroupView) => boolean
  isSessionRunning: (session: SessionItem) => boolean
  isSessionBusy: (sessionId: string) => boolean
  disabled: boolean
  narrow: boolean
  sidebarOpen: boolean
  occluded: boolean
  searchOpen: boolean
  disableGroup: boolean
  userSlot?: ReactNode
  onChangeSidebarView: (view: SidebarView) => void
  onOpenDashboard: () => void
  onOpenSearch: () => void
  onCreate: (kind: CreateKind) => void
  onSelectAgent: (id: string | null) => void
  onSelectGroup: (id: string) => void
  onSelectSession: (id: string) => void
  onNewChat: () => void
  onNewProjectChat: (projectId: string) => void
  onTogglePinSession: (session: SessionItem) => void
  onRenameSession: (session: SessionItem) => void
  onMoveSessionToProject: (session: SessionItem, projectId: string) => void
  onRemoveSessionFromProject: (session: SessionItem) => void
  onArchiveSession: (session: SessionItem) => void
  onDeleteSession: (session: SessionItem) => void
  onDeleteGroup: (group: GroupView) => void
  onReload: () => void
  onReloadGroups: () => void
  onReloadSessions: () => void
  onClose: () => void
}

const VIEW_OPTIONS: ReadonlyArray<{ value: SidebarView; label: string; icon: typeof Bot }> = [
  { value: 'agent', label: 'Agent 视图', icon: Bot },
  { value: 'agent-minimal', label: 'Agent 极简视图', icon: PanelLeft },
  { value: 'project', label: '项目视图', icon: Folder },
]

function viewLabel(view: SidebarView): string {
  return VIEW_OPTIONS.find(option => option.value === view)?.label ?? 'Agent 视图'
}

function ViewMenu({
  sidebarView,
  variant = 'head',
  triggerRef,
  onChange,
}: {
  sidebarView: SidebarView
  variant?: 'head' | 'rail'
  triggerRef: RefObject<HTMLButtonElement | null>
  onChange: (view: SidebarView, fromKeyboard: boolean) => void
}) {
  const [initialItem, setInitialItem] = useState<SidebarView | null>(null)
  const open = initialItem !== null
  const root = useRef<HTMLDivElement>(null)
  const itemRefs = useRef<Record<SidebarView, HTMLButtonElement | null>>({
    agent: null,
    'agent-minimal': null,
    project: null,
  })

  useEffect(() => {
    if (!open) return
    const dismiss = (event: Event) => {
      if (!root.current?.contains(event.target as Node)) setInitialItem(null)
    }
    document.addEventListener('pointerdown', dismiss)
    document.addEventListener('focusin', dismiss)
    return () => {
      document.removeEventListener('pointerdown', dismiss)
      document.removeEventListener('focusin', dismiss)
    }
  }, [open])

  function close(restoreFocus = true) {
    setInitialItem(null)
    if (restoreFocus) triggerRef.current?.focus({ preventScroll: true })
  }

  return (
    <div
      className="relative flex"
      ref={root}
      onKeyDown={event => {
        if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
          event.preventDefault()
          if (!open) {
            setInitialItem(event.key === 'ArrowUp' ? VIEW_OPTIONS[VIEW_OPTIONS.length - 1].value : VIEW_OPTIONS[0].value)
            return
          }
          const currentIndex = VIEW_OPTIONS.findIndex(option => itemRefs.current[option.value] === event.target)
          const delta = event.key === 'ArrowDown' ? 1 : -1
          const nextIndex = currentIndex < 0 ? 0 : (currentIndex + delta + VIEW_OPTIONS.length) % VIEW_OPTIONS.length
          itemRefs.current[VIEW_OPTIONS[nextIndex].value]?.focus()
        } else if (open && (event.key === 'Escape' || event.key === 'Tab')) {
          if (event.key === 'Escape') event.preventDefault()
          close()
        }
      }}
    >
      <button
        ref={triggerRef}
        type="button"
        className={variant === 'rail' ? 'sl-rail__tool' : 'sl-agents__round'}
        aria-label="切换视图"
        title={`切换视图（当前：${viewLabel(sidebarView)}）`}
        aria-haspopup="menu"
        aria-expanded={open}
        aria-controls={open ? 'sl-view-menu' : undefined}
        onClick={() => setInitialItem(open ? null : sidebarView)}
      >
        {variant === 'rail' ? <PanelLeft size={18} strokeWidth={1.7} /> : <LayoutList size={17} />}
      </button>
      {open && (
        <div
          id="sl-view-menu"
          role="menu"
          aria-label="侧边栏视图"
          className={`sl-agents__view-menu${variant === 'rail' ? ' sl-agents__view-menu--rail' : ''}`}
        >
          {VIEW_OPTIONS.map(({ value, label, icon: Icon }) => (
            <button
              key={value}
              ref={el => { itemRefs.current[value] = el }}
              type="button"
              role="menuitemradio"
              aria-checked={sidebarView === value}
              tabIndex={-1}
              autoFocus={initialItem === value}
              className={sidebarView === value ? 'is-selected' : undefined}
              onClick={event => {
                const fromKeyboard = event.detail === 0
                close(fromKeyboard)
                onChange(value, fromKeyboard)
              }}
            >
              <Icon size={16} aria-hidden="true" />
              <span>{label}</span>
              {sidebarView === value && <Check size={14} className="sl-agents__menu-check" aria-hidden="true" />}
            </button>
          ))}
        </div>
      )}
    </div>
  )
}

function CreateMenu({
  includeProject,
  disableGroup,
  variant = 'head',
  onCreate,
}: {
  includeProject: boolean
  disableGroup: boolean
  variant?: 'head' | 'rail'
  onCreate: (kind: CreateKind) => void
}) {
  const [initialItem, setInitialItem] = useState<CreateKind | null>(null)
  const open = initialItem !== null
  const root = useRef<HTMLDivElement>(null)
  const trigger = useRef<HTMLButtonElement>(null)
  const project = useRef<HTMLButtonElement>(null)
  const agent = useRef<HTMLButtonElement>(null)
  const group = useRef<HTMLButtonElement>(null)

  const order: CreateKind[] = includeProject ? ['project', 'agent', 'group'] : ['agent', 'group']
  const enabledOrder = order.filter(kind => kind !== 'group' || !disableGroup)
  const refOf = (kind: CreateKind) => kind === 'project' ? project : kind === 'agent' ? agent : group

  useEffect(() => {
    if (!open) return
    const dismiss = (event: Event) => {
      if (!root.current?.contains(event.target as Node)) setInitialItem(null)
    }
    document.addEventListener('pointerdown', dismiss)
    document.addEventListener('focusin', dismiss)
    return () => {
      document.removeEventListener('pointerdown', dismiss)
      document.removeEventListener('focusin', dismiss)
    }
  }, [open])

  function close() {
    setInitialItem(null)
    trigger.current?.focus({ preventScroll: true })
  }

  return (
    <div className="relative flex" ref={root} onKeyDown={event => {
      if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
        event.preventDefault()
        if (!open) {
          setInitialItem(event.key === 'ArrowUp' ? enabledOrder.at(-1) ?? 'agent' : enabledOrder[0] ?? 'agent')
          return
        }
        const currentIndex = enabledOrder.findIndex(kind => refOf(kind).current === event.target)
        const delta = event.key === 'ArrowDown' ? 1 : -1
        const nextIndex = currentIndex < 0 ? 0 : (currentIndex + delta + enabledOrder.length) % enabledOrder.length
        refOf(enabledOrder[nextIndex]).current?.focus()
      } else if (open && (event.key === 'Escape' || event.key === 'Tab')) {
        if (event.key === 'Escape') event.preventDefault()
        close()
      }
    }}>
      <button
        ref={trigger}
        type="button"
        className={variant === 'rail' ? 'sl-rail__tool' : 'sl-agents__round'}
        aria-label="新建"
        title="新建"
        aria-haspopup="menu"
        aria-expanded={open}
        aria-controls={open ? 'sl-create-menu' : undefined}
        onClick={() => setInitialItem(open ? null : enabledOrder[0] ?? 'agent')}
      >
        <Plus size={variant === 'rail' ? 19 : 21} strokeWidth={variant === 'rail' ? 1.7 : 2} />
      </button>
      {open && (
        <div
          id="sl-create-menu"
          role="menu"
          aria-label="新建"
          className={`sl-agents__create-menu${variant === 'rail' ? ' sl-agents__create-menu--rail' : ''}`}
        >
          {includeProject && (
            <button ref={project} type="button" role="menuitem" tabIndex={-1} autoFocus={initialItem === 'project'}
              onClick={() => { close(); onCreate('project') }}>
              <FolderPlus size={17} aria-hidden="true" />新建项目
            </button>
          )}
          <button ref={agent} type="button" role="menuitem" tabIndex={-1} autoFocus={initialItem === 'agent'}
            onClick={() => { close(); onCreate('agent') }}>
            <Bot size={17} aria-hidden="true" />新建 Agent
          </button>
          <button ref={group} type="button" role="menuitem" tabIndex={-1} autoFocus={initialItem === 'group'} disabled={disableGroup}
            onClick={() => { close(); onCreate('group') }}>
            <UsersRound size={17} aria-hidden="true" />新建群聊
          </button>
        </div>
      )}
    </div>
  )
}

function previewText(preview: AgentPreview | undefined, peer?: MaPeer | null): string {
  if (preview?.running) return '正在回复…'
  return preview?.text?.trim() || (peer && isCodingAgent(peer) ? '打开编程工作台' : peer?.note?.trim() || peer?.role?.trim() || '开始聊聊')
}

function groupPreviewText(group: GroupView, running: boolean, projectName?: string): string {
  if (running) return '正在讨论…'
  if (projectName) return `${projectName} · ${group.messageCount} 条`
  const names = group.members.map(m => m.name).join('、')
  if (names) return `${names} · ${group.messageCount} 条`
  return `${group.messageCount} 条消息`
}

function sessionLabel(session: SessionItem): string {
  return session.title?.trim() || '新对话'
}

function ProjectSessionRow({
  session,
  variant,
  active,
  running,
  busy,
  disabled,
  menuOpen,
  tooltip,
  showStaticPin,
  onSelect,
  onTogglePin,
  onArchive,
  onContextMenu,
}: {
  session: SessionItem
  variant: 'session' | 'child'
  active: boolean
  running: boolean
  busy: boolean
  disabled: boolean
  menuOpen: boolean
  tooltip: string
  showStaticPin?: boolean
  onSelect: () => void
  onTogglePin: () => void
  onArchive: () => void
  onContextMenu: (event: ReactMouseEvent<HTMLDivElement>) => void
}) {
  const label = sessionLabel(session)
  const pinned = Boolean(session.pinned)
  const rowClasses = [
    'sl-projnav__item-row',
    variant === 'child' ? 'is-child' : '',
    active ? 'is-active' : '',
    menuOpen ? 'is-menu-open' : '',
    pinned ? 'is-pinned' : '',
  ].filter(Boolean).join(' ')

  return (
    <div className={rowClasses} onContextMenu={onContextMenu}>
      <button
        type="button"
        disabled={disabled}
        className={`${variant === 'child' ? 'sl-projnav__child' : 'sl-projnav__session'}${active ? ' is-active' : ''}`}
        aria-current={active ? 'page' : undefined}
        title={tooltip}
        onClick={onSelect}
      >
        <span className="sl-projnav__label">{label}</span>
        {showStaticPin && pinned && (
          <Pin size={12} strokeWidth={1.85} className="sl-projnav__pin-mark" aria-hidden="true" />
        )}
        {(running || session.unread) && (
          <i
            className={`sl-projnav__dot${running ? ' is-running' : ''}`}
            aria-label={running ? '正在回复' : '未读消息'}
          />
        )}
      </button>
      <div className="sl-projnav__row-actions">
        <button
          type="button"
          className={`sl-projnav__row-action${pinned ? ' is-pinned' : ''}`}
          aria-label={pinned ? `取消置顶 ${label}` : `置顶 ${label}`}
          aria-pressed={pinned}
          title={pinned ? '取消置顶' : '置顶'}
          disabled={disabled || busy}
          onClick={onTogglePin}
        >
          <Pin size={13.5} strokeWidth={1.85} fill={pinned ? 'currentColor' : 'none'} aria-hidden="true" />
        </button>
        <button
          type="button"
          className="sl-projnav__row-action"
          aria-label={`归档 ${label}`}
          title={running ? '正在回复中，请先停止后再归档' : '归档'}
          disabled={disabled || busy || running}
          onClick={onArchive}
        >
          <Archive size={13.5} strokeWidth={1.85} aria-hidden="true" />
        </button>
      </div>
    </div>
  )
}

/** The sidebar supports both Agent view (Agents + Group Chats) and Codex-style Project view. */
export default function AgentSidebar({
  sidebarView,
  delayHeadActions,
  mainAgent,
  agents,
  groups,
  projects,
  sessions,
  sessionsError,
  activeMode,
  selectedAgentId,
  selectedGroupId,
  currentProjectId,
  previews,
  sessionId,
  avatarActivity,
  loading,
  error,
  groupsLoading,
  groupsError,
  isGroupRunning,
  isGroupLocked,
  isSessionRunning,
  isSessionBusy,
  disabled,
  narrow,
  sidebarOpen,
  occluded,
  searchOpen,
  disableGroup,
  userSlot,
  onChangeSidebarView,
  onOpenDashboard,
  onOpenSearch,
  onCreate,
  onSelectAgent,
  onSelectGroup,
  onSelectSession,
  onNewChat,
  onNewProjectChat,
  onTogglePinSession,
  onRenameSession,
  onMoveSessionToProject,
  onRemoveSessionFromProject,
  onArchiveSession,
  onDeleteSession,
  onDeleteGroup,
  onReload,
  onReloadGroups,
  onReloadSessions,
  onClose,
}: Props) {
  const site = useSiteSettings()
  const [expandedProjects, setExpandedProjects] = useState<Set<string>>(() => new Set())
  const [contextMenu, setContextMenu] = useState<{ sessionId: string; rowKey: string; x: number; y: number } | null>(null)
  const viewTriggerRef = useRef<HTMLButtonElement>(null)
  const restoreViewFocusRef = useRef(false)
  const isRail = sidebarView === 'agent-minimal'

  useEffect(() => {
    if (!restoreViewFocusRef.current) return
    restoreViewFocusRef.current = false
    viewTriggerRef.current?.focus({ preventScroll: true })
  }, [isRail])

  function handleViewChange(next: SidebarView, fromKeyboard: boolean) {
    if ((next === 'agent-minimal') !== isRail && fromKeyboard) {
      restoreViewFocusRef.current = true
    }
    onChangeSidebarView(next)
  }

  const mainName = mainAgent?.name || site.name
  const mainPreview = previews[CORE_AGENT_ID]
  const mainSelected = activeMode === 'agent' && selectedAgentId === null
  function motion(selected: boolean, preview?: AgentPreview) {
    const id = selected ? sessionId : preview?.sessionId
    const activity: AvatarActivity = selected ? avatarActivity
      : preview?.running ? 'thinking' : preview?.unread ? 'notify' : 'idle'
    return { scope: id ? chatScope(id) : null, activity, animateIdle: selected, direction: 'right' as const }
  }
  const conversations = [
    ...agents.map(agent => ({ agent, lastInteractionAt: previews[agent.id]?.lastInteractionAt ?? 0 })),
    ...groups.map(group => ({ group, lastInteractionAt: group.lastInteractionAt ?? group.updatedAt ?? group.createdAt ?? 0 })),
  ].sort((a, b) => b.lastInteractionAt - a.lastInteractionAt)
  const projectById = useMemo(() => new Map(projects.map(p => [p.id, p.name])), [projects])
  const shownProjects = useMemo(() => visibleSidebarProjects(projects, currentProjectId), [projects, currentProjectId])
  const activeSessions = useMemo(() => activeSidebarSessions(sessions), [sessions])
  const pinnedSessions = useMemo(() => pinnedSidebarSessions(activeSessions), [activeSessions])
  const recentUnpinnedSessions = useMemo(() => recentSidebarSessions(activeSessions), [activeSessions])
  const projectSessionsMap = useMemo(() => sessionsByProject(activeSessions), [activeSessions])

  const activeMenuSession = contextMenu && sidebarView === 'project' && sidebarOpen && !occluded
    ? activeSessions.find(s => s.id === contextMenu.sessionId) ?? null
    : null

  function toggleProject(id: string) {
    setExpandedProjects(prev => {
      const next = new Set(prev)
      if (next.has(id)) next.delete(id)
      else next.add(id)
      return next
    })
  }

  function startProjectChat(projectId: string) {
    setExpandedProjects(prev => {
      if (prev.has(projectId)) return prev
      const next = new Set(prev)
      next.add(projectId)
      return next
    })
    onNewProjectChat(projectId)
  }

  function openSessionContextMenu(event: ReactMouseEvent<HTMLDivElement>, session: SessionItem, rowKey: string) {
    event.preventDefault()
    event.stopPropagation()
    setContextMenu({ sessionId: session.id, rowKey, x: event.clientX, y: event.clientY })
  }

  function moveSessionToProject(session: SessionItem, projectId: string) {
    setExpandedProjects(prev => {
      if (prev.has(projectId)) return prev
      const next = new Set(prev)
      next.add(projectId)
      return next
    })
    onMoveSessionToProject(session, projectId)
  }

  if (isRail) {
    const mainTitle = mainPreview?.running
      ? `${mainName} · 正在回复`
      : mainPreview?.unread
        ? `${mainName} · 有新消息`
        : mainName
    return (
      <div className="sl-rail">
        <div className="sl-rail__top" data-tauri-drag-region>
          <button
            type="button"
            className={`sl-rail__primary${mainSelected ? ' is-active' : ''}`}
            disabled={disabled}
            aria-pressed={mainSelected}
            aria-label={`与主 Agent ${mainName} 对话`}
            aria-description={mainPreview?.running ? '正在回复' : mainPreview?.unread ? '有新消息' : undefined}
            title={mainTitle}
            onClick={() => onSelectAgent(null)}
          >
            <span className="sl-rail__primary-picture">
              <LiveAgentAvatar agentId={CORE_AGENT_ID} avatar={mainAgent?.avatar} size={38} {...motion(mainSelected, mainPreview)} />
              <span className="sl-rail__primary-badge" aria-hidden="true">
                {mainPreview?.running
                  ? <LoaderCircle size={10} strokeWidth={3} className="motion-safe:animate-spin" />
                  : <Star size={9} fill="currentColor" />}
              </span>
              {mainPreview?.unread && !mainPreview.running && (
                <span className="sl-rail__unread" aria-hidden="true" />
              )}
            </span>
          </button>
        </div>

        <hr className="sl-rail__divider" aria-hidden="true" />

        <nav className="sl-rail__list scrollbar-slim" aria-label="智能体与群聊">
          {error && (
            <button
              type="button"
              className="sl-rail__status"
              role="status"
              aria-label="暂时无法更新 Agent 列表，点击重试"
              title="暂时无法更新 Agent 列表，点击重试"
              onClick={onReload}
            >
              <RefreshCw size={15} aria-hidden="true" />
            </button>
          )}
          {groupsError && (
            <button
              type="button"
              className="sl-rail__status"
              role="status"
              aria-label="暂时无法更新群聊列表，点击重试"
              title="暂时无法更新群聊列表，点击重试"
              onClick={onReloadGroups}
            >
              <RefreshCw size={15} aria-hidden="true" />
            </button>
          )}
          {(loading || groupsLoading) && conversations.length === 0 && (
            <span className="sl-rail__status" role="status" aria-label="正在加载会话">
              <LoaderCircle size={16} className="motion-safe:animate-spin" aria-hidden="true" />
            </span>
          )}
          {conversations.map(item => {
            if ('agent' in item) {
              const { agent } = item
              const preview = previews[agent.id]
              const text = previewText(preview, agent)
              const selected = activeMode === 'agent' && selectedAgentId === agent.id
              return (
                <button
                  key={`agent:${agent.id}`}
                  type="button"
                  disabled={disabled}
                  className={`sl-rail__peer${selected ? ' is-active' : ''}`}
                  aria-current={selected ? 'page' : undefined}
                  aria-label={agent.name}
                  aria-description={preview?.running ? '正在回复' : preview?.unread ? '有未读消息' : undefined}
                  title={`${agent.name} · ${text}`}
                  onClick={() => onSelectAgent(agent.id)}
                >
                  <span className="sl-agents__peer-picture">
                    <LiveAgentAvatar agentId={agent.id} avatar={agent.avatar} size={36} className="sl-agents__peer-avatar" {...motion(selected, preview)} />
                    {preview?.unread && !preview.running && <span className="sl-agents__unread" aria-hidden="true" />}
                    {preview?.running && <i className="sl-rail__running" aria-hidden="true" />}
                  </span>
                </button>
              )
            }
            const { group } = item
            const selected = activeMode === 'group' && selectedGroupId === group.id
            const running = isGroupRunning(group)
            const projectName = group.projectId ? projectById.get(group.projectId) : undefined
            const title = group.title || '未命名群聊'
            const text = groupPreviewText(group, running, projectName)
            return (
              <button
                key={`group:${group.id}`}
                type="button"
                disabled={disabled}
                className={`sl-rail__peer${selected ? ' is-active' : ''}`}
                aria-current={selected ? 'page' : undefined}
                aria-label={title}
                aria-description={running ? '正在讨论' : undefined}
                title={`${title} · ${text}`}
                onClick={() => onSelectGroup(group.id)}
              >
                <span className="sl-agents__peer-picture">
                  <GroupAvatar members={group.members} size="md" direction="right" />
                  {running && <i className="sl-rail__running" aria-hidden="true" />}
                </span>
              </button>
            )
          })}
        </nav>

        <div className="sl-rail__footer">
          <ViewMenu
            key={`view-${narrow ? 'drawer' : 'sidebar'}-rail`}
            sidebarView={sidebarView}
            variant="rail"
            triggerRef={viewTriggerRef}
            onChange={handleViewChange}
          />
          <CreateMenu
            key={`create-${narrow ? 'drawer' : 'sidebar'}-rail`}
            includeProject={false}
            disableGroup={disableGroup}
            variant="rail"
            onCreate={onCreate}
          />
          <button
            type="button"
            className="sl-rail__tool"
            aria-label="搜索"
            title="搜索"
            aria-haspopup="dialog"
            aria-expanded={searchOpen}
            aria-controls={searchOpen ? 'rukksh-home-search' : undefined}
            onClick={event => { event.currentTarget.focus({ preventScroll: true }); onOpenSearch() }}
          >
            <Search size={18} strokeWidth={1.7} />
          </button>
          <button
            type="button"
            className="sl-rail__tool"
            aria-label="Dashboard"
            title="Dashboard"
            onClick={() => { if (narrow) onClose(); onOpenDashboard() }}
          >
            <Grid2x2Plus size={18} strokeWidth={1.7} />
          </button>
          <div className="sl-agents__account sl-rail__account">{userSlot}</div>
        </div>
      </div>
    )
  }

  return <>
    <div className="sl-agents__head" data-tauri-drag-region>
      {narrow && (
        <button type="button" className="sl-agents__close" aria-label="收起会话列表" title="收起会话列表" onClick={onClose}>
          <X size={18} />
        </button>
      )}
      <div className={`sl-agents__head-actions${delayHeadActions ? ' is-waiting' : ''}`}>
        <ViewMenu
          key={`view-${narrow ? 'drawer' : 'sidebar'}-full`}
          sidebarView={sidebarView}
          triggerRef={viewTriggerRef}
          onChange={handleViewChange}
        />
        <button
          type="button"
          className="sl-agents__round"
          aria-label="搜索"
          title="搜索"
          aria-haspopup="dialog"
          aria-expanded={searchOpen}
          aria-controls={searchOpen ? 'rukksh-home-search' : undefined}
          onClick={event => { event.currentTarget.focus({ preventScroll: true }); onOpenSearch() }}
        >
          <Search size={18} />
        </button>
        <CreateMenu
          key={`${narrow ? 'drawer' : 'sidebar'}-${sidebarView}`}
          includeProject={sidebarView === 'project'}
          disableGroup={disableGroup}
          onCreate={onCreate}
        />
      </div>
    </div>

    {sidebarView === 'agent' ? <>
      <div className="sl-agents__primary-wrap">
        <button
          type="button"
          className={`sl-agents__primary${mainSelected ? ' is-active' : ''}`}
          disabled={disabled}
          aria-pressed={mainSelected}
          aria-label={`与主 Agent ${mainName} 对话`}
          aria-description={mainPreview?.running ? '正在回复' : undefined}
          onClick={() => onSelectAgent(null)}
        >
          <span className="sl-agents__primary-picture">
            <LiveAgentAvatar agentId={CORE_AGENT_ID} avatar={mainAgent?.avatar} size={56} {...motion(mainSelected, mainPreview)} />
            <span className="sl-agents__primary-badge" title="主 Agent">
              {mainPreview?.running
                ? <LoaderCircle size={12} strokeWidth={3} className="motion-safe:animate-spin" aria-hidden="true" />
                : <Star size={10} fill="currentColor" aria-hidden="true" />}
            </span>
          </span>
          <span className="sl-agents__primary-name">{mainName}</span>
          {mainPreview?.unread && !mainPreview.running && <span className="sl-agents__primary-status">有新消息</span>}
        </button>
      </div>

      <nav className="sl-agents__list scrollbar-slim" aria-label="智能体与群聊">
        {error && <div className="sl-agents__notice" role="status">暂时无法更新 Agent 列表<button type="button" onClick={onReload}>重试</button></div>}
        {groupsError && <div className="sl-agents__notice" role="status">暂时无法更新群聊列表<button type="button" onClick={onReloadGroups}>重试</button></div>}
        {(loading || groupsLoading) && conversations.length === 0 && <p className="sl-agents__empty" role="status">正在加载会话…</p>}
        {conversations.map(item => {
          if ('agent' in item) {
            const { agent } = item
            const preview = previews[agent.id]
            const text = previewText(preview, agent)
            const selected = activeMode === 'agent' && selectedAgentId === agent.id
            return (
              <button
                key={`agent:${agent.id}`}
                type="button"
                disabled={disabled}
                className={`sl-agents__peer${selected ? ' is-active' : ''}`}
                aria-current={selected ? 'page' : undefined}
                onClick={() => onSelectAgent(agent.id)}
              >
                <span className="sl-agents__peer-picture">
                  <LiveAgentAvatar agentId={agent.id} avatar={agent.avatar} size={36} className="sl-agents__peer-avatar" {...motion(selected, preview)} />
                  {preview?.unread && <span className="sl-agents__unread" aria-label="有未读消息" />}
                </span>
                <span className="sl-agents__peer-copy">
                  <span className="sl-agents__peer-name">
                    <span className="sl-agents__peer-label">{agent.name}</span>
                    {preview?.running && <i className="sl-agents__working" aria-label="正在回复" />}
                  </span>
                  <span className="sl-agents__peer-preview" title={text}>{text}</span>
                </span>
              </button>
            )
          }
          const { group } = item
          const selected = activeMode === 'group' && selectedGroupId === group.id
          const running = isGroupRunning(group)
          const locked = isGroupLocked(group)
          const projectName = group.projectId ? projectById.get(group.projectId) : undefined
          const title = group.title || '未命名群聊'
          const text = groupPreviewText(group, running, projectName)
          return (
            <div key={`group:${group.id}`} className={`sl-agents__peer-row${selected ? ' is-active' : ''}`}>
              <button
                type="button"
                disabled={disabled}
                className={`sl-agents__peer sl-agents__peer--group${selected ? ' is-active' : ''}`}
                aria-current={selected ? 'page' : undefined}
                onClick={() => onSelectGroup(group.id)}
              >
                <span className="sl-agents__peer-picture">
                  <GroupAvatar members={group.members} size="md" direction="right" />
                </span>
                <span className="sl-agents__peer-copy">
                  <span className="sl-agents__peer-name">
                    <span className="sl-agents__peer-label">{title}</span>
                    {running && <i className="sl-agents__working" aria-label="正在讨论" />}
                  </span>
                  <span className="sl-agents__peer-preview" title={text}>{text}</span>
                </span>
              </button>
              <button
                type="button"
                className="sl-agents__row-delete"
                title="删除群聊"
                aria-label={`删除群聊 ${title}`}
                disabled={disabled || locked}
                onClick={() => onDeleteGroup(group)}
              >
                <Trash2 size={14} />
              </button>
            </div>
          )
        })}
      </nav>
    </> : (
      <div className="sl-projnav">
        <div className="sl-projnav__new-wrap">
          <button
            type="button"
            className="sl-projnav__new"
            disabled={disabled}
            onClick={onNewChat}
          >
            <SquarePen size={16} strokeWidth={1.8} aria-hidden="true" />
            <span>新会话</span>
          </button>
        </div>

        <nav className="sl-projnav__scroll scrollbar-slim" aria-label="项目与最近会话">
          {pinnedSessions.length > 0 && (
            <section className="sl-projnav__section" aria-labelledby="sl-projnav-pinned-title">
              <div className="sl-projnav__section-head">
                <span id="sl-projnav-pinned-title" className="sl-projnav__section-title">已固定</span>
              </div>
              {pinnedSessions.map(session => {
                const rowKey = `pinned:${session.id}`
                const label = sessionLabel(session)
                const projectName = session.projectId ? projectById.get(session.projectId) : undefined
                return (
                  <ProjectSessionRow
                    key={rowKey}
                    session={session}
                    variant="session"
                    active={activeMode === 'agent' && session.id === sessionId}
                    running={isSessionRunning(session)}
                    busy={isSessionBusy(session.id)}
                    disabled={disabled}
                    menuOpen={activeMenuSession != null && contextMenu?.rowKey === rowKey}
                    tooltip={projectName ? `${label} · ${projectName}` : label}
                    onSelect={() => onSelectSession(session.id)}
                    onTogglePin={() => onTogglePinSession(session)}
                    onArchive={() => onArchiveSession(session)}
                    onContextMenu={event => openSessionContextMenu(event, session, rowKey)}
                  />
                )
              })}
            </section>
          )}

          <section className="sl-projnav__section" aria-labelledby="sl-projnav-projects-title">
            <div className="sl-projnav__section-head">
              <span id="sl-projnav-projects-title" className="sl-projnav__section-title">项目</span>
              <button
                type="button"
                className="sl-projnav__section-add"
                aria-label="新建项目"
                title="新建项目"
                disabled={disabled}
                onClick={() => onCreate('project')}
              >
                <Plus size={14} aria-hidden="true" />
              </button>
            </div>

            {shownProjects.length === 0 ? (
              <div className="sl-projnav__empty">
                <span>暂无项目</span>
              </div>
            ) : shownProjects.map(project => {
              const expanded = expandedProjects.has(project.id)
              const children = projectSessionsMap.get(project.id) ?? []
              const draftingHere = activeMode === 'agent' && !sessionId && currentProjectId === project.id
              return (
                <div key={project.id} className="sl-projnav__project-group">
                  <div className={`sl-projnav__project-row${draftingHere ? ' is-active' : ''}`}>
                    <button
                      type="button"
                      className="sl-projnav__project"
                      aria-expanded={expanded}
                      title={project.name}
                      onClick={() => toggleProject(project.id)}
                    >
                      {expanded
                        ? <FolderOpen size={16} strokeWidth={1.75} aria-hidden="true" />
                        : <Folder size={16} strokeWidth={1.75} aria-hidden="true" />}
                      <span className="sl-projnav__label">{project.name}</span>
                    </button>
                    <button
                      type="button"
                      className="sl-projnav__project-new"
                      aria-label={`在项目 ${project.name} 中新建会话`}
                      title={`在「${project.name}」中新建会话`}
                      disabled={disabled}
                      onClick={() => startProjectChat(project.id)}
                    >
                      <SquarePen size={14} strokeWidth={1.8} aria-hidden="true" />
                    </button>
                  </div>
                  {expanded && (
                    <div className="sl-projnav__children" role="group" aria-label={`${project.name} 的会话`}>
                      {children.length === 0 ? (
                        <button
                          type="button"
                          className="sl-projnav__child-new"
                          disabled={disabled}
                          onClick={() => startProjectChat(project.id)}
                        >
                          <Plus size={13} aria-hidden="true" />
                          <span>在此项目开始新会话</span>
                        </button>
                      ) : children.map(session => {
                        const rowKey = `project:${project.id}:${session.id}`
                        const label = sessionLabel(session)
                        return (
                          <ProjectSessionRow
                            key={rowKey}
                            session={session}
                            variant="child"
                            active={activeMode === 'agent' && session.id === sessionId}
                            running={isSessionRunning(session)}
                            busy={isSessionBusy(session.id)}
                            disabled={disabled}
                            menuOpen={activeMenuSession != null && contextMenu?.rowKey === rowKey}
                            tooltip={label}
                            showStaticPin
                            onSelect={() => onSelectSession(session.id)}
                            onTogglePin={() => onTogglePinSession(session)}
                            onArchive={() => onArchiveSession(session)}
                            onContextMenu={event => openSessionContextMenu(event, session, rowKey)}
                          />
                        )
                      })}
                    </div>
                  )}
                </div>
              )
            })}
          </section>

          <section className="sl-projnav__section" aria-labelledby="sl-projnav-recent-title">
            <div className="sl-projnav__section-head">
              <span id="sl-projnav-recent-title" className="sl-projnav__section-title">最近</span>
            </div>

            {sessionsError && (
              <div className="sl-agents__notice" role="status">
                暂时无法加载最近会话
                <button type="button" onClick={onReloadSessions}>重试</button>
              </div>
            )}
            {!sessionsError && activeSessions.length === 0 && (
              <div className="sl-projnav__empty">
                <span>还没有会话</span>
              </div>
            )}
            {!sessionsError && activeSessions.length > 0 && recentUnpinnedSessions.length === 0 && (
              <div className="sl-projnav__empty">
                <span>所有会话均已固定</span>
              </div>
            )}
            {recentUnpinnedSessions.map(session => {
              const rowKey = `recent:${session.id}`
              const label = sessionLabel(session)
              const projectName = session.projectId ? projectById.get(session.projectId) : undefined
              return (
                <ProjectSessionRow
                  key={rowKey}
                  session={session}
                  variant="session"
                  active={activeMode === 'agent' && session.id === sessionId}
                  running={isSessionRunning(session)}
                  busy={isSessionBusy(session.id)}
                  disabled={disabled}
                  menuOpen={activeMenuSession != null && contextMenu?.rowKey === rowKey}
                  tooltip={projectName ? `${label} · ${projectName}` : label}
                  onSelect={() => onSelectSession(session.id)}
                  onTogglePin={() => onTogglePinSession(session)}
                  onArchive={() => onArchiveSession(session)}
                  onContextMenu={event => openSessionContextMenu(event, session, rowKey)}
                />
              )
            })}
          </section>
        </nav>

        {activeMenuSession && contextMenu && (
          <ProjectSessionMenu
            key={`${contextMenu.rowKey}:${contextMenu.x}:${contextMenu.y}`}
            session={activeMenuSession}
            x={contextMenu.x}
            y={contextMenu.y}
            narrow={narrow}
            running={isSessionRunning(activeMenuSession)}
            busy={disabled || isSessionBusy(activeMenuSession.id)}
            projects={visibleSidebarProjects(projects, activeMenuSession.projectId)}
            onTogglePin={() => onTogglePinSession(activeMenuSession)}
            onRename={() => onRenameSession(activeMenuSession)}
            onMoveToProject={projectId => moveSessionToProject(activeMenuSession, projectId)}
            onCreateProject={() => onCreate('project')}
            onRemoveFromProject={() => onRemoveSessionFromProject(activeMenuSession)}
            onArchive={() => onArchiveSession(activeMenuSession)}
            onDelete={() => onDeleteSession(activeMenuSession)}
            onClose={() => setContextMenu(null)}
          />
        )}
      </div>
    )}

    <div className="sl-agents__footer">
      <div className="sl-agents__account">{userSlot}</div>
      <button
        className="sl-agents__dashboard"
        type="button"
        onClick={() => { if (narrow) onClose(); onOpenDashboard() }}
      >
        <LayoutGrid size={15} /><span>Dashboard</span>
      </button>
    </div>
  </>
}
