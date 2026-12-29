import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import ts from 'typescript'

function transpile(relative) {
  return ts.transpileModule(readFileSync(new URL(relative, import.meta.url), 'utf8'), {
    compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ES2022 },
  }).outputText
}

const interactionHelper = `function interactionTime(session) {
  return session.lastInteractionAt ?? (Date.parse(session.updatedAt ?? '') || 0)
}\n`

const sidebarSource = transpile('../src/pages/agent/sidebarView.ts')
  .replace(/import\s*\{[^}]*\}\s*from\s*['"]\.\/homeSearchModel['"];?/, interactionHelper)

const {
  SIDEBAR_VIEW_KEY,
  readSidebarView,
  writeSidebarView,
  visibleSidebarProjects,
  activeSidebarSessions,
  pinnedSidebarSessions,
  recentSidebarSessions,
  sessionsByProject,
} = await import('data:text/javascript;base64,' + Buffer.from(sidebarSource).toString('base64'))

test('readSidebarView and writeSidebarView default to agent and persist agent-minimal and project cleanly', () => {
  const map = new Map()
  const storage = {
    getItem: key => map.get(key) ?? null,
    setItem: (key, value) => map.set(key, value),
  }

  assert.equal(readSidebarView(storage), 'agent')
  writeSidebarView('agent-minimal', storage)
  assert.equal(map.get(SIDEBAR_VIEW_KEY), 'agent-minimal')
  assert.equal(readSidebarView(storage), 'agent-minimal')

  writeSidebarView('project', storage)
  assert.equal(map.get(SIDEBAR_VIEW_KEY), 'project')
  assert.equal(readSidebarView(storage), 'project')

  map.set(SIDEBAR_VIEW_KEY, 'unknown')
  assert.equal(readSidebarView(storage), 'agent')

  // Restricted storage should never throw.
  const broken = {
    getItem() { throw new Error('blocked') },
    setItem() { throw new Error('blocked') },
  }
  assert.equal(readSidebarView(broken), 'agent')
  assert.doesNotThrow(() => writeSidebarView('agent-minimal', broken))
  assert.doesNotThrow(() => writeSidebarView('project', broken))
})

test('visibleSidebarProjects filters inactive projects unless currently active', () => {
  const projects = [
    { id: 'p1', name: 'rukksh', status: 'active' },
    { id: 'p2', name: 'old-archived', status: 'archived' },
    { id: 'p3', name: 'bootfs', status: '' },
    { id: 'p4', name: 'deleted', status: 'deleted' },
  ]

  assert.deepEqual(visibleSidebarProjects(projects).map(p => p.id), ['p1', 'p3'])
  assert.deepEqual(visibleSidebarProjects(projects, 'p2').map(p => p.id), ['p1', 'p2', 'p3'])
})

test('sessionsByProject groups bound sessions newest-first and omits unbound sessions', () => {
  const now = Date.now()
  const sessions = [
    { id: 's-unbound', projectId: null, lastInteractionAt: now + 5000 },
    { id: 's-old', projectId: 'p1', lastInteractionAt: now - 5000 },
    { id: 's-new', projectId: 'p1', lastInteractionAt: now },
    { id: 's-p2', projectId: 'p2', updatedAt: new Date(now - 1000).toISOString() },
  ]

  const grouped = sessionsByProject(sessions)
  assert.equal(grouped.has(null), false)
  assert.deepEqual(grouped.get('p1')?.map(s => s.id), ['s-new', 's-old'])
  assert.deepEqual(grouped.get('p2')?.map(s => s.id), ['s-p2'])
})

test('pinnedSidebarSessions, recentSidebarSessions and activeSidebarSessions partition active sessions cleanly', () => {
  const now = Date.now()
  const sessions = [
    { id: 's1', projectId: null, pinned: true, pinnedAt: now - 2000, lastInteractionAt: now - 100 },
    { id: 's2', projectId: 'p1', pinned: true, pinnedAt: now - 500, lastInteractionAt: now - 5000 },
    { id: 's3', projectId: 'p1', pinned: false, lastInteractionAt: now - 1000 },
    { id: 's4', projectId: null, lastInteractionAt: now - 3000 },
    { id: 's5', projectId: 'p1', pinned: true, pinnedAt: now, archived: true, lastInteractionAt: now },
  ]

  assert.deepEqual(activeSidebarSessions(sessions).map(s => s.id), ['s1', 's2', 's3', 's4'])
  assert.deepEqual(pinnedSidebarSessions(sessions).map(s => s.id), ['s2', 's1'])
  assert.deepEqual(recentSidebarSessions(sessions).map(s => s.id), ['s3', 's4'])
  assert.deepEqual(sessionsByProject(sessions).get('p1')?.map(s => s.id), ['s3', 's2'])
})
