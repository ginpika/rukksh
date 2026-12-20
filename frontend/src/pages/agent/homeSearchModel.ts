import { CORE_AGENT_ID } from '../../api/agentRuntime'
import type { MaPeer, Project, SessionItem } from '../../api/client'
import type { GroupView } from '../../api/groups'
import { BRAND } from '../../branding'
import type { AppIconName } from '../../components/AppIcon'
import { codingPickerHref } from '../coding/navigation'
import { DASHBOARD_TOOLS } from '../dashboard/dashboardTabs'
import { workProjectsHref } from '../todo/workRoutes'

export const scopes = {
  all: '全部', chats: '对话', actions: '操作', projects: '项目', agents: '智能体', RAG: '知识库', WEB: '网页',
} as const
export type Scope = keyof typeof scopes
export type SearchData = { sessions: SessionItem[]; groups: GroupView[]; projects: Project[]; peers: MaPeer[] }
export type Target =
  | { kind: 'new' }
  | { kind: 'session' | 'group' | 'agent' | 'dashboard'; id: string }
  | { kind: 'search'; scope: 'WEB' | 'RAG' }

type Item = { title: string; icon: AppIconName; detail?: string; target: Target; keywords?: string[] }
type Section = { label: string; items: Item[]; start: number }

export function interactionTime(session: SessionItem) {
  return session.lastInteractionAt ?? (Date.parse(session.updatedAt ?? '') || 0)
}

export function searchCatalog({ sessions, groups, projects, peers }: SearchData) {
  const agents = new Map(peers.map(p => [p.id, p.name]))
  const names = new Map(projects.map(p => [p.id, p.name]))
  const chats: (Item & { time: number })[] = [
    ...sessions.map((s): Item & { time: number } => ({
      title: s.title || '未命名对话', icon: 'chat', time: interactionTime(s),
      detail: agents.get(s.agentId || CORE_AGENT_ID) || BRAND.name,
      target: { kind: 'session', id: s.id },
    })),
    ...groups.map((g): Item & { time: number } => ({
      title: g.title || '未命名群聊', icon: 'table', time: g.lastInteractionAt ?? g.updatedAt ?? g.createdAt,
      detail: (g.projectId && names.get(g.projectId)) || '群聊',
      target: { kind: 'group', id: g.id },
    })),
  ]
  const actions: Item[] = [
    { title: '新对话', icon: 'new-chat', target: { kind: 'new' }, keywords: ['新聊天'] },
    { title: '打开文件夹', icon: 'folder-open', target: { kind: 'dashboard', id: codingPickerHref }, keywords: ['IDE', '编程', '代码'] },
    ...DASHBOARD_TOOLS.filter(t => t.href !== codingPickerHref).map((t): Item => ({
      title: t.label, icon: t.icon, keywords: t.keywords, target: { kind: 'dashboard', id: t.href },
    })),
  ]
  return {
    actions,
    chats: chats.sort((a, b) => b.time - a.time),
    projects: projects.map((p): Item => ({
      title: p.name, icon: 'folder', target: { kind: 'dashboard', id: workProjectsHref(p.id) },
    })),
    agents: peers.map((p): Item => ({
      title: p.name, detail: p.role || undefined, icon: 'agent', target: { kind: 'agent', id: p.id },
    })),
  }
}

export function searchSections(catalog: ReturnType<typeof searchCatalog>, scope: Scope, text: string) {
  const sections: Section[] = []
  let start = 0
  const needle = text.toLowerCase()
  function add(key: keyof typeof catalog, label: string, limit: number) {
    if (scope !== 'all' && scope !== key) return
    const items = needle ? catalog[key].filter(item =>
      [item.title, item.detail, ...item.keywords ?? []].some(word => word?.toLowerCase().includes(needle))) : catalog[key]
    if (!items.length) return
    const visible = scope === 'all' ? items.slice(0, limit) : items
    sections.push({ label, items: visible, start })
    start += visible.length
  }
  if (!text) add('actions', '快捷操作', 2)
  add('chats', text ? '对话' : '最近对话', 5)
  add('projects', '项目', 4)
  add('agents', '智能体', 4)
  if (text) add('actions', '快捷操作', 4)
  if (text && scope === 'all') sections.push({ label: '搜索', start, items: [
    { title: '搜索网页「' + text + '」', icon: 'globe', target: { kind: 'search', scope: 'WEB' } },
    { title: '搜索知识库「' + text + '」', icon: 'doc', target: { kind: 'search', scope: 'RAG' } },
  ] })
  return sections
}
