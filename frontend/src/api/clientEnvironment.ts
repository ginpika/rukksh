import { isDesktopShell } from './desktop'

export type ClientSharing = { basic: boolean; hardware: boolean; proxy: boolean; ip: boolean }
const defaults: ClientSharing = { basic: true, hardware: false, proxy: false, ip: false }
const key = 'rukksh.client-sharing.v1'

type Hints = { platform?: string; platformVersion?: string; architecture?: string; model?: string }
type UAData = Hints & { getHighEntropyValues?: (fields: string[]) => Promise<Hints> }
type Native = {
  share: ClientSharing
  os?: string
  osVersion?: string
  architecture?: string
  model?: string
  family?: string
  chip?: string
  proxySignal?: string
}

async function native<T>(command: string, args?: Record<string, unknown>): Promise<T> {
  const invoke = window.__TAURI__?.core?.invoke
  if (!invoke) throw new Error('当前客户端不支持设备信息')
  return await invoke(command, args) as T
}

export async function clientSharing(update?: ClientSharing): Promise<ClientSharing> {
  if (isDesktopShell()) return native('desktop_client_sharing', { update: update ?? null })
  if (update) {
    localStorage.setItem(key, JSON.stringify(update))
    return update
  }
  const stored = JSON.parse(localStorage.getItem(key) ?? 'null')
  return stored ? {
    basic: stored.basic === true, hardware: stored.hardware === true,
    proxy: stored.proxy === true, ip: stored.ip === true,
  } : defaults
}

export async function openStorageSettings(): Promise<void> {
  await native('desktop_open_storage_settings')
}

export type PermissionStatus = 'granted' | 'denied' | 'not_configured' | 'unavailable'
export type PermissionSettingsPane = 'files' | 'screen_capture'

export type PermissionItem = {
  id: string
  label: string
  status: PermissionStatus
  detail: string
  canOpenSettings: boolean
  settingsPane: PermissionSettingsPane | null
}

export type DesktopPermissionsSnapshot = {
  items: PermissionItem[]
}

export async function fetchDesktopPermissions(): Promise<DesktopPermissionsSnapshot> {
  return native<DesktopPermissionsSnapshot>('desktop_permissions_status')
}

export async function openPermissionSettings(pane: PermissionSettingsPane): Promise<void> {
  await native('desktop_open_permission_settings', { pane })
}

function browserInfo(ua: string, desktop: boolean) {
  if (desktop) return { browser: /Edg\//.test(ua) ? 'Edge WebView2' : /AppleWebKit/.test(ua) ? 'WebKit' : 'WebView' }
  const patterns: [string, RegExp][] = [
    ['Edge', /(?:Edg|EdgiOS|EdgA)\/([\d.]+)/],
    ['Opera', /OPR\/([\d.]+)/],
    ['Samsung Internet', /SamsungBrowser\/([\d.]+)/],
    ['Firefox', /(?:Firefox|FxiOS)\/([\d.]+)/],
    ['Chromium', /Chromium\/([\d.]+)/],
    ['Chrome', /(?:Chrome|CriOS)\/([\d.]+)/],
    ['Safari', /Version\/([\d.]+).*Safari/],
  ]
  for (const [browser, pattern] of patterns) {
    const version = ua.match(pattern)?.[1]
    if (version) return { browser, browserVersion: version.split('.')[0] }
  }
  return {}
}

function systemInfo(ua: string, hints: Hints, device?: Native) {
  const os = device?.os ?? hints.platform ?? (
    /iPad/.test(ua) || (/Macintosh/.test(ua) && navigator.maxTouchPoints > 1) ? 'iPadOS'
      : /iPhone|iPod/.test(ua) ? 'iOS'
        : /Android/.test(ua) ? 'Android'
          : /Macintosh/.test(ua) ? 'macOS'
            : /Windows/.test(ua) ? 'Windows'
              : /CrOS/.test(ua) ? 'ChromeOS'
                : /Linux/.test(ua) ? 'Linux' : undefined
  )
  if (device?.osVersion) return { os, osVersion: device.osVersion, versionSource: 'native' }
  // Windows 平台编号不等于产品版本。Chromium 的 UA 中也可能固定写着 macOS 10_15_7。
  if (hints.platformVersion && (os === 'macOS' || os === 'Android')) {
    return { os, osVersion: hints.platformVersion, versionSource: 'clientHints' }
  }
  const ios = ua.match(/(?:CPU(?: iPhone)? OS) ([\d_]+)/)?.[1]
  return ios ? { os, osVersion: ios.replaceAll('_', '.'), versionSource: 'userAgent' } : { os }
}

export type ClientContext = Native & {
  client?: 'desktop' | 'web'
  timeZone?: string
  offsetMinutes?: number
  browser?: string
  browserVersion?: string
  versionSource?: string
  logicalProcessors?: number
}

async function collect(): Promise<ClientContext | undefined> {
  const desktop = isDesktopShell()
  const device = desktop ? await native<Native>('desktop_client_info') : undefined
  const share = device?.share ?? await clientSharing()
  if (!Object.values(share).some(Boolean)) return undefined
  const data = (navigator as Navigator & { userAgentData?: UAData }).userAgentData
  const fields = [
    ...(share.basic ? ['platformVersion'] : []),
    ...(share.hardware ? ['architecture', 'model'] : []),
  ]
  let hints: Hints = {}
  if (!desktop && fields.length && data) {
    hints.platform = data.platform
    try { Object.assign(hints, await data.getHighEntropyValues?.(fields)) } catch { /* UA fallback */ }
  }
  return {
    share,
    ...(share.basic || share.hardware || share.proxy ? { client: desktop ? 'desktop' : 'web' } : {}),
    ...(share.basic ? {
      timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone,
      offsetMinutes: -new Date().getTimezoneOffset(),
      ...browserInfo(navigator.userAgent, desktop),
      ...systemInfo(navigator.userAgent, hints, device),
    } : {}),
    ...(share.hardware ? {
      logicalProcessors: navigator.hardwareConcurrency,
      architecture: device?.architecture ?? hints.architecture,
      model: device?.model ?? (hints.model || undefined),
      family: device?.family,
      chip: device?.chip,
    } : {}),
    ...(share.proxy && device?.proxySignal ? { proxySignal: device.proxySignal } : {}),
  }
}

/** 设备信息为可选项。旧壳、存储受限、IPC 超时均不阻塞消息发送。 */
export async function clientContext() {
  let timer: ReturnType<typeof setTimeout> | undefined
  try {
    return await Promise.race([
      collect(),
      new Promise<undefined>(resolve => { timer = setTimeout(resolve, isDesktopShell() ? 1200 : 200) }),
    ])
  } catch {
    return undefined
  } finally {
    clearTimeout(timer)
  }
}
