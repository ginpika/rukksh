'use strict'

const { invoke } = window.__TAURI__.core
const { listen } = window.__TAURI__.event
const byId = id => document.getElementById(id)
const brand = window.__BRAND__ || {}
document.title = byId('brand-name').textContent = brand.name || ''
const remoteInput = byId('remote-url')
if (brand.slug) remoteInput.placeholder = 'https://' + brand.slug + '.example.com'

// 实例可能单独设过窗口外观。回到标题页时，让原生控件和插图都跟随系统。
const isMac = /Mac/i.test(navigator.platform)
document.body.classList.toggle('is-mac', isMac)
document.body.classList.toggle('is-windows', /^Win/i.test(navigator.platform))
const winCmd = (cmd, args) => invoke(`plugin:window|${cmd}`, args).catch(() => {})
if (isMac) winCmd('set_theme', { value: null })
/* ------------------------------------------------------------ 窗口控制 */

const winMaxIcon = byId('win-max-icon')

function paintMaxIcon(maximized) {
  document.body.classList.toggle('is-maximized', Boolean(maximized))
  winMaxIcon.querySelector('use').setAttribute('href', maximized ? 'lucide.svg#restore' : 'lucide.svg#maximize')
  byId('win-max').title = maximized ? '还原' : '最大化'
  byId('win-max').setAttribute('aria-label', byId('win-max').title)
}

if (!isMac) {
  byId('win-min').addEventListener('click', () => winCmd('minimize'))
  byId('win-max').addEventListener('click', async () => {
    await winCmd('toggle_maximize')
    paintMaxIcon(await invoke('plugin:window|is_maximized').catch(() => false))
  })
  byId('win-close').addEventListener('click', () => winCmd('close'))
}

let fullscreenRevision = 0
const syncWindowState = () => {
  if (!isMac) {
    invoke('plugin:window|is_maximized')
      .then(paintMaxIcon)
      .catch(() => {})
    return
  }
  const current = ++fullscreenRevision
  invoke('plugin:window|is_fullscreen')
    .then((fs) => {
      if (current === fullscreenRevision) document.body.classList.toggle('is-fullscreen', Boolean(fs))
    })
    .catch(() => {})
}
syncWindowState()
window.addEventListener('resize', syncWindowState)
if (isMac) window.addEventListener('rukksh:fullscreenchange', syncWindowState)

if (!isMac) {
  document.querySelectorAll('#rz i').forEach((handle) => {
    handle.addEventListener('pointerdown', (e) => {
      if (e.button !== 0) return
      e.preventDefault()
      winCmd('start_resize_dragging', { value: handle.dataset.dir })
    })
  })
}

// 所有视图都在同一文档中。只显示当前视图，使隐藏的表单退出 Tab 顺序。
const home = byId('home')
const account = byId('account-panel')
const remote = byId('remote-expand')
const editor = byId('local-editor')
const controls = byId('controls')
const detail = byId('detail')
const hostidInput = byId('hostid-url')
let state = { phase: 'idle' }
let users = { current: 'local', local: { name: '', avatar: '' }, sso: null }
let submitting = false

function message(text = '', kind = '') {
  detail.hidden = !text
  detail.className = kind
  detail.textContent = text
  if (text && kind === 'danger') detail.scrollIntoView({ block: 'nearest' })
}

function show(view, focus) {
  for (const page of [home, account, remote]) page.hidden = page !== view
  message()
  if (focus) byId(focus).focus()
}

function back() {
  if (controls.disabled) return
  if (!editor.hidden) setEditing(false)
  else if (!account.hidden) show(home, 'account-btn')
  else if (!remote.hidden) show(home, 'open-remote')
}

byId('account-btn').addEventListener('click', () => show(account, 'account-back'))
byId('open-remote').addEventListener('click', () => show(remote, 'remote-url'))
byId('remote-back').addEventListener('click', back)
byId('account-back').addEventListener('click', back)
document.addEventListener('keydown', e => {
  if (e.key === 'Escape' && !e.isComposing && e.keyCode !== 229) back()
})

// 命令返回只代表 Rust 接受了请求，长任务由后续状态事件结束。
function syncBusy() {
  controls.disabled = submitting || ['boot', 'entering', 'returning', 'ready'].includes(state.phase)
}

