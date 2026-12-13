import { KNOWLEDGE_NAV, NAV } from './nav'

const hiddenRoutes = new Set([
  '/search', '/subconscious', '/dashboard', '/agent-conversation', '/debug', '/memory/ops',
  '/todos/projects', '/todos/tasks',
])

export function agentConversationHref(sessionId: string, messageId: number, origin = window.location.hash): string {
  const params = new URLSearchParams({ session: sessionId, message: String(messageId), from: origin })
  return `#/agent-conversation?${params}`
}

export function routeFromHash(hash: string): string {
  const raw = hash.replace(/^#/, '').split('?')[0]
  const path = raw.startsWith('/') ? raw : `/${raw}`
  // Detail pages decode these segments. A truncated link should lead to 404, not unmount the app.
  if (/^\/(article|multi-agent|browser)\//.test(path)) {
    try { decodeURIComponent(path) } catch { return '/invalid-link' }
  }
  if (path === '/subconscious') return '/system'
  return path
}

/** 功能页即使收进起始页，原有直达链接也仍是合法路由。 */
export function isKnownRoute(route: string): boolean {
  return NAV.some(item => item.path === route) || KNOWLEDGE_NAV.some(item => item.path === route) || hiddenRoutes.has(route)
    || /^\/article\/(.+)$/.test(route)
    || /^\/snapshots\/([^/]+)$/.test(route)
    || /^\/multi-agent\/(.+)$/.test(route)
    || route === '/browser'
    || /^\/browser\/([^/]+)$/.test(route)
}
