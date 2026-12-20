import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import ts from 'typescript'

function moduleUrl(relative, rewrite = source => source) {
  const source = readFileSync(new URL(relative, import.meta.url), 'utf8')
  const code = ts.transpileModule(source, {
    compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ES2022 },
  }).outputText
  return `data:text/javascript;base64,${Buffer.from(rewrite(code)).toString('base64')}`
}

const navUrl = moduleUrl('../src/shell/nav.ts')
const routesUrl = moduleUrl('../src/shell/routes.ts', source => source.replace("'./nav'", `'${navUrl}'`))
const codingNavUrl = moduleUrl('../src/pages/coding/navigation.ts')
const tabsMod = await import(
  moduleUrl('../src/pages/dashboard/dashboardTabs.ts', source => source
    .replace("'../../shell/routes'", `'${routesUrl}'`)
    .replace("'../coding/navigation'", `'${codingNavUrl}'`)),
)

const {
  DASHBOARD_HOME_ID,
  DASHBOARD_TOOLS,
  isDashboardRoute,
  createInitialDashboardTabs,
  openOrActivateDashboardTab,
  closeDashboardTab,
  closeOtherDashboardTabs,
  closeRightDashboardTabs,
  closeAllDashboardTabs,
  renameDashboardTab,
  bindDraftBrowserTab,
  ensureBackgroundBrowserTab,
  removeBrowserTabIfPresent,
} = tabsMod
const urlMod = await import(moduleUrl('../src/api/readableUrl.ts'))
const { normalizeBrowserUrl } = urlMod

test('dashboard route classification covers all dashboard tools and sub-pages while excluding home and 404', () => {
  for (const route of [
    '/dashboard', '/multi-agent', '/multi-agent/builtin', '/multi-agent/new',
    '/memory', '/memory/ops', '/knowledge', '/articles', '/article/hello%20world',
    '/snapshots', '/snapshots/s1', '/graph', '/import', '/analyze',
    '/todos', '/todos/projects', '/todos/tasks', '/coding', '/workspace',
    '/system', '/stats', '/settings', '/debug', '/browser', '/browser/new-1', '/browser/live-tab-1',
  ]) {
    assert.equal(isDashboardRoute(route), true, route)
  }
  for (const route of ['/', '/search', '/agent-conversation', '/economy', '/groups', '/missing']) {
    assert.equal(isDashboardRoute(route), false, route)
  }
  assert.equal(DASHBOARD_TOOLS.some(t => t.path === '/economy' || t.path === '/groups'), false)
})

test('opening pages creates unique tabs, updates query hrefs in place, and replaces new-agent tab on creation', () => {
  let state = createInitialDashboardTabs('#/dashboard')
  assert.equal(state.tabs.length, 1)
  assert.equal(state.tabs[0].id, DASHBOARD_HOME_ID)
  assert.equal(state.tabs[0].pinned, true)

  state = openOrActivateDashboardTab(state, '#/coding?start=1')
  assert.deepEqual(state.tabs.map(t => t.id), ['/dashboard', '/coding'])
  assert.equal(state.activeId, '/coding')

  // Updating query parameters on the same module updates href without spawning duplicate tabs.
  state = openOrActivateDashboardTab(state, '#/coding?project=p1&run=r2')
  assert.deepEqual(state.tabs.map(t => t.id), ['/dashboard', '/coding'])
  assert.equal(state.tabs[1].href, '#/coding?project=p1&run=r2')

  // Opening a new-agent tab and completing creation replaces /multi-agent/new in place.
  state = openOrActivateDashboardTab(state, '#/multi-agent/new')
  assert.deepEqual(state.tabs.map(t => t.id), ['/dashboard', '/coding', '/multi-agent/new'])
  state = openOrActivateDashboardTab(state, '#/multi-agent/created-1')
  assert.deepEqual(state.tabs.map(t => t.id), ['/dashboard', '/coding', '/multi-agent/created-1'])
  assert.equal(state.activeId, '/multi-agent/created-1')
})

test('closing tabs preserves pinned Dashboard home tab and picks adjacent active tabs cleanly', () => {
  let state = createInitialDashboardTabs('#/settings')
  state = openOrActivateDashboardTab(state, '#/stats')
  state = openOrActivateDashboardTab(state, '#/memory')
  assert.deepEqual(state.tabs.map(t => t.id), ['/dashboard', '/settings', '/stats', '/memory'])

  // Pinned home tab cannot be closed.
  const pinnedAttempt = closeDashboardTab(state, '/dashboard')
  assert.equal(pinnedAttempt.state.tabs.length, 4)
  assert.equal(pinnedAttempt.nextHref, null)

  // Closing an inactive tab keeps current active tab untouched.
  const closeInactive = closeDashboardTab(state, '/settings')
  state = closeInactive.state
  assert.deepEqual(state.tabs.map(t => t.id), ['/dashboard', '/stats', '/memory'])
  assert.equal(state.activeId, '/memory')
  assert.equal(closeInactive.nextHref, null)

  // Closing the rightmost active tab activates its left neighbor.
  const closeActive = closeDashboardTab(state, '/memory')
  state = closeActive.state
  assert.deepEqual(state.tabs.map(t => t.id), ['/dashboard', '/stats'])
  assert.equal(state.activeId, '/stats')
  assert.equal(closeActive.nextHref, '#/stats')

  // Closing all tabs returns cleanly to the pinned Dashboard tab.
  const closedAll = closeAllDashboardTabs(state)
  assert.deepEqual(closedAll.state.tabs.map(t => t.id), ['/dashboard'])
  assert.equal(closedAll.state.activeId, '/dashboard')
  assert.equal(closedAll.nextHref, '#/dashboard')
})