async function run(command, args, onError) {
  if (controls.disabled) return
  submitting = true
  syncBusy()
  message()
  let failure
  try {
    return { value: await invoke(command, args) }
  } catch (err) {
    // 本地进程可能在发出 boot 后启动失败，不会再收到 ready。
    state = { ...state, phase: 'error' }
    failure = String(err)
  } finally {
    submitting = false
    syncBusy()
  }
  if (onError) onError()
  message(failure, 'danger')
}

const veil = byId('veil')
let returnTimer
function applyVeil(phase) {
  if (phase === 'returning') {
    if (returnTimer) return
    veil.style.transition = 'none'
    veil.classList.add('veil--on')
    void veil.offsetHeight
    veil.style.transition = ''
    returnTimer = setTimeout(() => {
      veil.classList.remove('veil--on')
      invoke('desktop_return_done').catch(() => {})
    }, 700)
  } else {
    clearTimeout(returnTimer)
    returnTimer = null
    veil.classList.toggle('veil--on', phase === 'entering')
  }
}

function renderStatus(next, initial = false) {
  state = next
  const base = siteAddress(state.remoteBaseUrl)
  if (initial && base && !remoteInput.value && !home.hidden) {
    remoteInput.value = base
    if (state.instance?.mode === 'remote') show(remote)
  }
  // choose_remote 只发起校验。连接失败或取消登录时不要把地址写进最近使用。
  if (base && state.mode === 'remote' && ['entering', 'remote'].includes(state.phase) && hosts[0] !== base) {
    saveHosts([base, ...hosts.filter(host => host !== base)].slice(0, 6))
  }
  syncBusy()
  applyVeil(state.phase)
  renderTargets()
  renderUsers()
  if (state.phase === 'boot') message(state.detail || '正在准备…', 'loading')
  else if (state.phase === 'error') message(state.detail || '操作失败，请重试', 'danger')
  else message(state.phase === 'idle' ? state.detail : '')
}

