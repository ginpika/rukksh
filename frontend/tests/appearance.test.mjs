import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import vm from 'node:vm'
import ts from 'typescript'

const source = readFileSync(new URL('../src/appearance.ts', import.meta.url), 'utf8')
const script = new vm.Script(ts.transpileModule(source, {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
}).outputText)

function start(entries = {}, writable = true) {
  const data = new Map(Object.entries(entries))
  const root = { dataset: {}, style: {} }
  const media = { matches: false, addEventListener(event, callback) { this[event] = callback } }
  const api = {}
  script.runInNewContext({
    exports: api,
    require: () => ({ useSyncExternalStore: (_, snapshot) => snapshot() }),
    window: { matchMedia: () => media },
    document: { documentElement: root, getElementById: () => null },
    localStorage: {
      getItem: key => data.get(key) ?? null,
      setItem(key, value) {
        if (!writable) throw new Error('Storage unavailable')
        data.set(key, value)
      },
      removeItem: key => data.delete(key),
    },
  })
  api.initAppearance()
  return { api, data, root, media }
}

test('only the color scheme migrates, unrelated preferences stay intact', () => {
  for (const [key, field, mode] of [['v3', 'appearance', 'light'], ['v4', 'schemeMode', 'dark']]) {
    const { data, root } = start({
      ['rukksh.theme.' + key]: JSON.stringify({ [field]: mode, overrides: { background: 'red' } }),
      other: 'saved',
    })
    assert.deepEqual(Object.fromEntries(data), { 'rukksh.appearance': mode, other: 'saved' })
    assert.deepEqual(root.dataset, { scheme: mode })
    assert.equal(root.style.colorScheme, mode)
  }
})

test('the saved preference takes priority, and system changes only affect automatic mode', () => {
  const { api, data, media, root } = start({
    'rukksh.appearance': 'system', 'rukksh.theme.v4': '{"schemeMode":"dark"}',
  })
  assert.equal(root.dataset.scheme, 'light')
  media.matches = true
  media.change()
  assert.equal(api.useAppearance().scheme, 'dark')
  assert.equal(data.get('rukksh.appearance'), 'system')
  api.setSchemeMode('dark')
  media.matches = false
  media.change()
  assert.equal(root.dataset.scheme, 'dark')
  api.setSchemeMode('system')
  assert.equal(root.dataset.scheme, 'light')
})

test('invalid data and disabled storage still allow in-memory switching', () => {
  const { api, data, root } = start({ 'rukksh.theme.v4': '{' }, false)
  assert.equal(api.useAppearance().schemeMode, 'system')
  api.setSchemeMode('dark')
  assert.equal(root.dataset.scheme, 'dark')
  assert.equal(data.get('rukksh.theme.v4'), '{')
})

test('activation removes previous application assets without touching other caches', async () => {
  const caches = new Set(['rukksh-pwa-v1', 'rukksh-pwa-v2', 'other-app'])
  const listeners = {}
  let claimed = false
  vm.runInNewContext(readFileSync(new URL('../public/sw.js', import.meta.url), 'utf8'), {
    self: {
      addEventListener: (event, callback) => { listeners[event] = callback },
      clients: { claim: () => { claimed = true } },
    },
    caches: {
      keys: async () => [...caches],
      delete: async key => caches.delete(key),
    },
  })
  let activation
  listeners.activate({ waitUntil: promise => { activation = promise } })
  await activation
  assert.equal(claimed, true)
  assert.deepEqual([...caches], ['rukksh-pwa-v2', 'other-app'])
})
