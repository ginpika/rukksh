import assert from 'node:assert/strict'
import fs from 'node:fs'
import path from 'node:path'
import test from 'node:test'
import vm from 'node:vm'
import { fileURLToPath } from 'node:url'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const ROOT = path.resolve(__dirname, '..', '..')
const DESKTOP_DIR = path.join(ROOT, 'desktop')
const UI_HTML = path.join(DESKTOP_DIR, 'ui', 'index.html')

function readUtf8(relPath) {
  return fs.readFileSync(path.join(ROOT, relPath), 'utf8')
}

function makeClassList(initial = []) {
  const set = new Set(initial)
  return {
    add(...names) {
      for (const n of names) if (n) set.add(n)
    },
    remove(...names) {
      for (const n of names) set.delete(n)
    },
    toggle(name, force) {
      if (force === undefined) {
        if (set.has(name)) {
          set.delete(name)
          return false
        }
        set.add(name)
        return true
      }
      if (force) set.add(name)
      else set.delete(name)
      return Boolean(force)
    },
    contains(name) {
      return set.has(name)
    },
    toString() {
      return [...set].join(' ')
    },
  }
}

function makeEl(tag = 'div', id = '') {
  const attrs = new Map()
  const listeners = new Map()
  let text = ''
  const el = {
    tagName: tag.toUpperCase(),
    id,
    value: '',
    disabled: false,
    hidden: false,
    focused: false,
    title: '',
    type: '',
    placeholder: '',
    alt: '',
    src: '',
    href: '',
    files: [],
    dataset: {},
    style: {},
    className: '',
    children: [],
    parentNode: null,
    classList: makeClassList(),
    set textContent(v) {
      text = v === null || v === undefined ? '' : String(v)
      if (text === '') el.children = []
    },
    get textContent() {
      if (text) return text
      return el.children.map((c) => c.textContent).join('')
    },
    setAttribute(k, v) {
      attrs.set(k, String(v))
      if (k === 'class') el.className = String(v)
    },
    getAttribute(k) {
      return attrs.has(k) ? attrs.get(k) : null
    },
    appendChild(child) {
      child.parentNode = el
      el.children.push(child)
      return child
    },
    append(...nodes) {
      for (const n of nodes) {
        if (typeof n === 'string') text += n
        else el.appendChild(n)
      }
    },
    remove() {
      if (!el.parentNode) return
      el.parentNode.children = el.parentNode.children.filter((c) => c !== el)
      el.parentNode = null
    },
    contains(target) {
      if (!target) return false
      if (target === el) return true
      return el.children.some((c) => c.contains(target))
    },
    scrollIntoView() {},
    focus() {
      el.focused = true
    },
    click() {
      return el.dispatchEvent('click', { target: el })
    },
    querySelector(sel) {
      if (sel === 'use') {
        if (!el._use) {
          el._use = makeEl('use')
          el.appendChild(el._use)
        }
        return el._use
      }
      return null
    },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, [])
      listeners.get(type).push(fn)
    },
    dispatchEvent(type, extra = {}) {
      const event = {
        type,
        target: extra.target || el,
        defaultPrevented: false,
        preventDefault() {
          this.defaultPrevented = true
        },
        stopPropagation() {},
        ...extra,
      }
      const list = listeners.get(type) || []
      const results = list.map((fn) => fn(event))
      return Promise.all(results)
    },
  }
  return el
}

function flushMicrotasks() {
  return new Promise((resolve) => setTimeout(resolve, 0))
}