// 站点地址须符合 Rust Site::parse 的限制。历史中只保存站点，不能写入凭据或查询串。
function siteAddress(raw) {
  if (typeof raw !== 'string' || !raw) return ''
  try {
    const url = new URL(raw.trim())
    if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password || /[?#]/.test(url.href)) return ''
    return url.href.replace(/\/+$/, '')
  } catch {
    return ''
  }
}

function validateAddress(input) {
  const url = siteAddress(input.value)
  if (!url) {
    message('请输入完整的 HTTP 或 HTTPS 地址，不含账号、密码、查询参数或片段。', 'danger')
    input.focus()
  }
  return url
}

function canResumeRemote(base = siteAddress(state.remoteBaseUrl)) {
  // 同一域名的不同部署路径不能复用上一个实例的页面地址（可能带有 # 路由）。
  if (state.instance?.mode !== 'remote' || !base || siteAddress(remoteInput.value) !== base) return false
  try {
    return new URL(state.instance.url).origin === new URL(base).origin
  } catch {
    return false
  }
}

function renderTargets() {
  byId('choose-local-label').textContent = state.instance?.mode === 'local' ? '回到本地实例' : '进入本地实例'
  const base = siteAddress(state.remoteBaseUrl)
  const resume = canResumeRemote(base)
  byId('remote-label').textContent = resume ? '回到远程实例' : '连接'
  const tag = byId('remote-tag')
  tag.hidden = !resume && (!hosts.includes(base) || siteAddress(remoteInput.value) !== base)
  tag.textContent = resume ? '可继续上次会话' : '上次使用'
}

byId('choose-local').addEventListener('click', () =>
  run(state.instance?.mode === 'local' ? 'desktop_show_instance' : 'desktop_choose_local'))
remoteInput.addEventListener('input', () => {
  message()
  renderTargets()
})
byId('remote-form').addEventListener('submit', e => {
  e.preventDefault()
  const url = validateAddress(remoteInput)
  if (!url) return
  return canResumeRemote() ? run('desktop_show_instance') : run('desktop_choose_remote', { url })
})

const hostsKey = 'desktop_remote_hosts'
let hosts = []
try {
  const saved = JSON.parse(localStorage.getItem(hostsKey) || '[]')
  if (Array.isArray(saved)) hosts = [...new Set(saved.map(siteAddress).filter(Boolean))].slice(0, 6)
} catch { /* 本地历史不可用不影响连接 */ }

function saveHosts(next) {
  hosts = next
  try {
    localStorage.setItem(hostsKey, JSON.stringify(hosts))
  } catch { /* 存储受限时只保留本次历史 */ }
  renderHosts()
}

function renderHosts() {
  byId('history').hidden = !hosts.length
  const list = byId('remote-hosts')
  list.textContent = ''
  for (const url of hosts) {
    const row = document.createElement('li')
    const pick = document.createElement('button')
    pick.type = 'button'
    pick.className = 'host'
    pick.textContent = pick.title = url
    pick.addEventListener('click', () => {
      remoteInput.value = url
      message()
      renderTargets()
      remoteInput.focus()
    })
    const remove = document.createElement('button')
    remove.type = 'button'
    remove.className = 'remove'
    remove.title = '移除记录'
    remove.setAttribute('aria-label', '移除 ' + url)
    remove.innerHTML = '<svg aria-hidden="true"><use href="lucide.svg#close" /></svg>'
    remove.addEventListener('click', () => {
      saveHosts(hosts.filter(host => host !== url))
      renderTargets()
      remoteInput.focus()
    })
    row.append(pick, remove)
    list.appendChild(row)
  }
}
renderHosts()

// 本地用户与 HostID 身份
const localName = byId('local-name')
const avatarFile = byId('avatar-file')
let hostidBase = ''
let avatarDraft = ''
let avatarRevision = 0

function paintAvatar(el, name, avatar) {
  if (avatar && el.firstElementChild?.getAttribute('src') === avatar) return
  el.textContent = ''
  if (!avatar) {
    if (name) el.textContent = Array.from(name)[0].toUpperCase()
    else el.innerHTML = '<svg aria-hidden="true"><use href="lucide.svg#user" /></svg>'
    return
  }
  const image = document.createElement('img')
  image.alt = ''
  image.addEventListener('error', () => {
    if (el.contains(image)) paintAvatar(el, name, '')
  })
  image.src = avatar
  el.appendChild(image)
}

function renderUsers() {
  const { local, sso } = users
  const signedIn = sso && !state.sessionExpired
  const useSso = Boolean(signedIn && users.current === 'sso')
  const current = useSso ? sso : local
  paintAvatar(byId('account-btn-avatar'), current.name, current.avatar)
  byId('account-btn-name').textContent = current.name || '本地用户'
  byId('account-btn-sub').textContent = useSso ? 'HostID SSO' : signedIn ? '本地身份' : '未登录 HostID'
  byId('session-banner').hidden = !state.sessionExpired

  byId('local-user').setAttribute('aria-pressed', String(!useSso))
  paintAvatar(byId('local-avatar'), local.name, local.avatar)
  byId('local-display').textContent = local.name || '本地用户'
  byId('sso-profile').hidden = !signedIn
  byId('hostid-form').hidden = Boolean(signedIn)
  byId('sso-badge').textContent = signedIn ? '已登录' : state.sessionExpired ? '会话已失效' : '未登录'
  byId('login-hostid').textContent = state.sessionExpired ? '重新登录' : '登录'
  if (signedIn) {
    byId('sso-user').setAttribute('aria-pressed', String(useSso))
    paintAvatar(byId('sso-avatar'), sso.name, sso.avatar)
    byId('sso-name').textContent = sso.name
    byId('sso-email').textContent = sso.email || 'HostID SSO'
    byId('sso-host').textContent = hostidBase.replace(/^https?:\/\//, '')
  }
}

async function refreshHostidBase() {
  const base = await invoke('desktop_hostid_base').catch(() => '')
  if (base) {
    if (!hostidInput.value || hostidInput.value === hostidBase || users.sso) hostidInput.value = base
    hostidBase = base
    byId('sso-host').textContent = base.replace(/^https?:\/\//, '')
  }
}

for (const kind of ['local', 'sso']) {
  byId(kind + '-user').addEventListener('click', async () => {
    if (users.current === kind) return
    const result = await run('desktop_switch_user', { kind })
    if (result) {
      users = result.value
      renderUsers()
      byId(kind + '-user').focus()
    }
  })
}

function paintDraft() {
  paintAvatar(byId('pick-avatar'), localName.value.trim(), avatarDraft)
  byId('avatar-clear').hidden = !avatarDraft
}

function setEditing(open) {
  avatarRevision++
  byId('save-local').disabled = false
  editor.hidden = !open
  byId('local-user').hidden = open
  byId('toggle-local-editor').hidden = open
  byId('toggle-local-editor').setAttribute('aria-expanded', String(open))
  localName.value = users.local.name
  avatarDraft = users.local.avatar
  paintDraft()
  message()
  if (open) localName.focus()
  else byId('toggle-local-editor').focus()
}

function shrinkAvatar(file) {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onerror = () => reject(new Error('读取图片失败'))
    reader.onload = () => {
      const img = new Image()
      img.onerror = () => reject(new Error('不支持的图片格式'))
      img.onload = () => {
        const size = 128
        const canvas = document.createElement('canvas')
        canvas.width = size
        canvas.height = size
        const side = Math.min(img.width, img.height)
        canvas
          .getContext('2d')
          .drawImage(
            img,
            (img.width - side) / 2,
            (img.height - side) / 2,
            side,
            side,
            0,
            0,
            size,
            size,
          )
        resolve(canvas.toDataURL('image/jpeg', 0.8))
      }
      img.src = reader.result
    }
    reader.readAsDataURL(file)
  })
}
byId('toggle-local-editor').addEventListener('click', () => setEditing(true))
byId('cancel-local').addEventListener('click', () => setEditing(false))
localName.addEventListener('input', paintDraft)
byId('pick-avatar-btn').addEventListener('click', () => avatarFile.click())
byId('avatar-clear').addEventListener('click', () => {
  avatarRevision++
  byId('save-local').disabled = false
  avatarDraft = ''
  paintDraft()
  message()
})
avatarFile.addEventListener('change', async () => {
  const file = avatarFile.files[0]
  avatarFile.value = ''
  if (!file) return
  message()
  const revision = ++avatarRevision
  byId('save-local').disabled = true
  try {
    const avatar = await shrinkAvatar(file)
    if (revision !== avatarRevision) return
    avatarDraft = avatar
    paintDraft()
  } catch (err) {
    if (revision === avatarRevision) message(err.message, 'danger')
  } finally {
    if (revision === avatarRevision) byId('save-local').disabled = false
  }
})

async function saveLocal() {
  if (byId('save-local').disabled) return
  const local = { name: localName.value.trim(), avatar: avatarDraft }
  const result = await run('desktop_save_local_user', local)
  if (!result) return
  users.local = local
  renderUsers()
  setEditing(false)
  message('已保存本地资料')
}

byId('save-local').addEventListener('click', saveLocal)
localName.addEventListener('keydown', e => {
  if (e.key === 'Enter' && !e.isComposing && e.keyCode !== 229) {
    e.preventDefault()
    saveLocal()
  }
})
byId('logout-sso').addEventListener('click', () => run('desktop_logout_hostid'))
hostidInput.addEventListener('input', () => message())
byId('hostid-form').addEventListener('submit', e => {
  e.preventDefault()
  const url = validateAddress(hostidInput)
  if (url) return run('desktop_login_hostid', { url })
})
byId('session-dismiss').addEventListener('click', async () => {
  const result = await run('desktop_dismiss_session_notice')
  if (result) {
    state.sessionExpired = false
    renderUsers()
  }
})
byId('session-relogin').addEventListener('click', () =>
  run('desktop_relogin_hostid', undefined, () => show(account, 'hostid-url')))

// 首次进入时才定位到可恢复的远程实例。迟到的初始快照不覆盖新事件或表单。
async function subscribe(eventName, command, render) {
  let updated = false
  try {
    await listen(eventName, event => {
      updated = true
      render(event.payload, false)
    })
    const initial = await invoke(command)
    if (!updated) render(initial, true)
  } catch (err) {
    message(String(err), 'danger')
  }
}
subscribe('rukksh://status', 'desktop_state', renderStatus)
subscribe('rukksh://user', 'desktop_users', next => {
  users = next
  renderUsers()
  refreshHostidBase()
})
