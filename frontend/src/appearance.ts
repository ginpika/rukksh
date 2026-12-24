import { useSyncExternalStore } from 'react'

type Scheme = 'light' | 'dark'
type SchemeMode = Scheme | 'system'
type Appearance = { scheme: Scheme; schemeMode: SchemeMode }

const key = 'rukksh.appearance'
const media = typeof window !== 'undefined' ? window.matchMedia?.('(prefers-color-scheme: dark)') : undefined
const listeners = new Set<() => void>()

function readMode(): SchemeMode {
  try {
    const saved = localStorage.getItem(key)
      ?? JSON.parse(localStorage.getItem('rukksh.theme.v4') ?? 'null')?.schemeMode
      ?? JSON.parse(localStorage.getItem('rukksh.theme.v3') ?? 'null')?.appearance
    if (saved === 'dark' || saved === 'light') return saved
  } catch { /* 无法访问本地存储时跟随系统 */ }
  return 'system'
}

function resolve(schemeMode: SchemeMode): Appearance {
  return { schemeMode, scheme: schemeMode === 'system' ? (media?.matches ? 'dark' : 'light') : schemeMode }
}

let state = resolve('system')
const snapshot = () => state
function subscribe(listener: () => void) {
  listeners.add(listener)
  return () => { listeners.delete(listener) }
}

export function useAppearance() {
  return useSyncExternalStore(subscribe, snapshot, snapshot)
}

export function setSchemeMode(mode: SchemeMode) {
  state = resolve(mode)
  const root = document.documentElement
  root.dataset.scheme = state.scheme
  root.style.colorScheme = state.scheme
  document.getElementById('rukksh-theme-color')?.setAttribute('content', state.scheme === 'dark' ? '#0d0f10' : '#ffffff')
  try {
    localStorage.setItem(key, mode)
    localStorage.removeItem('rukksh.theme.v4')
    localStorage.removeItem('rukksh.theme.v3')
  } catch { /* 隐私模式下保留本次选择 */ }
  listeners.forEach(listener => listener())
}

export function initAppearance() {
  setSchemeMode(readMode())
  media?.addEventListener?.('change', () => {
    if (state.schemeMode === 'system') setSchemeMode('system')
  })
}
