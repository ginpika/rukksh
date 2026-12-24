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
  return path
}

/** Only these pages participate in browser history. Dashboard tabs are window state. */
export function browserRoute(hash: string) {
  const path = routeFromHash(hash)
  return path === '/' || path === '/agent-conversation' ? path : null
}
