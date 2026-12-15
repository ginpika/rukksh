import type { AppIconName } from '../../components/AppIcon'
import { routeFromHash } from '../../shell/routes'
import { codingPickerHref } from '../coding/navigation'

export type DashboardGroupId = 'intelligence' | 'work' | 'system'

export type DashboardToolDef = {
  path: string
  href: string
  label: string
  description: string
  icon: AppIconName
  group: DashboardGroupId
  keywords: string[]
}

export type DashboardQuickLink = {
  path: string
  href: string
  label: string
  parent: string
  icon: AppIconName
  keywords: string[]
}

export type DashboardBreadcrumb = {
  label: string
  href?: string
}

export type DashboardTab = {
  /** Stable tab identity (normalized route path without query string) */
  id: string
  /** Normalized route path */
  route: string
  /** Current hash href including query params */
  href: string
  /** Tab label shown in the chrome strip */
  title: string
  /** Semantic icon shown on the tab */
  icon: AppIconName
  /** Pinned home tab cannot be closed */
  pinned?: boolean
}

export type DashboardTabState = {
  tabs: DashboardTab[]
  activeId: string
}

export const DASHBOARD_HOME_ID = '/dashboard'
export const DASHBOARD_HOME_HREF = '#/dashboard'

export const DASHBOARD_GROUPS: readonly { id: DashboardGroupId; title: string; subtitle: string }[] = [
  { id: 'intelligence', title: '智能与知识', subtitle: '智能体配置、记忆管理与知识资产' },
  { id: 'work', title: '开发与协作', subtitle: '项目推进、待办追踪与代码环境' },
  { id: 'system', title: '系统与运维', subtitle: '运行观测、用量统计、设置与调试' },
]

export const DASHBOARD_TOOLS: readonly DashboardToolDef[] = [
  {
    path: '/multi-agent',
    href: '#/multi-agent',
    label: '智能体',
    description: '管理成员名册、提示词编排、语音、后台运行与自主演化策略',
    icon: 'agent',
    group: 'intelligence',
    keywords: ['agent', 'agents', '成员', '提示词', '语音', '自主', '圆桌'],
  },
  {
    path: '/memory',
    href: '#/memory',
    label: '记忆',
    description: '在星云中查看长短期记忆与知识实体，回放运行记录',
    icon: 'memory',
    group: 'intelligence',
    keywords: ['memory', '星云', '知识图谱', '短期', '工作集', '画像', '共享', '遗忘'],
  },
  {
    path: '/knowledge',
    href: '#/knowledge',
    label: '知识库',
    description: '集中管理文档、网页快照、知识图谱与导入分析流程',
    icon: 'folder-open',
    group: 'intelligence',
    keywords: ['knowledge', '文档', '图谱', '快照', '导入', '分析'],
  },
  {
    path: '/todos',
    href: '#/todos',
    label: '项目与待办',
    description: '规划个人项目、推进待办事项、专注计时与月度回顾',
    icon: 'todo',
    group: 'work',
    keywords: ['todo', 'todos', 'projects', '项目', '待办', '计划', '专注'],
  },
  {
    path: '/coding',
    href: codingPickerHref,
    label: 'IDE',
    description: '代码浏览、多轮编码任务执行、变更审阅与内置终端',
    icon: 'code',
    group: 'work',
    keywords: ['coding', 'ide', '编程', '代码', '终端', '工作台'],
  },
  {
    path: '/workspace',
    href: '#/workspace',
    label: '工作空间',
    description: '配置本机、Docker 容器与 SSH 运行环境并打开交互 Shell',
    icon: 'workspace',
    group: 'work',
    keywords: ['workspace', 'docker', 'ssh', 'shell', '运行环境', '文件'],
  },
  {
    path: '/system',
    href: '#/system',
    label: '系统',
    description: '全局观测台、实时心跳流、系统工具一览与开发者提示词',
    icon: 'system',
    group: 'system',
    keywords: ['system', 'subconscious', '心跳', '观测', '工具', '执行记录'],
  },
  {
    path: '/stats',
    href: '#/stats',
    label: '用量与统计',
    description: '查看 Token 消耗趋势、调用明细、估算费用与模型单价',
    icon: 'stats',
    group: 'system',
    keywords: ['stats', 'usage', 'token', '统计', '费用', '价格', '导出'],
  },
  {
    path: '/settings',
    href: '#/settings',
    label: '系统设置',
    description: '配置大模型端点、Embedding、Rerank、语音、绘图与部署项',
    icon: 'settings',
    group: 'system',
    keywords: ['settings', '模型', 'embedding', 'rerank', 'tts', 'comfyui', 'deepseek', '部署'],
  },
  {
    path: '/debug',
    href: '#/debug',
    label: '调试',
    description: '检查会话上下文装配视图、出站 Manifest 与任务段详情',
    icon: 'terminal',
    group: 'system',
    keywords: ['debug', 'context', 'manifest', '上下文', '装配', '诊断'],
  },
]

