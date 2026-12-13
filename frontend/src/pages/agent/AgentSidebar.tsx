import type { ReactNode } from 'react'
import { LayoutGrid, Plus, Search, Star, Trash2, X } from 'lucide-react'
import type { MaPeer, Project } from '../../api/client'
import type { GroupView } from '../../api/groups'
import { isCodingAgent } from '../../api/agentRuntime'
import { BRAND } from '../../branding'
import PeerAvatar from '../../components/PeerAvatar'
import GroupAvatar from './GroupAvatar'
import './agentSidebar.css'

export type AgentPreview = { text?: string; unread?: boolean; running?: boolean }

type Props = {
  mainAgent: MaPeer | null
  agents: MaPeer[]
  groups: GroupView[]
  projects: Project[]
  activeMode: 'agent' | 'group'
  selectedAgentId: string | null
  selectedGroupId: string | null
  previews: Record<string, AgentPreview>
  loading: boolean
  error: boolean
  groupsLoading: boolean
  groupsError: boolean
  isGroupRunning: (group: GroupView) => boolean
  isGroupLocked: (group: GroupView) => boolean
  disabled: boolean
  narrow: boolean
  searchOpen: boolean
  createOpen: boolean
  userSlot?: ReactNode
  onOpenSearch: () => void
  onOpenCreate: () => void
  onSelectAgent: (id: string | null) => void
  onSelectGroup: (id: string) => void
  onDeleteGroup: (group: GroupView) => void
  onReload: () => void
  onReloadGroups: () => void
  onClose: () => void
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

/** The sidebar represents both Agents and Group Chats to talk to. */
export default function AgentSidebar({
  mainAgent,
  agents,
  groups,
  projects,
  activeMode,
  selectedAgentId,
  selectedGroupId,
  previews,
  loading,
  error,
  groupsLoading,
  groupsError,
  isGroupRunning,
  isGroupLocked,
  disabled,
  narrow,
  searchOpen,
  createOpen,
  userSlot,
  onOpenSearch,
  onOpenCreate,
  onSelectAgent,
  onSelectGroup,
  onDeleteGroup,
  onReload,
  onReloadGroups,
  onClose,
}: Props) {
  const mainName = mainAgent?.name || BRAND.name
  const mainPreview = previews.main
  const mainSelected = activeMode === 'agent' && selectedAgentId === null
  const projectById = new Map(projects.map(p => [p.id, p.name]))

  return <>
    <div className="sl-agents__head" data-tauri-drag-region>
      {narrow && (
        <button type="button" className="sl-agents__close" aria-label="收起会话列表" title="收起会话列表" onClick={onClose}>
          <X size={18} />
        </button>
      )}
      <div className="sl-agents__head-actions">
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
        <button
          type="button"
          className="sl-agents__round"
          aria-label="新建"
          title="新建"
          aria-haspopup="dialog"
          aria-expanded={createOpen}
          aria-controls={createOpen ? 'rukksh-home-create' : undefined}
          onClick={event => { event.currentTarget.focus({ preventScroll: true }); onOpenCreate() }}
        >
          <Plus size={21} />
        </button>
      </div>
    </div>

    <div className="sl-agents__primary-wrap">
      <button
        type="button"
        className={`sl-agents__primary${mainSelected ? ' is-active' : ''}`}
        disabled={disabled}
        aria-pressed={mainSelected}
        aria-label={`与主 Agent ${mainName} 对话`}
        onClick={() => onSelectAgent(null)}
      >
        <span className="sl-agents__primary-picture">
          <img src={mainAgent?.avatar || '/icon-128x128.png'} width="56" height="56" alt="" className={mainAgent?.avatar ? 'is-custom' : ''} />
          <span className="sl-agents__primary-badge" title="主 Agent"><Star size={10} fill="currentColor" aria-hidden="true" /></span>
        </span>
        <span className="sl-agents__primary-name">{mainName}</span>
        {mainPreview?.running && <span className="sl-agents__primary-status">正在回复…</span>}
        {mainPreview?.unread && !mainPreview.running && <span className="sl-agents__primary-status">有新消息</span>}
      </button>
    </div>

    <nav className="sl-agents__list scrollbar-slim" aria-label="智能体与群聊">
      <div className="sl-agents__section-label">智能体</div>
      {error && <div className="sl-agents__notice" role="status">暂时无法更新 Agent 列表<button type="button" onClick={onReload}>重试</button></div>}
      {loading && !agents.length ? (
        <p className="sl-agents__empty" role="status">正在加载 Agent…</p>
      ) : agents.length > 0 ? (
        agents.map(agent => {
          const preview = previews[agent.id]
          const text = previewText(preview, agent)
          const selected = activeMode === 'agent' && selectedAgentId === agent.id
          return (
            <button
              key={agent.id}
              type="button"
              disabled={disabled}
              className={`sl-agents__peer${selected ? ' is-active' : ''}`}
              aria-current={selected ? 'page' : undefined}
              onClick={() => onSelectAgent(agent.id)}
            >
              <span className="sl-agents__peer-picture">
                <PeerAvatar name={agent.name} avatar={agent.avatar} size="sl-agents__peer-avatar" textClass="sl-agents__peer-initial" bordered={false} />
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
        })
      ) : (
        <p className="sl-agents__empty">其他 Agent 会出现在这里。<a href="#/multi-agent/new">添加一位</a></p>
      )}

      <div className="sl-agents__section-label sl-agents__section-label--spaced">群聊</div>
      {groupsError && (
        <div className="sl-agents__notice" role="status">
          暂时无法更新群聊列表
          <button type="button" onClick={onReloadGroups}>重试</button>
        </div>
      )}
      {groupsLoading && !groups.length ? (
        <p className="sl-agents__empty" role="status">正在加载群聊…</p>
      ) : groups.length > 0 ? (
        groups.map(group => {
          const selected = activeMode === 'group' && selectedGroupId === group.id
          const running = isGroupRunning(group)
          const locked = isGroupLocked(group)
          const projectName = group.projectId ? projectById.get(group.projectId) : undefined
          const title = group.title || '未命名群聊'
          const text = groupPreviewText(group, running, projectName)
          return (
            <div key={group.id} className={`sl-agents__peer-row${selected ? ' is-active' : ''}`}>
              <button
                type="button"
                disabled={disabled}
                className={`sl-agents__peer sl-agents__peer--group${selected ? ' is-active' : ''}`}
                aria-current={selected ? 'page' : undefined}
                onClick={() => onSelectGroup(group.id)}
              >
                <span className="sl-agents__peer-picture">
                  <GroupAvatar members={group.members} size="md" />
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
        })
      ) : !groupsError ? (
        <p className="sl-agents__empty">暂无群聊</p>
      ) : null}
    </nav>

    <div className="sl-agents__footer">
      <div className="sl-agents__account">{userSlot}</div>
      <a
        className="sl-agents__dashboard"
        href="#/dashboard"
        onClick={() => { if (narrow) onClose() }}
      >
        <LayoutGrid size={15} /><span>Dashboard</span>
      </a>
    </div>
  </>
}