test('closeOtherDashboardTabs and renameDashboardTab behave consistently', () => {
  let state = createInitialDashboardTabs('#/multi-agent/builtin')
  state = openOrActivateDashboardTab(state, '#/settings')
  state = openOrActivateDashboardTab(state, '#/debug')

  state = renameDashboardTab(state, '/multi-agent/builtin', '核心助手')
  assert.equal(state.tabs.find(t => t.id === '/multi-agent/builtin')?.title, '核心助手')
  // Pinned tab title cannot be renamed.
  state = renameDashboardTab(state, '/dashboard', 'Other')
  assert.equal(state.tabs.find(t => t.id === '/dashboard')?.title, 'Dashboard')

  const kept = closeOtherDashboardTabs(state, '/multi-agent/builtin')
  assert.deepEqual(kept.state.tabs.map(t => t.id), ['/dashboard', '/multi-agent/builtin'])
  assert.equal(kept.state.activeId, '/multi-agent/builtin')
  assert.equal(kept.nextHref, '#/multi-agent/builtin')

  // Closing other tabs when only one dynamic tab remains is a no-op.
  const noOpOther = closeOtherDashboardTabs(kept.state, '/multi-agent/builtin')
  assert.equal(noOpOther.state, kept.state)
  assert.equal(noOpOther.nextHref, null)
})

test('closeRightDashboardTabs closes only dynamic tabs to the right and updates active tab cleanly', () => {
  let state = createInitialDashboardTabs('#/settings')
  state = openOrActivateDashboardTab(state, '#/stats')
  state = openOrActivateDashboardTab(state, '#/memory')
  state = openOrActivateDashboardTab(state, '#/debug')
  assert.deepEqual(state.tabs.map(t => t.id), ['/dashboard', '/settings', '/stats', '/memory', '/debug'])
  assert.equal(state.activeId, '/debug')

  // Closing tabs to the right of the rightmost tab is a no-op.
  const noOpRight = closeRightDashboardTabs(state, '/debug')
  assert.equal(noOpRight.state, state)
  assert.equal(noOpRight.nextHref, null)

  // Closing tabs to the right of an unknown tab is a no-op.
  const unknownRight = closeRightDashboardTabs(state, '/missing')
  assert.equal(unknownRight.state, state)
  assert.equal(unknownRight.nextHref, null)

  // Closing tabs to the right of /stats closes /memory and /debug, switching active tab from /debug to /stats.
  const closedActiveRight = closeRightDashboardTabs(state, '/stats')
  assert.deepEqual(closedActiveRight.state.tabs.map(t => t.id), ['/dashboard', '/settings', '/stats'])
  assert.equal(closedActiveRight.state.activeId, '/stats')
  assert.equal(closedActiveRight.nextHref, '#/stats')

  // When active tab is to the left of the pivot (or pinned), active tab stays unchanged.
  let leftActive = openOrActivateDashboardTab(closedActiveRight.state, '#/memory')
  leftActive = openOrActivateDashboardTab(leftActive, '#/settings')
  assert.equal(leftActive.activeId, '/settings')
  const closedInactiveRight = closeRightDashboardTabs(leftActive, '/stats')
  assert.deepEqual(closedInactiveRight.state.tabs.map(t => t.id), ['/dashboard', '/settings', '/stats'])
  assert.equal(closedInactiveRight.state.activeId, '/settings')
  assert.equal(closedInactiveRight.nextHref, null)
})

test('built-in Playwright browser tabs bind drafts in place, sync background Agent tabs, and normalize URLs', () => {
  let state = createInitialDashboardTabs('#/dashboard')
  state = openOrActivateDashboardTab(state, '#/browser/new-1')
  state = openOrActivateDashboardTab(state, '#/settings')
  assert.deepEqual(state.tabs.map(t => t.id), ['/dashboard', '/browser/new-1', '/settings'])

  // Simulate SSE announcing real-1 before draft binding completes: must replace new-1 in place without duplicates.
  state = ensureBackgroundBrowserTab(state, 'real-1', 'Example Docs')
  assert.equal(state.activeId, '/settings')
  const bound = bindDraftBrowserTab(state, 'new-1', 'real-1', 'Example Docs')
  state = bound.state
  assert.deepEqual(state.tabs.map(t => t.id), ['/dashboard', '/browser/real-1', '/settings'])
  assert.equal(state.activeId, '/browser/real-1')
  assert.equal(bound.nextHref, '#/browser/real-1')

  // Background Agent tab appears without stealing focus, and removal switches cleanly if active.
  state = ensureBackgroundBrowserTab(state, 'agent-tab', 'AI Research')
  assert.equal(state.activeId, '/browser/real-1')
  assert.equal(state.tabs.find(t => t.id === '/browser/agent-tab')?.title, 'AI Research')

  const removed = removeBrowserTabIfPresent(state, 'real-1')
  assert.deepEqual(removed.state.tabs.map(t => t.id), ['/dashboard', '/settings', '/browser/agent-tab'])
  assert.equal(removed.state.activeId, '/settings')
  assert.equal(removed.nextHref, '#/settings')

  assert.equal(normalizeBrowserUrl('example.com/docs'), 'https://example.com/docs')
  assert.equal(normalizeBrowserUrl('http://127.0.0.1:8080/a'), 'http://127.0.0.1:8080/a')
  assert.throws(() => normalizeBrowserUrl('javascript:alert(1)'))
  assert.throws(() => normalizeBrowserUrl('   '))
})