export const DASHBOARD_QUICK_LINKS: readonly DashboardQuickLink[] = [
  { path: '/multi-agent/new', href: '#/multi-agent/new', label: '新建成员', parent: '智能体', icon: 'plus', keywords: ['new agent', '创建智能体'] },
  { path: '/articles', href: '#/articles', label: '文档目录', parent: '知识库', icon: 'doc', keywords: ['articles', 'docs', '文章'] },
  { path: '/snapshots', href: '#/snapshots', label: '网页快照', parent: '知识库', icon: 'snapshot', keywords: ['snapshots', 'web', '网页'] },
  { path: '/graph', href: '#/graph', label: '知识图谱', parent: '知识库', icon: 'graph', keywords: ['graph', 'entity', '实体', '关系'] },
  { path: '/import', href: '#/import', label: '文档导入', parent: '知识库', icon: 'import', keywords: ['import', 'markdown'] },
  { path: '/analyze', href: '#/analyze', label: '文档分析', parent: '知识库', icon: 'analyze', keywords: ['analyze', 'extract', '提取'] },
  { path: '/todos/projects', href: '#/todos/projects', label: '项目列表', parent: '项目与待办', icon: 'folder', keywords: ['projects', '项目'] },
  { path: '/todos/tasks', href: '#/todos/tasks', label: '待办事项', parent: '项目与待办', icon: 'todo', keywords: ['tasks', 'todos', '待办'] },
  { path: '/memory/ops', href: '#/memory/ops', label: '记忆观察', parent: '记忆', icon: 'sliders', keywords: ['memory ops', '运行时观察', '治理'] },
]

const STATIC_DASHBOARD_ROUTES = new Set<string>([
  DASHBOARD_HOME_ID,
  '/multi-agent',
  '/memory',
  '/memory/ops',
  '/knowledge',
  '/articles',
  '/snapshots',
  '/graph',
  '/import',
  '/analyze',
  '/todos',
  '/todos/projects',
  '/todos/tasks',
  '/coding',
  '/workspace',
  '/system',
  '/stats',
  '/settings',
  '/debug',
])

export function browserTabRoute(browserId: string): string {
  return `/browser/${encodeURIComponent(browserId)}`
}

export function browserTabHref(browserId: string): string {
  return `#${browserTabRoute(browserId)}`
}

export function browserIdFromRoute(route: string): string | null {
  if (route === '/browser') return 'new'
  const match = /^\/browser\/([^/]+)$/.exec(route)
  if (!match) return null
  try {
    return decodeURIComponent(match[1])
  } catch {
    return null
  }
}

export function isDraftBrowserRoute(route: string): boolean {
  const id = browserIdFromRoute(route)
  return id === 'new' || Boolean(id && id.startsWith('new-'))
}

export function isDashboardRoute(route: string): boolean {
  return STATIC_DASHBOARD_ROUTES.has(route)
    || route === '/browser'
    || /^\/browser\/([^/]+)$/.test(route)
    || /^\/multi-agent\/(.+)$/.test(route)
    || /^\/article\/(.+)$/.test(route)
    || /^\/snapshots\/([^/]+)$/.test(route)
}

