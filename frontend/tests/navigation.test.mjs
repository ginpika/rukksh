import test from 'node:test'
import assert from 'node:assert/strict'
import { tabs, agentConversationHref, isKnownRoute, routeFromHash } from './appRoutes.mjs'
const NAV = tabs.DASHBOARD_TOOLS

test('economy and standalone group chat routes are removed from navigation', () => {
  for (const removed of ['/economy', '/economy/research', '/economy/database', '/economy/market', '/economy/stock', '/groups', '/collaboration', '/roundtable', '/workflow']) {
    assert.equal(NAV.some(item => item.path === removed), false, removed)
    assert.equal(isKnownRoute(removed), false, removed)
  }
})

test('malformed encoded deep links fall back to a missing page without breaking navigation', () => {
  for (const prefix of ['#/multi-agent/', '#/article/']) {
    assert.equal(isKnownRoute(routeFromHash(prefix + '%E5%82')), false)
    assert.equal(isKnownRoute(routeFromHash(prefix + encodeURIComponent('测试'))), true)
  }
})

test('every Dashboard shortcut opens its own tab next to the pinned overview', () => {
  const paths = new Set()
  for (const item of [...NAV, ...tabs.DASHBOARD_QUICK_LINKS]) {
    assert.equal(paths.has(item.path), false, item.path)
    paths.add(item.path)
    assert.equal(routeFromHash(item.href), item.path)
    assert.ok(tabs.isDashboardRoute(item.path))
    const state = tabs.createInitialDashboardTabs(item.href)
    assert.equal(state.activeId, item.path)
    assert.deepEqual(state.tabs.map(tab => tab.id), ['/dashboard', item.path])
    assert.equal(state.tabs[1].title, item.tabTitle ?? item.label)
  }
})

test('direct links keep the profile and memory operations in separate tabs', () => {
  const initial = tabs.createInitialDashboardTabs('#/memory/profile')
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

test('old system links retain query parameters', () => {
  assert.equal(tabs.normalizeDashboardHash('#/subconscious?tab=tools'), '#/system?tab=tools')
})

test('conversation links preserve session and originating page details', () => {
  const origin = '#/search?q=记忆&mode=rag'
  const href = agentConversationHref('a/b & c', 42, origin)
  assert.equal(routeFromHash(href), '/agent-conversation')
  assert.deepEqual(Object.fromEntries(new URLSearchParams(href.split('?')[1])), {
    session: 'a/b & c', message: '42', from: origin,
  })
})
