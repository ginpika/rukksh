import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import ts from 'typescript'
function moduleUrl(relative, rewrite = s => s) {
  const code = ts.transpileModule(readFileSync(new URL(relative, import.meta.url), 'utf8'), { compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ES2022 } }).outputText
  return 'data:text/javascript;base64,' + Buffer.from(rewrite(code)).toString('base64')
}
const nav = moduleUrl('../src/shell/nav.ts')
const { NAV } = await import(nav)
const { isKnownRoute, routeFromHash } = await import(moduleUrl('../src/shell/routes.ts', s => s.replace("'./nav'", `'${nav}'`)))
const { historyPage, appendEvent, rewindPreview } = await import(moduleUrl('../src/pages/groupTimeline.ts'))
const message = (id, sessionId = 'A', role = 'user') => ({ id, sessionId, role, content: '消息' + id })

test('group chat lives on the home conversation route and legacy standalone routes are removed', () => {
  const removed = ['/groups', '/collaboration', '/roundtable', '/workflow']
  assert.deepEqual(NAV.filter(n => removed.includes(n.path)), [])
  for (const route of removed) {
    assert.equal(isKnownRoute(route), false, route)
  }
  assert.equal(routeFromHash('#/?group=a'), '/')
  assert.equal(routeFromHash('#/?groupProject=p1'), '/')
  assert.equal(isKnownRoute('/'), true)
})

test('backward pagination reserves the extra row and never overlaps the visible tail', () => {
  const rows = Array.from({ length: 62 }, (_, i) => message(i + 1))
  const page = historyPage('A', [message(3, 'B'), ...rows])
  assert.equal(page.hasOlder, true)
  assert.equal(page.messages.length, 60)
  const prior = historyPage('A', rows.slice(0, 4), page.messages[0].id)
  assert.equal(prior.hasOlder, false)
  assert.deepEqual([...prior.messages, ...page.messages], rows)
})

test('out of order stream messages stay in their group and replay replaces an event once', () => {
  const original = [message(1), message(3)]
  assert.equal(appendEvent('A', original, message(2, 'B')), original)
  const once = appendEvent('A', original, message(2))
  assert.deepEqual(appendEvent('A', once, message(2)), [message(1), message(2), message(3)])
  assert.equal(original.length, 2)
})

test('rewind requires an existing same-group user message and counts all subsequent rows', () => {
  const rows = [message(1), message(3), message(4, 'A', 'event'), message(5, 'A', 'peer')]
  for (const bad of [message(1, 'B'), message(2), message(4), rows[3]]) assert.equal(rewindPreview('A', rows, bad), null)
  assert.equal(rewindPreview('A', [...rows, message(7, 'B')], rows[0]), null)
  assert.deepEqual(rewindPreview('A', rows, rows[1]), { last: 5, count: 3 })
})
