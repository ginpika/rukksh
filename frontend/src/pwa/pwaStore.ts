import { useSyncExternalStore } from 'react'
import { isDesktopShell } from '../api/desktop'

export type BeforeInstallPromptEvent = Event & {
  prompt: () => Promise<void>
  userChoice: Promise<{ outcome: 'accepted' | 'dismissed'; platform: string }>
}

export type PwaPlatform =
  | 'android-chromium'
  | 'android-other'
  | 'ios-safari'
  | 'macos-safari'
  | 'chromium'
  | 'other'

export type PwaState = {
  desktopShell: boolean
  secureContext: boolean
  installed: boolean
  canInstall: boolean
  installing: boolean
  swRegistered: boolean
  platform: PwaPlatform
}

function detectPlatform(): PwaPlatform {
  if (typeof navigator === 'undefined') return 'other'
  const ua = navigator.userAgent || ''
  const isAndroid = /Android/i.test(ua)
  const isIOS = /iPad|iPhone|iPod/.test(ua)
    || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1)
  const isSafari = /Safari/i.test(ua) && !/Chrome|CriOS|FxiOS|Edg|OPR|Android/i.test(ua)
  if (isAndroid) {
    return /Chrome|Chromium|Edg|EdgA|Brave|Opera|OPR|SamsungBrowser/i.test(ua)
      ? 'android-chromium'
      : 'android-other'
  }
  if (isIOS && isSafari) return 'ios-safari'
  if (/Macintosh/i.test(ua) && isSafari) return 'macos-safari'
  if (/Chrome|Chromium|Edg|Brave|Opera|OPR/i.test(ua)) return 'chromium'
  return 'other'
}

function isRunningStandalone(): boolean {
  if (typeof window === 'undefined') return false
  const nav = navigator as Navigator & { standalone?: boolean }
  if (nav.standalone === true) return true
  if (typeof window.matchMedia === 'function') {
    return window.matchMedia('(display-mode: standalone)').matches
      || window.matchMedia('(display-mode: window-controls-overlay)').matches
  }
  return false
}

let deferredPrompt: BeforeInstallPromptEvent | null = null
let initialized = false
const listeners = new Set<() => void>()

let state: PwaState = {
  desktopShell: isDesktopShell(),
  secureContext: typeof window !== 'undefined' ? Boolean(window.isSecureContext) : false,
  installed: isRunningStandalone(),
  canInstall: false,
  installing: false,
  swRegistered: false,
  platform: detectPlatform(),
}

function update(patch: Partial<PwaState>) {
  const next: PwaState = { ...state, ...patch }
  if (
    next.desktopShell === state.desktopShell
    && next.secureContext === state.secureContext
    && next.installed === state.installed
    && next.canInstall === state.canInstall
    && next.installing === state.installing
    && next.swRegistered === state.swRegistered
    && next.platform === state.platform
  ) {
    return
  }
  state = next
  listeners.forEach(listener => listener())
}

export function initPwa(): void {
  if (initialized || typeof window === 'undefined') return
  initialized = true

  const desktop = isDesktopShell()
  const secure = Boolean(window.isSecureContext)
  update({
    desktopShell: desktop,
    secureContext: secure,
    installed: isRunningStandalone(),
    platform: detectPlatform(),
  })

  if (desktop) return

  window.addEventListener('beforeinstallprompt', event => {
    event.preventDefault()
    deferredPrompt = event as BeforeInstallPromptEvent
    update({ canInstall: !state.installed })
  })

  window.addEventListener('appinstalled', () => {
    deferredPrompt = null
    update({ installed: true, canInstall: false, installing: false })
  })

  if (typeof window.matchMedia === 'function') {
    try {
      const mql = window.matchMedia('(display-mode: standalone)')
      mql.addEventListener('change', () => {
        const standalone = isRunningStandalone()
        update({ installed: standalone, canInstall: !standalone && deferredPrompt !== null })
      })
    } catch {
      /* Older browsers without MediaQueryList.addEventListener */
    }
  }

  if (secure && 'serviceWorker' in navigator) {
    void navigator.serviceWorker
      .register('/sw.js', { scope: '/' })
      .then(() => update({ swRegistered: true }))
      .catch(() => {
        /* Service worker registration is non-fatal when unavailable (e.g. strict privacy mode). */
      })
  }
}

export async function promptPwaInstall(): Promise<'accepted' | 'dismissed' | 'unavailable'> {
  if (!deferredPrompt || state.installing) return 'unavailable'
  const promptEvent = deferredPrompt
  update({ installing: true })
  try {
    await promptEvent.prompt()
    const choice = await promptEvent.userChoice
    if (choice.outcome === 'accepted') {
      deferredPrompt = null
      update({ installed: true, canInstall: false, installing: false })
      return 'accepted'
    }
    deferredPrompt = null
    update({ canInstall: false, installing: false })
    return 'dismissed'
  } catch {
    update({ installing: false })
    return 'unavailable'
  }
}

export function subscribePwa(listener: () => void): () => void {
  listeners.add(listener)
  return () => listeners.delete(listener)
}

export function getPwaState(): PwaState {
  return state
}

export function usePwaState(): PwaState {
  return useSyncExternalStore(subscribePwa, getPwaState)
}