function runLauncherSandbox({
  brand = { name: 'Rukksh', slug: 'rukksh' },
  history = [],
  platform = 'MacIntel',
  invokeHandler,
} = {}) {
  const html = fs.readFileSync(UI_HTML, 'utf8')
  const elements = new Map()
  for (const [tag, name, id] of html.matchAll(/<(\w+)\b[^>]*\bid="([^"]+)"[^>]*>/g)) {
    assert.equal(elements.has(id), false, 'duplicate id ' + id)
    const el = makeEl(name, id)
    el.hidden = /\shidden\b/.test(tag)
    elements.set(id, el)
  }
  const storage = new Map([['desktop_remote_hosts', JSON.stringify(history)]])
  const docListeners = new Map()
  const documentMock = {
    title: '',
    documentElement: {
      dataset: {},
      style: {},
    },
    body: {
      dataset: { phase: 'idle' },
      classList: makeClassList(),
    },
    getElementById(id) {
      return elements.get(id) || null
    },
    createElement(tag) {
      return makeEl(tag)
    },
    querySelectorAll(sel) {
      if (sel === '#rz i') return []
      return []
    },
    addEventListener(type, fn) {
      if (!docListeners.has(type)) docListeners.set(type, [])
      docListeners.get(type).push(fn)
    },
    async dispatchEvent(type, eventInit = {}) {
      const ev = {
        type,
        preventDefault() {},
        ...eventInit,
      }
      for (const fn of docListeners.get(type) || []) {
        await fn(ev)
      }
    },
  }

  const invokes = []
  const tauriListeners = new Map()

  const windowListeners = new Map()
  const windowMock = {
    __BRAND__: brand,
    navigator: { platform },
    document: documentMock,
    addEventListener(type, fn) {
      if (!windowListeners.has(type)) windowListeners.set(type, [])
      windowListeners.get(type).push(fn)
    },
    removeEventListener(type, fn) {
      if (!windowListeners.has(type)) return
      windowListeners.set(
        type,
        windowListeners.get(type).filter((f) => f !== fn),
      )
    },
    localStorage: {
      getItem: (k) => (storage.has(k) ? storage.get(k) : null),
      setItem: (k, v) => storage.set(k, String(v)),
    },
    URL,
    Image: class {},
    FileReader: class {},
    __TAURI__: {
      core: {
        invoke: async (cmd, args = {}) => {
          invokes.push({ cmd, args })
          return invokeHandler ? invokeHandler(cmd, args) : null
        },
      },
      event: {
        listen: async (name, cb) => {
          tauriListeners.set(name, cb)
          return () => tauriListeners.delete(name)
        },
      },
    },
  }

  const ctx = vm.createContext({
    ...windowMock,
    window: null,
    console,
    setTimeout,
    clearTimeout,
  })
  ctx.window = ctx

  new vm.Script(readUtf8('desktop/ui/launcher.js')).runInContext(ctx)

  return {
    el: (id) => elements.get(id),
    doc: documentMock,
    storage,
    invokes,
    emitWindow: name => windowListeners.get(name)?.forEach(fn => fn()),
    emitTauri: (name, payload) => tauriListeners.get(name)?.({ payload }),
  }
}

test('mail adaptation and legacy shell artifacts are completely removed', () => {
  for (const rel of [
    'desktop/src/mail_appearance.rs',
    'desktop/ui/mail-appearance.js',
    'desktop/tests/mail-appearance.test.cjs',
  ]) {
    assert.equal(fs.existsSync(path.join(ROOT, rel)), false, `${rel} should be removed`)
  }

  const cargoToml = readUtf8('desktop/Cargo.toml')
  const configRs = readUtf8('desktop/src/config.rs')
  const mainRs = readUtf8('desktop/src/main.rs')
  const indexHtml = readUtf8('desktop/ui/index.html')

  assert.equal(cargoToml.includes('unstable'), false, 'desktop/Cargo.toml should not enable tauri unstable feature')
  assert.equal(configRs.includes('mail_url'), false, 'config.rs should not have mail_url')

  for (const removedSymbol of ['mail_appearance', 'MAIL_WEBVIEW', 'desktop_save_mail_url', 'desktop_show_mail']) {
    assert.equal(mainRs.includes(removedSymbol), false, `main.rs should not contain ${removedSymbol}`)
  }

  for (const removedUi of [
    'mail-appearance',
    'desktop_show_mail',
    'desktop_save_mail_url',
    'nav-rail',
    '#about',
    'user-chip',
    'acrylic',
  ]) {
    assert.equal(indexHtml.includes(removedUi), false, `index.html should not contain legacy/mail token ${removedUi}`)
  }
})

