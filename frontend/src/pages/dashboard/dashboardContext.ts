import { createContext, useContext, useEffect } from 'react'
import type { DashboardTab } from './dashboardTabs'

export type DashboardWindowContextValue = {
  inWindow: boolean
  tabs: readonly DashboardTab[]
  activeTabId: string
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
