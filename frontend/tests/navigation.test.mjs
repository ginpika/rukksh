import test from 'node:test'
import assert from 'node:assert/strict'
import { tabs, agentConversationHref, browserRoute, routeFromHash } from './appRoutes.mjs'
const NAV = tabs.DASHBOARD_TOOLS

test('economy, standalone group chat, and legacy system routes are removed from navigation', () => {
  for (const removed of ['/economy', '/economy/research', '/economy/database', '/economy/market', '/economy/stock', '/groups', '/collaboration', '/roundtable', '/workflow', '/system']) {
    assert.equal(NAV.some(item => item.path === removed), false, removed)
    assert.equal(browserRoute(removed), null, removed)
  }
})

test('malformed encoded deep links fall back to a missing page without breaking navigation', () => {
  for (const prefix of ['#/multi-agent/', '#/article/']) {
    assert.equal(tabs.isDashboardRoute(routeFromHash(prefix + '%E5%82')), false)
    assert.equal(tabs.isDashboardRoute(routeFromHash(prefix + encodeURIComponent('测试'))), true)
  }
})

test('every Dashboard shortcut opens its own tab next to the pinned overview', () => {
  const paths = new Set()
  for (const item of [...NAV, ...tabs.DASHBOARD_QUICK_LINKS]) {
    assert.equal(paths.has(item.path), false, item.path)
    paths.add(item.path)
    assert.equal(routeFromHash(item.href), item.path)
    assert.ok(tabs.isDashboardRoute(item.path))
    const state = tabs.openOrActivateDashboardTab(tabs.createInitialDashboardTabs(), item.href)
    assert.equal(state.activeId, item.path)
    assert.deepEqual(state.tabs.map(tab => tab.id), ['/dashboard', item.path])
    assert.equal(state.tabs[1].title, item.tabTitle ?? item.label)
  }
})

test('internal links keep the profile and memory operations in separate tabs', () => {
  const initial = tabs.openOrActivateDashboardTab(tabs.createInitialDashboardTabs(), '#/memory/profile')
  const ops = tabs.openOrActivateDashboardTab(initial, '#/memory/ops?agent=42')
  const profile = tabs.openOrActivateDashboardTab(ops, '#/memory/profile')
  assert.equal(profile.activeId, '/memory/profile')
  assert.deepEqual(profile.tabs.map(tab => tab.href), ['#/dashboard', '#/memory/profile', '#/memory/ops?agent=42'])
})

test('standalone and unknown paths do not open Dashboard', () => {
  for (const route of ['/', '/search', '/agent-conversation', '/memory/profile-missing', '/missing']) {
    assert.equal(tabs.isDashboardRoute(route), false, route)
  }
})

test('only home and message receipts are browser routes, even with query parameters', () => {
  assert.equal(browserRoute(''), '/')
  assert.equal(browserRoute('#/?groupProject=p'), '/')
  assert.equal(browserRoute('#/agent-conversation?session=s&message=1'), '/agent-conversation')
  for (const path of ['/dashboard', '/subconscious', '/search', '/browser', '/browser/id', '/article/a',
    '/multi-agent/a', '/snapshots/s', ...NAV.map(item => item.path), ...tabs.DASHBOARD_QUICK_LINKS.map(item => item.path)]) {
    assert.equal(browserRoute('#' + path + '?project=p'), null, path)
    assert.equal(browserRoute(path), null, path)
  }
  for (const path of ['/subconscious', '/system', '/search', '/browser']) assert.equal(tabs.isDashboardRoute(path), false)
})

test('conversation links preserve session and originating page details', () => {
  const origin = '#/?group=记忆'
  const href = agentConversationHref('a/b & c', 42, origin)
  assert.equal(routeFromHash(href), '/agent-conversation')
  assert.deepEqual(Object.fromEntries(new URLSearchParams(href.split('?')[1])), {
    session: 'a/b & c', message: '42', from: origin,
  })
})
