import { createContext, useContext, useEffect, useLayoutEffect, useMemo, useRef } from 'react'
import type { DashboardTab } from './dashboardTabs'

export type DashboardWindowContextValue = {
  inWindow: boolean
  tabs: readonly DashboardTab[]
  activeTabId: string
  activeHref: string
  setTabTitle: (tabId: string, title: string) => void
  openHref: (href: string) => void
  closeTab: (tabId: string) => void
  closeAllTabs: () => void
  closeWindow: () => void
}

const DashboardWindowContext = createContext<DashboardWindowContextValue | null>(null)

export const DashboardWindowProvider = DashboardWindowContext.Provider

export function useDashboardWindow(): DashboardWindowContextValue | null {
  return useContext(DashboardWindowContext)
}

/** Keep query state on the tab. Ignore late async redirects after navigation or unmount. */
export function useDashboardRoute() {
  const dashboard = useDashboardWindow()
  if (!dashboard) throw new Error('Dashboard page must be inside DashboardWindow')
  const { activeHref, openHref } = dashboard
  const params = useMemo(() => {
    const start = activeHref.indexOf('?')
    return new URLSearchParams(start < 0 ? '' : activeHref.slice(start + 1))
  }, [activeHref])
  const current = useRef<URLSearchParams | null>(null)
  useLayoutEffect(() => {
    current.current = params
    return () => { current.current = null }
  }, [params])
  const isCurrent = () => current.current === params
  const navigate = (href: string) => {
    if (isCurrent()) openHref(href)
  }
  return { params, navigate, isCurrent }
}

/**
 * Allows detail pages (AgentDetail, ArticleDetail, Snapshots, etc.) to refine
 * the currently active Dashboard tab's label once the resource's real title loads.
 */
export function useDashboardTabTitle(title: string | null | undefined) {
  const ctx = useContext(DashboardWindowContext)
  const setTabTitle = ctx?.setTabTitle
  const activeTabId = ctx?.activeTabId
  useEffect(() => {
    if (!setTabTitle || !activeTabId || !title?.trim()) return
    setTabTitle(activeTabId, title.trim())
  }, [setTabTitle, activeTabId, title])
}