export function normalizeDashboardHash(hash: string): string {
  const cleaned = hash.startsWith('#') ? hash.slice(1) : hash
  const queryIndex = cleaned.indexOf('?')
  const rawQuery = queryIndex >= 0 ? cleaned.slice(queryIndex) : ''
  const route = routeFromHash(`#${cleaned}`)
  return `#${route}${rawQuery}`
}

function readableSlug(encoded: string, fallback: string): string {
  try {
    const decoded = decodeURIComponent(encoded).trim()
    if (!decoded) return fallback
    const clean = decoded.replace(/^https?:\/\//i, '').replace(/\/+$/, '')
    const tail = clean.split('/').filter(Boolean).at(-1) || clean
    return tail.length > 26 ? `${tail.slice(0, 24)}…` : tail
  } catch {
    return fallback
  }
}

export function resolveDashboardTab(hash: string): DashboardTab {
  const normalizedHref = normalizeDashboardHash(hash)
  const route = routeFromHash(normalizedHref)

  if (route === DASHBOARD_HOME_ID) {
    return {
      id: DASHBOARD_HOME_ID,
      route: DASHBOARD_HOME_ID,
      href: DASHBOARD_HOME_HREF,
      title: 'Dashboard',
      icon: 'home',
      pinned: true,
    }
  }

  const topTool = DASHBOARD_TOOLS.find(tool => tool.path === route)
  if (topTool) {
    return {
      id: route,
      route,
      href: normalizedHref,
      title: topTool.label,
      icon: topTool.icon,
    }
  }

  const staticMeta: Record<string, { title: string; icon: AppIconName }> = {
    '/memory/ops': { title: '记忆观察', icon: 'sliders' },
    '/articles': { title: '文档', icon: 'doc' },
    '/snapshots': { title: '网页快照', icon: 'snapshot' },
    '/graph': { title: '知识图谱', icon: 'graph' },
    '/import': { title: '文档导入', icon: 'import' },
    '/analyze': { title: '文档分析', icon: 'analyze' },
    '/todos/projects': { title: '项目', icon: 'folder-open' },
    '/todos/tasks': { title: '待办', icon: 'todo' },
  }
  if (staticMeta[route]) {
    return { id: route, route, href: normalizedHref, ...staticMeta[route] }
  }

  const agentMatch = /^\/multi-agent\/(.+)$/.exec(route)
  if (agentMatch) {
    const peerId = decodeURIComponent(agentMatch[1])
    return {
      id: route,
      route,
      href: normalizedHref,
      title: peerId === 'new' ? '新建成员' : '智能体详情',
      icon: peerId === 'new' ? 'plus' : 'agent',
    }
  }

  const articleMatch = /^\/article\/(.+)$/.exec(route)
  if (articleMatch) {
    return {
      id: route,
      route,
      href: normalizedHref,
      title: readableSlug(articleMatch[1], '文档详情'),
      icon: 'doc',
    }
  }

  const snapshotMatch = /^\/snapshots\/([^/]+)$/.exec(route)
  if (snapshotMatch) {
    return {
      id: route,
      route,
      href: normalizedHref,
      title: '快照详情',
      icon: 'snapshot',
    }
  }

  if (route === '/browser' || /^\/browser\/([^/]+)$/.test(route)) {
    const bid = browserIdFromRoute(route) ?? 'new'
    const normalizedRoute = browserTabRoute(bid)
    const isDraft = bid === 'new' || bid.startsWith('new-')
    return {
      id: normalizedRoute,
      route: normalizedRoute,
      href: `#${normalizedRoute}`,
      title: isDraft ? '新标签页' : '网页',
      icon: 'globe',
    }
  }

  return {
    id: route,
    route,
    href: normalizedHref,
    title: 'Dashboard',
    icon: 'home',
  }
}

export function breadcrumbsForDashboardRoute(route: string, currentTitle?: string): DashboardBreadcrumb[] {
  if (route === '/memory/ops') {
    return [{ label: '记忆', href: '#/memory' }, { label: '运行时观察' }]
  }
  if (route === '/todos/projects') {
    return [{ label: '项目与待办', href: '#/todos' }, { label: '项目' }]
  }
  if (route === '/todos/tasks') {
    return [{ label: '项目与待办', href: '#/todos' }, { label: '待办' }]
  }
  if (route === '/articles' || route === '/snapshots' || route === '/graph' || route === '/import' || route === '/analyze') {
    const labels: Record<string, string> = {
      '/articles': '文档',
      '/snapshots': '网页快照',
      '/graph': '知识图谱',
      '/import': '文档导入',
      '/analyze': '文档分析',
    }
    return [{ label: '知识库', href: '#/knowledge' }, { label: labels[route] }]
  }
  if (/^\/article\/(.+)$/.test(route)) {
    return [
      { label: '知识库', href: '#/knowledge' },
      { label: '文档', href: '#/articles' },
      { label: currentTitle || '文档详情' },
    ]
  }
  if (/^\/snapshots\/([^/]+)$/.test(route)) {
    return [
      { label: '知识库', href: '#/knowledge' },
      { label: '网页快照', href: '#/snapshots' },
      { label: currentTitle || '快照详情' },
    ]
  }
  const agentMatch = /^\/multi-agent\/(.+)$/.exec(route)
  if (agentMatch) {
    const peerId = decodeURIComponent(agentMatch[1])
    return [
      { label: '智能体', href: '#/multi-agent' },
      { label: currentTitle || (peerId === 'new' ? '新建成员' : '智能体详情') },
    ]
  }
  return []
}

export function createInitialDashboardTabs(initialHash?: string): DashboardTabState {
  const homeTab = resolveDashboardTab(DASHBOARD_HOME_HREF)
  if (!initialHash) {
    return { tabs: [homeTab], activeId: homeTab.id }
  }
  const route = routeFromHash(initialHash)
  if (!isDashboardRoute(route) || route === DASHBOARD_HOME_ID) {
    return { tabs: [homeTab], activeId: homeTab.id }
  }
  const target = resolveDashboardTab(initialHash)
  return { tabs: [homeTab, target], activeId: target.id }
}

export function openOrActivateDashboardTab(state: DashboardTabState, hash: string): DashboardTabState {
  const route = routeFromHash(hash)
  if (!isDashboardRoute(route)) return state
  const target = resolveDashboardTab(hash)

  // Replace the temporary "new agent" tab in-place once the newly created agent opens.
  if (state.activeId === '/multi-agent/new' && /^\/multi-agent\/(.+)$/.test(route) && route !== '/multi-agent/new') {
    const hasTarget = state.tabs.some(tab => tab.id === target.id)
    const nextTabs = hasTarget
      ? state.tabs
          .filter(tab => tab.id !== '/multi-agent/new')
          .map(tab => tab.id === target.id ? { ...tab, href: target.href } : tab)
      : state.tabs.map(tab => tab.id === '/multi-agent/new' ? target : tab)
    return { tabs: nextTabs, activeId: target.id }
  }

  const existing = state.tabs.find(tab => tab.id === target.id)
  if (existing) {
    if (existing.href === target.href && state.activeId === target.id) return state
    return {
      tabs: state.tabs.map(tab => tab.id === target.id ? { ...tab, href: target.href } : tab),
      activeId: target.id,
    }
  }

  return {
    tabs: [...state.tabs, target],
    activeId: target.id,
  }
}

export function closeDashboardTab(
  state: DashboardTabState,
  tabId: string,
): { state: DashboardTabState; nextHref: string | null } {
  const index = state.tabs.findIndex(tab => tab.id === tabId)
  if (index < 0 || state.tabs[index].pinned) {
    return { state, nextHref: null }
  }
  const nextTabs = state.tabs.filter(tab => tab.id !== tabId)
  if (state.activeId !== tabId) {
    return { state: { tabs: nextTabs, activeId: state.activeId }, nextHref: null }
  }
  const nextActive = nextTabs[index] ?? nextTabs[index - 1] ?? nextTabs[0]
  return {
    state: { tabs: nextTabs, activeId: nextActive.id },
    nextHref: nextActive.href,
  }
}

export function closeOtherDashboardTabs(
  state: DashboardTabState,
  keepId: string,
): { state: DashboardTabState; nextHref: string | null } {
  const nextTabs = state.tabs.filter(tab => tab.pinned || tab.id === keepId)
  const activeStillOpen = nextTabs.some(tab => tab.id === state.activeId)
  const nextActive = activeStillOpen
    ? nextTabs.find(tab => tab.id === state.activeId)!
    : nextTabs.find(tab => tab.id === keepId) ?? nextTabs[0]
  return {
    state: { tabs: nextTabs, activeId: nextActive.id },
    nextHref: activeStillOpen ? null : nextActive.href,
  }
}

export function closeAllDashboardTabs(
  state: DashboardTabState,
): { state: DashboardTabState; nextHref: string | null } {
  const pinned = state.tabs.filter(tab => tab.pinned)
  const home = pinned[0] ?? resolveDashboardTab(DASHBOARD_HOME_HREF)
  const changedActive = state.activeId !== home.id
  return {
    state: { tabs: pinned.length ? pinned : [home], activeId: home.id },
    nextHref: changedActive ? home.href : null,
  }
}

export function renameDashboardTab(state: DashboardTabState, tabId: string, title: string): DashboardTabState {
  const trimmed = title.trim()
  if (!trimmed) return state
  let changed = false
  const nextTabs = state.tabs.map(tab => {
    if (tab.id !== tabId || tab.pinned || tab.title === trimmed) return tab
    changed = true
    return { ...tab, title: trimmed }
  })
  return changed ? { ...state, tabs: nextTabs } : state
}

/** Replace a temporary draft browser tab (e.g. /browser/new-1) in-place with a live Playwright session tab. */
export function bindDraftBrowserTab(
  state: DashboardTabState,
  draftBrowserId: string,
  realBrowserId: string,
  title: string,
): { state: DashboardTabState; nextHref: string } {
  const draftRoute = browserTabRoute(draftBrowserId)
  const realRoute = browserTabRoute(realBrowserId)
  const realHref = `#${realRoute}`
  const cleanTitle = title.trim() || '网页'
  const realTab: DashboardTab = {
    id: realRoute,
    route: realRoute,
    href: realHref,
    title: cleanTitle,
    icon: 'globe',
  }
  const hasReal = state.tabs.some(tab => tab.id === realRoute)
  const hasDraft = state.tabs.some(tab => tab.id === draftRoute)
  let nextTabs: DashboardTab[]
  if (hasDraft) {
    nextTabs = state.tabs
      .filter(tab => tab.id !== realRoute)
      .map(tab => tab.id === draftRoute ? realTab : tab)
  } else if (hasReal) {
    nextTabs = state.tabs.map(tab => tab.id === realRoute ? { ...tab, title: cleanTitle } : tab)
  } else {
    nextTabs = [...state.tabs, realTab]
  }
  return {
    state: { tabs: nextTabs, activeId: realRoute },
    nextHref: realHref,
  }
}

/** Register a live Playwright browser tab in the tab bar without stealing active focus. */
export function ensureBackgroundBrowserTab(
  state: DashboardTabState,
  browserId: string,
  title: string,
): DashboardTabState {
  const realRoute = browserTabRoute(browserId)
  const cleanTitle = title.trim() || '网页'
  const existing = state.tabs.find(tab => tab.id === realRoute)
  if (existing) {
    if (existing.title === cleanTitle) return state
    return {
      ...state,
      tabs: state.tabs.map(tab => tab.id === realRoute ? { ...tab, title: cleanTitle } : tab),
    }
  }
  const nextTab: DashboardTab = {
    id: realRoute,
    route: realRoute,
    href: `#${realRoute}`,
    title: cleanTitle,
    icon: 'globe',
  }
  return {
    ...state,
    tabs: [...state.tabs, nextTab],
  }
}

/** Remove a closed Playwright browser tab if it is open in the Dashboard tab bar. */
export function removeBrowserTabIfPresent(
  state: DashboardTabState,
  browserId: string,
): { state: DashboardTabState; nextHref: string | null } {
  const realRoute = browserTabRoute(browserId)
  if (!state.tabs.some(tab => tab.id === realRoute)) {
    return { state, nextHref: null }
  }
  return closeDashboardTab(state, realRoute)
}
