import { useSyncExternalStore } from 'react'
import { loadSiteSettings, type SiteSettingsView } from '../api/siteSettings'
import { BRAND } from '../branding'

const CACHE_KEY = 'rukksh.site.v1'

const DEFAULT_SITE: SiteSettingsView = {
  name: BRAND.name,
  customName: null,
  defaultName: BRAND.name,
  customIcon: false,
  iconVersion: null,
  iconUrl: '/icon-192x192.png',
  icon512Url: '/icon-512x512.png',
  updatedAt: null,
}

let state: SiteSettingsView = DEFAULT_SITE
let initialized = false
const listeners = new Set<() => void>()

function emit() {
  listeners.forEach(listener => listener())
}

function normalizeSite(input: Partial<SiteSettingsView> | null | undefined): SiteSettingsView {
  if (!input || typeof input !== 'object') return DEFAULT_SITE
  const defaultName = typeof input.defaultName === 'string' && input.defaultName.trim()
    ? input.defaultName.trim()
    : BRAND.name
  const customName = typeof input.customName === 'string' && input.customName.trim()
    ? input.customName.trim()
    : null
  const name = typeof input.name === 'string' && input.name.trim()
    ? input.name.trim()
    : (customName ?? defaultName)
  const customIcon = input.customIcon === true && typeof input.iconVersion === 'string' && !!input.iconVersion.trim()
  const iconVersion = customIcon ? input.iconVersion!.trim() : null
  const iconUrl = customIcon
    ? (typeof input.iconUrl === 'string' && input.iconUrl.startsWith('/') ? input.iconUrl : `/api/site/icon/192?v=${iconVersion}`)
    : '/icon-192x192.png'
  const icon512Url = customIcon
    ? (typeof input.icon512Url === 'string' && input.icon512Url.startsWith('/') ? input.icon512Url : `/api/site/icon/512?v=${iconVersion}`)
    : '/icon-512x512.png'
  const updatedAt = typeof input.updatedAt === 'number' && Number.isFinite(input.updatedAt) ? input.updatedAt : null
  return { name, customName, defaultName, customIcon, iconVersion, iconUrl, icon512Url, updatedAt }
}

function sameSite(a: SiteSettingsView, b: SiteSettingsView): boolean {
  return a.name === b.name
    && a.customName === b.customName
    && a.defaultName === b.defaultName
    && a.customIcon === b.customIcon
    && a.iconVersion === b.iconVersion
    && a.iconUrl === b.iconUrl
    && a.icon512Url === b.icon512Url
    && a.updatedAt === b.updatedAt
}

function readCached(): SiteSettingsView | null {
  try {
    const raw = localStorage.getItem(CACHE_KEY)
    if (!raw) return null
    return normalizeSite(JSON.parse(raw) as Partial<SiteSettingsView>)
  } catch {
    return null
  }
}

function writeCached(site: SiteSettingsView): void {
  try {
    if (!site.customName && !site.customIcon) {
      localStorage.removeItem(CACHE_KEY)
    } else {
      localStorage.setItem(CACHE_KEY, JSON.stringify(site))
    }
  } catch {
    /* Storage may be disabled in private browsing. */
  }
}

function setMetaContent(name: string, content: string): void {
  const el = document.querySelector(`meta[name="${name}"]`)
  if (el && el.getAttribute('content') !== content) {
    el.setAttribute('content', content)
  }
}

function defaultIconForSizes(sizes: string | null): string {
  switch (sizes) {
    case '48x48': return '/icon-48x48.png'
    case '64x64': return '/icon-64x64.png'
    case '128x128': return '/icon-128x128.png'
    case '256x256': return '/icon-256x256.png'
    default: return '/icon-192x192.png'
  }
}

/** 将实例名称、站点图标与 PWA 清单同步到当前文档（仅在实际变化时写入 DOM）。 */
export function applySiteToDocument(site: SiteSettingsView): void {
  if (typeof document === 'undefined') return

  if (document.title !== site.name) {
    document.title = site.name
  }
  setMetaContent('application-name', site.name)
  setMetaContent('apple-mobile-web-app-title', site.name)

  const iconLinks = document.querySelectorAll<HTMLLinkElement>('link[rel="icon"]')
  iconLinks.forEach(link => {
    const target = site.customIcon ? site.iconUrl : defaultIconForSizes(link.getAttribute('sizes'))
    if (link.getAttribute('href') !== target) {
      link.setAttribute('href', target)
    }
  })

  const appleTouch = document.querySelector<HTMLLinkElement>('link[rel="apple-touch-icon"]')
  if (appleTouch) {
    const target = site.customIcon && site.iconVersion
      ? `/api/site/icon/180?v=${site.iconVersion}`
      : '/apple-touch-icon.png'
    if (appleTouch.getAttribute('href') !== target) {
      appleTouch.setAttribute('href', target)
    }
  }

  const manifestLink = document.querySelector<HTMLLinkElement>('link[rel="manifest"]')
  if (manifestLink) {
    const target = site.updatedAt
      ? `/api/site/manifest.webmanifest?v=${site.updatedAt}`
      : '/api/site/manifest.webmanifest'
    if (manifestLink.getAttribute('href') !== target) {
      manifestLink.setAttribute('href', target)
    }
  }
}

export function applySiteSettings(next: SiteSettingsView): SiteSettingsView {
  const normalized = normalizeSite(next)
  const changed = !sameSite(state, normalized)
  state = normalized
  writeCached(normalized)
  applySiteToDocument(normalized)
  if (changed) emit()
  return normalized
}

export async function refreshSiteSettings(): Promise<SiteSettingsView> {
  try {
    const remote = await loadSiteSettings()
    if (remote) return applySiteSettings(remote)
  } catch {
    /* Keep default or cached site branding if the endpoint is unavailable. */
  }
  return state
}

export function initSiteSettings(): void {
  if (initialized) return
  initialized = true
  const cached = readCached()
  if (cached) {
    state = cached
    applySiteToDocument(cached)
  }
  void refreshSiteSettings()
}

export function subscribeSiteSettings(listener: () => void): () => void {
  listeners.add(listener)
  return () => listeners.delete(listener)
}

export function getSiteSettings(): SiteSettingsView {
  return state
}

export function useSiteSettings(): SiteSettingsView {
  return useSyncExternalStore(subscribeSiteSettings, getSiteSettings)
}

export function siteIconHref(site: SiteSettingsView, fallback: '/icon-64x64.png' | '/icon-128x128.png' | '/icon-256x256.png' = '/icon-64x64.png'): string {
  return site.customIcon ? site.iconUrl : fallback
}
