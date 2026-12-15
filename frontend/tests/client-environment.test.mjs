import assert from 'node:assert/strict'
import test from 'node:test'
import { readFileSync } from 'node:fs'
import ts from 'typescript'

const source = readFileSync(new URL('../src/api/clientEnvironment.ts', import.meta.url), 'utf8')
const desktop = new URL('../src/api/desktop.ts', import.meta.url).href
const code = ts.transpileModule(source, { compilerOptions: {
  target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ES2022,
} }).outputText.replace("'./desktop'", JSON.stringify(desktop))
const { clientContext, clientSharing } = await import('data:text/javascript;base64,' + Buffer.from(code).toString('base64'))

const defaults = { basic: true, hardware: false, ip: false, proxy: false }
const requests = []
let prefs
const ua = 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 Chrome/146.0.0.0 Safari/537.36'
const hints = {
  platform: 'macOS',
  async getHighEntropyValues(fields) {
    requests.push(fields)
    return { platformVersion: '26.4.0', architecture: 'arm', model: '', ignored: 'secret' }
  },
}
test.beforeEach(() => {
  requests.length = 0
  prefs = null
  globalThis.localStorage = { getItem: () => prefs, setItem: (_key, value) => { prefs = value } }
  globalThis.window = {}
  Object.defineProperty(globalThis, 'navigator', { configurable: true, value: {
    userAgent: ua, hardwareConcurrency: 8, userAgentData: hints,
  } })
})

test('Chrome uses platform hints without requesting hardware or forwarding raw UA', async () => {
  const result = await clientContext()
  assert.deepEqual(result.share, defaults)
  assert.deepEqual(requests, [['platformVersion']])
  assert.equal(result.browser, 'Chrome')
  assert.equal(result.osVersion, '26.4.0')
  assert.ok(result.timeZone)
  assert.doesNotMatch(JSON.stringify(result), /10_15_7|architecture|model|arm|logicalProcessors|secret/)
})

test('reduced or blocked user agent hints do not invent Mac versions or models', async () => {
  navigator.userAgentData = { async getHighEntropyValues() { throw new Error('blocked') } }
  const result = await clientContext()
  assert.equal(result.os, 'macOS')
  assert.equal(result.osVersion, undefined)
  assert.equal(result.model, undefined)
})

test('each permission is independent and disabling all skips collection', async () => {
  const disabled = { ...defaults, basic: false }
  await clientSharing({ ...disabled, ip: true })
  assert.deepEqual(await clientContext(), { share: { ...disabled, ip: true } })
  await clientSharing(disabled)
  assert.equal(await clientContext(), undefined)
  assert.equal(requests.length, 0)
  await clientSharing({ ...disabled, hardware: true })
  const result = await clientContext()
  assert.deepEqual(requests, [['architecture', 'model']])
  assert.equal(result.architecture, 'arm')
  assert.equal(result.timeZone, undefined)
  assert.equal(result.model, undefined)
})

test('desktop uses native data and does not identify its WebView as Chrome', async () => {
  window.__TAURI_INTERNALS__ = {}
  window.__TAURI__ = { core: { invoke: async () => ({
    share: { ...defaults, hardware: true, proxy: true }, os: 'macOS', osVersion: '26.4',
    family: 'MacBook Pro', chip: 'Apple M5', proxySignal: 'system', other: 'secret',
  }) } }
  const result = await clientContext()
  assert.equal(result.client, 'desktop')
  assert.equal(result.browser, 'WebKit')
  assert.equal(result.osVersion, '26.4')
  assert.equal(result.family, 'MacBook Pro')
  assert.equal(result.chip, 'Apple M5')
  assert.equal(result.proxySignal, 'system')
  assert.equal(requests.length, 0)
  assert.doesNotMatch(JSON.stringify(result), /secret/)
  delete window.__TAURI__
  assert.equal(await clientContext(), undefined)
})