test('launcher limits the home screen to identity and instance controls and bundles both landscapes', () => {
  const indexHtml = readUtf8('desktop/ui/index.html')
  const css = readUtf8('desktop/ui/launcher.css')
  const home = indexHtml.match(/<section id="home"[\s\S]*?<\/section>/)[0]
  const heading = home.match(/<h1>([\s\S]*?)<\/h1>/)[1]
  assert.match(heading, /<img [^>]*src="icon-128x128\.png"[^>]*>\s*<span id="brand-name">/)
  assert.doesNotMatch(heading, /<svg/)
  const actions = [...home.matchAll(/<button[^>]+id="([^"]+)"/g)].map(m => m[1])
  assert.deepEqual(actions, ['account-btn', 'session-relogin', 'session-dismiss', 'choose-local', 'open-remote'])
  assert.match(indexHtml, /<script defer src="launcher.js">/)
  assert.match(indexHtml, /href="launcher.css"/)
  assert.match(css, /prefers-color-scheme: dark/)
  assert.ok(!indexHtml.includes('appearance-btn'))
  for (const name of ['lake-day.webp', 'lake-night.webp']) {
    assert.ok(css.includes(name))
    assert.ok(fs.statSync(path.join(DESKTOP_DIR, 'ui', name)).size > 0)
  }
  const sprite = readUtf8('desktop/ui/lucide.svg')
  for (const [, name] of (indexHtml + readUtf8('desktop/ui/launcher.js')).matchAll(/lucide\.svg#([a-z-]+)/g)) {
    assert.ok(sprite.includes('id="' + name + '"'), 'missing icon ' + name)
  }

  for (const iconFile of ['icon-64x64.png', 'icon-128x128.png']) {
    const desktopBuf = fs.readFileSync(path.join(DESKTOP_DIR, 'ui', iconFile))
    const frontendBuf = fs.readFileSync(path.join(ROOT, 'frontend', 'public', iconFile))
    assert.equal(desktopBuf.equals(frontendBuf), true, `${iconFile} should match frontend/public/${iconFile}`)
  }

  // macOS uses native Tauri decorations + overlay titlebar + Unified toolbar traffic lights
  // instead of hand-drawn CSS traffic light buttons.
  const mainRs = readUtf8('desktop/src/main.rs')
  assert.ok(mainRs.includes('.decorations(cfg!(target_os = "macos"))'))
  assert.ok(mainRs.includes('.transparent(!cfg!(target_os = "macos"))'))
  assert.ok(mainRs.includes('tauri::TitleBarStyle::Overlay'))
  assert.ok(mainRs.includes('.hidden_title(true)'))
  assert.ok(mainRs.includes('NSWindowToolbarStyle::Unified'))

  for (const legacyColor of ['#ff5f57', '#febc2e', '#28c840']) {
    assert.equal(indexHtml.includes(legacyColor), false, `index.html should not draw fake traffic light ${legacyColor}`)
  }
  assert.match(css, /body\.is-mac\s+#rz[\s\S]*body\.is-mac\s+\.win-controls\s*\{[\s\S]*display:\s*none/)
})

test('macOS launcher restores the traffic light inset even if a resize reply arrives late', async () => {
  const replies = []
  const sandbox = runLauncherSandbox({
    invokeHandler: cmd => {
      if (cmd === 'plugin:window|is_fullscreen') return new Promise(resolve => replies.push(resolve))
      if (cmd === 'desktop_users') return { current: 'local', local: { name: '本地用户', avatar: '' } }
      if (cmd === 'desktop_state') return { mode: 'local', phase: 'idle' }
      return null
    },
  })
  const fullscreen = () => sandbox.doc.body.classList.contains('is-fullscreen')
  replies.shift()(true)
  await flushMicrotasks()
  assert.equal(fullscreen(), true)
  sandbox.emitWindow('resize')
  sandbox.emitWindow('rukksh:fullscreenchange')
  assert.equal(replies.length, 2)
  replies[1](false)
  await flushMicrotasks()
  assert.equal(fullscreen(), false)
  replies[0](true)
  await flushMicrotasks()
  assert.equal(fullscreen(), false)
})

const localUsers = { current: 'local', local: { name: '本地用户', avatar: '' }, sso: null }
const signedIn = {
  ...localUsers, current: 'sso',
  sso: { name: 'Ginpika', avatar: '', email: 'ginpika@example.com' },
}

async function launch({ state = {}, users = localUsers, commands = {}, ...opts } = {}) {
  const sandbox = runLauncherSandbox({
    ...opts,
    invokeHandler: (cmd, args) => {
      if (cmd in commands) return commands[cmd](args)
      if (cmd === 'desktop_state') return { mode: 'local', phase: 'idle', ...state }
      if (cmd === 'desktop_users') return structuredClone(users)
      if (cmd === 'desktop_hostid_base') return 'https://hostid.example.com'
      if (cmd === 'desktop_switch_user') return { ...structuredClone(users), current: args.kind }
      return null
    },
  })
  await flushMicrotasks()
  return sandbox
}

test('only Windows uses the integrated launcher title bar', async () => {
  for (const platform of ['Win32', 'MacIntel', 'Linux x86_64']) {
    const { doc } = await launch({ platform })
    assert.equal(doc.body.classList.contains('is-windows'), platform === 'Win32')
  }
})

test('home uses injected branding and follows the macOS system theme', async () => {
  const { doc, el, invokes } = await launch()
  assert.equal(doc.title, 'Rukksh')
  assert.equal(el('brand-name').textContent, 'Rukksh')
  assert.equal(el('remote-url').placeholder, 'https://rukksh.example.com')
  assert.ok(doc.body.classList.contains('is-mac'))
  assert.ok(invokes.some(c => c.cmd === 'plugin:window|set_theme' && c.args.value === null))
  assert.ok(invokes.some(c => c.cmd === 'plugin:window|is_fullscreen'))
  assert.equal(el('account-btn-name').textContent, '本地用户')
  assert.equal(el('account-btn-sub').textContent, '未登录 HostID')
  for (const id of ['account-panel', 'remote-expand', 'session-banner', 'detail']) assert.ok(el(id).hidden)
  assert.equal(el('choose-local-label').textContent, '进入本地实例')
  await el('choose-local').click()
  assert.equal(invokes.at(-1).cmd, 'desktop_choose_local')
})

test('account management switches identities, edits local profile, cancels drafts and signs out', async () => {
  const { doc, el, invokes, emitTauri } = await launch({ users: signedIn })
  assert.equal(el('account-btn-avatar').textContent, 'G')
  assert.equal(el('account-btn-name').textContent, 'Ginpika')
  assert.equal(el('account-btn-sub').textContent, 'HostID SSO')
  await el('account-btn').click()
  assert.ok(el('home').hidden)
  assert.equal(el('account-panel').hidden, false)
  assert.ok(el('local-editor').hidden)
  assert.ok(el('hostid-form').hidden)
  assert.equal(el('sso-profile').hidden, false)
  assert.equal(el('sso-host').textContent, 'hostid.example.com')
  assert.equal(el('sso-email').textContent, signedIn.sso.email)
  assert.equal(el('sso-user').getAttribute('aria-pressed'), 'true')

  await el('local-user').click()
  assert.equal(invokes.at(-1).cmd, 'desktop_switch_user')
  assert.equal(invokes.at(-1).args.kind, 'local')
  assert.equal(el('local-user').getAttribute('aria-pressed'), 'true')
  assert.equal(el('sso-user').getAttribute('aria-pressed'), 'false')
  await el('toggle-local-editor').click()
  assert.ok(el('local-name').focused)
  el('local-name').value = '未保存'
  await el('cancel-local').click()
  assert.equal(el('local-name').value, '本地用户')
  await el('toggle-local-editor').click()
  await doc.dispatchEvent('keydown', { key: 'Escape' })
  assert.ok(el('local-editor').hidden)
  assert.equal(el('account-panel').hidden, false)
  await el('toggle-local-editor').click()
  el('local-name').value = ' 工作区用户 '
  await el('local-name').dispatchEvent('keydown', { key: 'Enter', isComposing: true })
  assert.ok(!invokes.some(c => c.cmd === 'desktop_save_local_user'))
  await el('save-local').click()
  assert.equal(invokes.at(-1).args.name, '工作区用户')
  assert.equal(el('account-btn-avatar').textContent, '工')
  assert.equal(el('account-btn-name').textContent, '工作区用户')
  assert.ok(el('local-editor').hidden)
  await el('sso-user').click()
  assert.equal(invokes.at(-1).args.kind, 'sso')
  await el('logout-sso').click()
  assert.equal(invokes.at(-1).cmd, 'desktop_logout_hostid')
  emitTauri('rukksh://user', localUsers)
  assert.equal(el('hostid-form').hidden, false)
  await doc.dispatchEvent('keydown', { key: 'Escape' })
  assert.ok(el('account-panel').hidden)
  assert.ok(el('account-btn').focused)
})

test('expired HostID login supports relogin, address correction and dismissal', async () => {
  const { el, invokes, doc } = await launch({
    platform: 'Win32',
    state: { sessionExpired: true },
    commands: { desktop_relogin_hostid: () => { throw new Error('请先输入 HostID 服务端地址') } },
  })
  assert.equal(doc.body.classList.contains('is-mac'), false)
  assert.ok(invokes.some(c => c.cmd === 'plugin:window|is_maximized'))
  assert.ok(!invokes.some(c => c.cmd === 'plugin:window|set_theme'))
  assert.equal(el('session-banner').hidden, false)
  assert.equal(el('sso-badge').textContent, '会话已失效')
  assert.equal(el('login-hostid').textContent, '重新登录')
  await el('session-relogin').click()
  assert.equal(el('account-panel').hidden, false)
  assert.ok(el('hostid-url').focused)
  assert.match(el('detail').textContent, /请先输入/)
  await el('hostid-form').dispatchEvent('submit')
  assert.equal(invokes.at(-1).cmd, 'desktop_login_hostid')
  assert.equal(invokes.at(-1).args.url, 'https://hostid.example.com')
  await el('account-back').click()
  await el('session-dismiss').click()
  assert.ok(el('session-banner').hidden)
  assert.equal(invokes.at(-1).cmd, 'desktop_dismiss_session_notice')
})

test('remote form keeps its draft, validates before persistence, and removes individual recent sites', async () => {
  const history = ['https://api.example.com', 'https://dev.example.com/', 'https://user:pw@example.com']
  const { doc, el, invokes, storage, emitTauri } = await launch({ history, state: { remoteBaseUrl: history[0] } })
  await el('open-remote').click()
  assert.equal(el('remote-expand').hidden, false)
  assert.ok(el('home').hidden)
  assert.equal(el('remote-url').value, history[0])
  assert.equal(el('remote-hosts').children.length, 2)
  for (const invalid of ['', 'ftp://example.com', 'https://api.example.com/?key=abc', history[2], 'https://test/#x']) {
    el('remote-url').value = invalid
    await el('remote-form').dispatchEvent('submit')
    assert.equal(el('detail').className, 'danger')
  }
  assert.ok(!invokes.some(c => c.cmd === 'desktop_choose_remote'))
  await el('remote-hosts').children[1].children[0].click()
  assert.equal(el('remote-url').value, 'https://dev.example.com')
  await el('remote-hosts').children[0].children[1].click()
  assert.deepEqual(JSON.parse(storage.get('desktop_remote_hosts')), ['https://dev.example.com'])
  await doc.dispatchEvent('keydown', { key: 'Escape' })
  assert.ok(el('remote-expand').hidden)
  assert.ok(el('open-remote').focused)
  await el('open-remote').click()
  assert.equal(el('remote-url').value, 'https://dev.example.com')
  el('remote-url').value = 'https://remote.example.com/instance/'
  await el('remote-form').dispatchEvent('submit')
  assert.equal(invokes.at(-1).cmd, 'desktop_choose_remote')
  assert.equal(invokes.at(-1).args.url, 'https://remote.example.com/instance')
  const remote = { mode: 'remote', remoteBaseUrl: 'https://remote.example.com/instance/' }
  emitTauri('rukksh://status', { ...remote, phase: 'error', detail: '无法连接' })
  assert.deepEqual(JSON.parse(storage.get('desktop_remote_hosts')), ['https://dev.example.com'])
  await el('remote-form').dispatchEvent('submit')
  emitTauri('rukksh://status', { ...remote, phase: 'entering' })
  assert.deepEqual(JSON.parse(storage.get('desktop_remote_hosts')), [
    'https://remote.example.com/instance', 'https://dev.example.com',
  ])
})

test('delayed snapshots cannot replace a newer user or a remote address being edited', async () => {
  let resolveStatus
  let resolveUsers
  const { el, emitTauri } = await launch({
    commands: {
      desktop_state: () => new Promise(resolve => { resolveStatus = resolve }),
      desktop_users: () => new Promise(resolve => { resolveUsers = resolve }),
    },
  })
  await el('open-remote').click()
  el('remote-url').value = 'https://draft.example.com'
  emitTauri('rukksh://user', signedIn)
  resolveUsers(localUsers)
  resolveStatus({ phase: 'idle', remoteBaseUrl: 'https://old.example.com' })
  await flushMicrotasks()
  assert.equal(el('account-btn-name').textContent, 'Ginpika')
  assert.equal(el('remote-url').value, 'https://draft.example.com')
})

test('resuming an instance preserves its route and requires the same remote deployment path', async () => {
  const remoteBaseUrl = 'https://remote.example.com/a'
  const { el, invokes, emitTauri } = await launch({
    state: { mode: 'remote', remoteBaseUrl, instance: { mode: 'remote', url: remoteBaseUrl + '/#/graph' } },
  })
  assert.equal(el('remote-expand').hidden, false)
  assert.equal(el('remote-label').textContent, '回到远程实例')
  await el('remote-form').dispatchEvent('submit')
  assert.equal(invokes.at(-1).cmd, 'desktop_show_instance')
  el('remote-url').value = 'https://remote.example.com/b'
  await el('remote-url').dispatchEvent('input')
  assert.equal(el('remote-label').textContent, '连接')
  assert.ok(el('remote-tag').hidden)
  await el('remote-form').dispatchEvent('submit')
  assert.equal(invokes.at(-1).cmd, 'desktop_choose_remote')
  await el('remote-back').click()
  emitTauri('rukksh://user', signedIn)
  assert.equal(el('home').hidden, false)
  emitTauri('rukksh://status', { mode: 'local', phase: 'idle', instance: { mode: 'local' } })
  assert.equal(el('choose-local-label').textContent, '回到本地实例')
  await el('choose-local').click()
  assert.equal(invokes.at(-1).cmd, 'desktop_show_instance')
})

test('busy states block duplicate submission and report failures without losing the form', async () => {
  let done
  const { el, invokes, emitTauri } = await launch({
    commands: { desktop_choose_remote: () => new Promise(resolve => { done = resolve }) },
  })
  await el('open-remote').click()
  el('remote-url').value = 'https://test.example.com'
  const first = el('remote-form').dispatchEvent('submit')
  await el('remote-form').dispatchEvent('submit')
  assert.ok(el('controls').disabled)
  assert.equal(invokes.filter(c => c.cmd === 'desktop_choose_remote').length, 1)
  emitTauri('rukksh://status', { phase: 'boot', detail: '请在登录窗口完成 HostID 登录' })
  done(null)
  await first
  assert.ok(el('controls').disabled)
  assert.match(el('detail').textContent, /HostID/)
  emitTauri('rukksh://status', { phase: 'error', detail: '连接失败' })
  assert.equal(el('controls').disabled, false)
  assert.equal(el('detail').textContent, '连接失败')
  assert.equal(el('remote-url').value, 'https://test.example.com')
  emitTauri('rukksh://status', { phase: 'entering' })
  assert.ok(el('veil').classList.contains('veil--on'))
  emitTauri('rukksh://status', { phase: 'idle' })
  assert.equal(el('veil').classList.contains('veil--on'), false)
  assert.equal(el('controls').disabled, false)
})
