import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import { ArrowRightToLine, ListX, Plus, X } from 'lucide-react'
import { interactLiveBrowser } from '../../api/webSnapshots'
import { isDesktopShell, startDraggingWindow } from '../../api/desktop'
import { AppIcon } from '../../components/AppIcon'
import { removeLiveBrowser, useLiveBrowsers } from '../../components/browserLive'
import InternalWindow from '../../components/InternalWindow'
import { PortalAppearanceContext } from '../../components/portalAppearance'
import Dashboard from '../Dashboard'
import Knowledge from '../Knowledge'
import Graph from '../Graph'
import Articles from '../Articles'
import ArticleDetailPage from '../ArticleDetail'
import Import from '../Import'
import Snapshots from '../Snapshots'
import Analyze from '../Analyze'
import MultiAgent from '../MultiAgent'
import MemoryPanel from '../MemoryPanel'
import MemoryPage from '../MemoryPage'
import UserProfilePage from '../memory/UserProfilePage'
import AgentDetail from '../agent/AgentDetail'
import Workspace from '../Workspace'
import Coding from '../Coding'
import Settings from '../Settings'
import Stats from '../Stats'
import WorkHome from '../WorkHome'
import Projects from '../Projects'
import Todos from '../Todos'
import ContextDebug from '../ContextDebug'
import BrowserTabPane from './BrowserTabPane'
import { DashboardWindowProvider } from './dashboardContext'
import {
  DASHBOARD_HOME_ID,
  bindDraftBrowserTab,
  browserIdFromRoute,
  browserTabHref,
  closeAllDashboardTabs,
  closeDashboardTab,
  closeOtherDashboardTabs,
  closeRightDashboardTabs,
  isDraftBrowserRoute,
  openOrActivateDashboardTab,
  renameDashboardTab,
  type DashboardTab,
  type DashboardTabState,
} from './dashboardTabs'
import './dashboardWindow.css'

type Props = {
  tabState: DashboardTabState
  setTabState: React.Dispatch<React.SetStateAction<DashboardTabState>>
  onClose: () => void
}

function isBleedRoute(route: string): boolean {
  return route === '/coding' || route.startsWith('/browser/')
}

function isWorkRoute(route: string): boolean {
  return route === '/todos' || route === '/todos/projects' || route === '/todos/tasks'
}

let draftBrowserSeq = 0
const TAB_DRAG_THRESHOLD_PX = 5

function renderDashboardPage(
  route: string,
  onBoundBrowser: (draftBrowserId: string, realBrowserId: string, title: string) => void,
): ReactNode {
  switch (route) {
    case DASHBOARD_HOME_ID:
      return <Dashboard />
    case '/coding':
      return <Coding />
    case '/todos':
      return <WorkHome />
    case '/todos/projects':
      return <div data-page="projects"><Projects /></div>
    case '/todos/tasks':
      return <div data-page="todos"><Todos /></div>
    case '/workspace':
      return <div data-page="workspace"><Workspace /></div>
    case '/memory':
      return <div data-page="memory"><MemoryPage /></div>
    case '/memory/profile':
      return <UserProfilePage />
    case '/memory/ops':
      return <div data-page="memory-ops" className="dash-win__ops"><MemoryPanel /></div>
    case '/knowledge':
      return <div data-page="knowledge"><Knowledge /></div>
    case '/articles':
      return <div data-page="articles"><Articles /></div>
    case '/import':
      return <div data-page="import"><Import /></div>
    case '/analyze':
      return <div data-page="analyze"><Analyze /></div>
    case '/graph':
      return <div data-page="graph"><Graph /></div>
    case '/snapshots':
      return <div data-page="snapshots"><Snapshots /></div>
    case '/multi-agent':
      return <div data-page="multi-agent"><MultiAgent /></div>
    case '/stats':
      return <div data-page="stats"><Stats /></div>
    case '/settings':
      return <div data-page="settings"><Settings /></div>
    case '/debug':
      return <div data-page="debug"><ContextDebug /></div>
  }

  const articleMatch = /^\/article\/(.+)$/.exec(route)
  if (articleMatch) {
    const articleUrl = decodeURIComponent(articleMatch[1])
    return (
      <div data-page="article">
        <ArticleDetailPage url={articleUrl} />
      </div>
    )
  }

  const snapshotMatch = /^\/snapshots\/([^/]+)$/.exec(route)
  if (snapshotMatch) {
    return (
      <div data-page="snapshots">
        <Snapshots id={snapshotMatch[1]} />
      </div>
    )
  }

  const agentMatch = /^\/multi-agent\/(.+)$/.exec(route)
  if (agentMatch) {
    const peerId = decodeURIComponent(agentMatch[1])
    return <AgentDetail key={peerId} peerId={peerId} />
  }

  const browserId = browserIdFromRoute(route)
  if (browserId) {
    return <BrowserTabPane key={browserId} browserId={browserId} onBoundBrowser={onBoundBrowser} />
  }

  return null
}

function TabContextMenu({
  x,
  y,
  hasRightTabs,
  hasOtherTabs,
  onCloseRight,
  onCloseOther,
  onClose,
}: {
  x: number
  y: number
  hasRightTabs: boolean
  hasOtherTabs: boolean
  onCloseRight: () => void
  onCloseOther: () => void
  onClose: () => void
}) {
  const menuRef = useRef<HTMLDivElement>(null)
  const [pos, setPos] = useState<{ left: number; top: number }>(() => ({ left: x, top: y }))

  useLayoutEffect(() => {
    const place = () => {
      const el = menuRef.current
      if (!el) return
      const rect = el.getBoundingClientRect()
      const pad = 8
      const left = Math.max(pad, Math.min(x, window.innerWidth - rect.width - pad))
      const top = Math.max(pad, Math.min(y, window.innerHeight - rect.height - pad))
      setPos(prev => (prev.left === left && prev.top === top ? prev : { left, top }))
    }
    place()
  }, [x, y])

  useEffect(() => {
    menuRef.current?.focus({ preventScroll: true })
    const onPointerDown = (event: PointerEvent) => {
      const target = event.target as Node
      if (menuRef.current?.contains(target)) return
      onClose()
    }
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.preventDefault()
        event.stopPropagation()
        onClose()
        return
      }
      if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) return
      const items = Array.from(
        menuRef.current?.querySelectorAll<HTMLButtonElement>('[role="menuitem"]:not(:disabled)') ?? [],
      )
      if (!items.length) return
      event.preventDefault()
      const currentIndex = items.indexOf(document.activeElement as HTMLButtonElement)
      let nextIndex = 0
      if (event.key === 'ArrowDown') {
        nextIndex = currentIndex >= 0 ? (currentIndex + 1) % items.length : 0
      } else if (event.key === 'ArrowUp') {
        nextIndex = currentIndex > 0 ? currentIndex - 1 : items.length - 1
      } else if (event.key === 'End') {
        nextIndex = items.length - 1
      }
      items[nextIndex].focus({ preventScroll: true })
    }
    document.addEventListener('pointerdown', onPointerDown)
    window.addEventListener('keydown', onKeyDown, true)
    window.addEventListener('resize', onClose)
    window.addEventListener('blur', onClose)
    return () => {
      document.removeEventListener('pointerdown', onPointerDown)
      window.removeEventListener('keydown', onKeyDown, true)
      window.removeEventListener('resize', onClose)
      window.removeEventListener('blur', onClose)
    }
  }, [onClose])

  return createPortal(
    <div
      ref={menuRef}
      tabIndex={-1}
      className="rukksh-surface dash-tab-menu"
      role="menu"
      aria-label="标签页操作"
      style={{ left: pos.left, top: pos.top }}
      onContextMenu={event => event.preventDefault()}
    >
      <button
        type="button"
        role="menuitem"
        className="dash-tab-menu__item"
        disabled={!hasRightTabs}
        onClick={() => {
          onCloseRight()
          onClose()
        }}
      >
        <ArrowRightToLine size={14} aria-hidden="true" />
        <span>关闭右侧标签页</span>
      </button>
      <button
        type="button"
        role="menuitem"
        className="dash-tab-menu__item"
        disabled={!hasOtherTabs}
        onClick={() => {
          onCloseOther()
          onClose()
        }}
      >
        <ListX size={14} aria-hidden="true" />
        <span>关闭其他标签页</span>
      </button>
    </div>,
    document.body,
  )
}

export default function DashboardWindow({ tabState, setTabState, onClose }: Props) {
  const [maximized, setMaximized] = useState(false)
  const [tabContextMenu, setTabContextMenu] = useState<{
    tabId: string
    x: number
    y: number
    stripScrollLeft: number
  } | null>(null)
  const stripRef = useRef<HTMLDivElement>(null)
  const paneRef = useRef<HTMLDivElement>(null)
  const scrollByTabRef = useRef(new Map<string, number>())
  const tabDragCleanupRef = useRef<(() => void) | null>(null)
  const suppressTabClickRef = useRef(false)
  const liveBrowsers = useLiveBrowsers()
  const liveById = useMemo(
    () => new Map(liveBrowsers.map(item => [item.browserId, item])),
    [liveBrowsers],
  )

  const tabStateRef = useRef(tabState)
  useLayoutEffect(() => { tabStateRef.current = tabState }, [tabState])

  const { tabs, activeId } = tabState
  const activeTab = tabs.find(tab => tab.id === activeId) ?? tabs[0]
  const { route } = activeTab
  const homeTab = tabs.find(tab => tab.pinned) ?? tabs[0]
  const dynamicTabs = useMemo(() => tabs.filter(tab => !tab.pinned), [tabs])
  const contextTabIndex = tabContextMenu
    ? dynamicTabs.findIndex(tab => tab.id === tabContextMenu.tabId)
    : -1
  const activeContextMenu = contextTabIndex >= 0 && tabContextMenu ? tabContextMenu : null
  const hasRightTabs = contextTabIndex >= 0 && contextTabIndex < dynamicTabs.length - 1
  const hasOtherTabs = contextTabIndex >= 0 && dynamicTabs.length > 1

  // Keep the active tab scrolled into view inside the horizontal tab strip.
  useEffect(() => {
    const activeEl = stripRef.current?.querySelector<HTMLElement>('[data-active-tab="true"]')
    activeEl?.scrollIntoView({ inline: 'nearest', block: 'nearest' })
  }, [activeTab.id, dynamicTabs.length])

  // Restore saved scroll offset when switching between tabs.
  useLayoutEffect(() => {
    const pane = paneRef.current
    if (!pane) return
    pane.scrollTop = scrollByTabRef.current.get(activeTab.id) ?? 0
  }, [activeTab.id])

  const openHref = useCallback((href: string) => {
    setTabState(current => openOrActivateDashboardTab(current, href))
  }, [setTabState])

  const activateTab = useCallback((tab: DashboardTab) => {
    setTabContextMenu(null)
    openHref(tab.href)
  }, [openHref])

  const openNewBrowserTab = useCallback(() => {
    setTabContextMenu(null)
    draftBrowserSeq += 1
    openHref(browserTabHref(`new-${draftBrowserSeq}`))
  }, [openHref])

  const handleBoundBrowser = useCallback((draftBrowserId: string, realBrowserId: string, title: string) => {
    setTabState(current => bindDraftBrowserTab(current, draftBrowserId, realBrowserId, title).state)
  }, [setTabState])

  const closePlaywrightTabIfReal = useCallback((tabRoute: string) => {
    if (isDraftBrowserRoute(tabRoute)) return
    const bid = browserIdFromRoute(tabRoute)
    if (!bid) return
    removeLiveBrowser(bid)
    void interactLiveBrowser(bid, { action: 'close' }).catch(() => {})
  }, [])

  const handleCloseTab = useCallback((tabId: string) => {
    setTabContextMenu(null)
    scrollByTabRef.current.delete(tabId)
    const closing = tabStateRef.current.tabs.find(tab => tab.id === tabId)
    if (closing) closePlaywrightTabIfReal(closing.route)
    setTabState(current => closeDashboardTab(current, tabId).state)
  }, [closePlaywrightTabIfReal, setTabState])

  const handleCloseOther = useCallback((keepId: string) => {
    setTabContextMenu(null)
    for (const tab of tabStateRef.current.tabs) {
      if (!tab.pinned && tab.id !== keepId) {
        scrollByTabRef.current.delete(tab.id)
        closePlaywrightTabIfReal(tab.route)
      }
    }
    setTabState(current => closeOtherDashboardTabs(current, keepId).state)
  }, [closePlaywrightTabIfReal, setTabState])

  const handleCloseRight = useCallback((pivotId: string) => {
    setTabContextMenu(null)
    const currentTabs = tabStateRef.current.tabs
    const index = currentTabs.findIndex(tab => tab.id === pivotId)
    if (index < 0) return
    for (let i = index + 1; i < currentTabs.length; i += 1) {
      const tab = currentTabs[i]
      if (!tab.pinned) {
        scrollByTabRef.current.delete(tab.id)
        closePlaywrightTabIfReal(tab.route)
      }
    }
    setTabState(current => closeRightDashboardTabs(current, pivotId).state)
  }, [closePlaywrightTabIfReal, setTabState])

  const handleCloseAll = useCallback(() => {
    setTabContextMenu(null)
    for (const tab of tabStateRef.current.tabs) {
      if (!tab.pinned) closePlaywrightTabIfReal(tab.route)
    }
    scrollByTabRef.current.clear()
    setTabState(current => closeAllDashboardTabs(current).state)
  }, [closePlaywrightTabIfReal, setTabState])

  const setTabTitle = useCallback((tabId: string, title: string) => {
    setTabState(current => renameDashboardTab(current, tabId, title))
  }, [setTabState])

  useEffect(() => {
    if (!maximized) tabDragCleanupRef.current?.()
    return () => {
      tabDragCleanupRef.current?.()
      suppressTabClickRef.current = false
    }
  }, [maximized])

  const handleTabPointerDown = useCallback((event: React.PointerEvent<HTMLButtonElement>) => {
    // Clear any stale suppression from an OS-managed drag that did not emit click.
    suppressTabClickRef.current = false
    tabDragCleanupRef.current?.()
    if (!maximized || !isDesktopShell()) return
    if (event.pointerType !== 'mouse' || event.button !== 0) return

    const { pointerId, clientX: startX, clientY: startY } = event
    const cleanup = () => {
      window.removeEventListener('pointermove', onPointerMove)
      window.removeEventListener('pointerup', cleanup)
      window.removeEventListener('pointercancel', cleanup)
      window.removeEventListener('blur', cleanup)
      if (tabDragCleanupRef.current === cleanup) tabDragCleanupRef.current = null
    }
    const onPointerMove = (moveEvent: PointerEvent) => {
      if (moveEvent.pointerId !== pointerId) return
      if ((moveEvent.buttons & 1) === 0) {
        cleanup()
        return
      }
      if (Math.hypot(moveEvent.clientX - startX, moveEvent.clientY - startY) < TAB_DRAG_THRESHOLD_PX) return
      moveEvent.preventDefault()
      suppressTabClickRef.current = true
      cleanup()
      startDraggingWindow()
    }
    window.addEventListener('pointermove', onPointerMove)
    window.addEventListener('pointerup', cleanup)
    window.addEventListener('pointercancel', cleanup)
    window.addEventListener('blur', cleanup)
    tabDragCleanupRef.current = cleanup
  }, [maximized])

  const contextValue = useMemo(() => ({
    inWindow: true,
    tabs,
    activeTabId: activeTab.id,
    activeHref: activeTab.href,
    setTabTitle,
    openHref,
    closeTab: handleCloseTab,
    closeAllTabs: handleCloseAll,
    closeWindow: onClose,
  }), [tabs, activeTab.id, activeTab.href, setTabTitle, openHref, handleCloseTab, handleCloseAll, onClose])

  const bleed = isBleedRoute(route)
  const workSurface = isWorkRoute(route)

  const tabBar = (
    <div
      className="dash-tabs"
      role="region"
      aria-label="Dashboard 标签页"
      data-tauri-drag-region={maximized ? 'deep' : undefined}
    >
      <button
        type="button"
        className="dash-tabs__action"
        aria-current={activeTab.id === homeTab.id ? 'page' : undefined}
        aria-label="Dashboard 主页"
        title="Dashboard 主页"
        onClick={() => activateTab(homeTab)}
      >
        <AppIcon name="home" size={17} />
      </button>

      {dynamicTabs.length > 0 && <span className="dash-tabs__sep" aria-hidden="true" />}

      <div
        ref={stripRef}
        className="dash-tabs__strip"
        onScroll={event => {
          if (tabContextMenu && Math.abs(event.currentTarget.scrollLeft - tabContextMenu.stripScrollLeft) > 1) {
            setTabContextMenu(null)
          }
        }}
        onWheel={event => {
          const el = stripRef.current
          if (!el || el.scrollWidth <= el.clientWidth) return
          if (Math.abs(event.deltaY) > Math.abs(event.deltaX)) {
            el.scrollLeft += event.deltaY
            event.preventDefault()
          }
        }}
      >
        {dynamicTabs.map(tab => {
          const isActive = tab.id === activeTab.id
          const isContextTarget = activeContextMenu?.tabId === tab.id
          const bid = browserIdFromRoute(tab.route)
          const liveSession = bid && !isDraftBrowserRoute(tab.route) ? liveById.get(bid) : undefined
          const tabLabel = liveSession?.title?.trim() || tab.title
          const isAgentLive = Boolean(liveSession && (liveSession.ownerKind === 'agent' || liveSession.lastActor === 'agent'))
          const isSharedLive = Boolean(liveSession && liveSession.ownerKind === 'user' && liveSession.shared)
          return (
            <div
              key={tab.id}
              data-active-tab={isActive ? 'true' : undefined}
              className={`dash-tab${isActive ? ' is-active' : ''}${isAgentLive ? ' is-ai-live' : ''}${isContextTarget ? ' is-menu-open' : ''}`}
              onContextMenu={event => {
                event.preventDefault()
                            setTabContextMenu({
                  tabId: tab.id,
                  x: event.clientX,
                  y: event.clientY,
                  stripScrollLeft: stripRef.current?.scrollLeft ?? 0,
                })
              }}
            >
              <button
                type="button"
                className="dash-tab__select"
                aria-current={isActive ? 'page' : undefined}
                title={liveSession?.url ? `${tabLabel} (${liveSession.url})` : tabLabel}
                onPointerDown={handleTabPointerDown}
                onClick={event => {
                  if (suppressTabClickRef.current) {
                    suppressTabClickRef.current = false
                    if (event.detail > 0) {
                      event.preventDefault()
                      return
                    }
                  }
                  activateTab(tab)
                }}
                onAuxClick={event => {
                  if (event.button === 1) {
                    event.preventDefault()
                    handleCloseTab(tab.id)
                  }
                }}
              >
                <AppIcon name={tab.icon} size={14} />
                <span className="dash-tab__title">{tabLabel}</span>
                {isAgentLive && <i className="dash-tab__live" aria-hidden="true" title="AI 实时操作中" />}
                {!isAgentLive && isSharedLive && <i className="dash-tab__live is-shared" aria-hidden="true" title="AI 随行共享中" />}
              </button>
              <button
                type="button"
                className="dash-tab__close"
                aria-label={`关闭 ${tabLabel} 标签页`}
                title={`关闭 ${tabLabel}`}
                onClick={event => {
                  event.stopPropagation()
                  handleCloseTab(tab.id)
                }}
              >
                <X size={13} aria-hidden="true" />
              </button>
            </div>
          )
        })}
      </div>

      <button
        type="button"
        className="dash-tabs__action"
        aria-label="打开新网页标签"
        title="打开新网页标签（AI 随行浏览器）"
        onClick={openNewBrowserTab}
      >
        <Plus size={15} aria-hidden="true" />
      </button>

      {activeContextMenu && (
        <TabContextMenu
          key={`${activeContextMenu.tabId}:${activeContextMenu.x}:${activeContextMenu.y}`}
          x={activeContextMenu.x}
          y={activeContextMenu.y}
          hasRightTabs={hasRightTabs}
          hasOtherTabs={hasOtherTabs}
          onCloseRight={() => handleCloseRight(activeContextMenu.tabId)}
          onCloseOther={() => handleCloseOther(activeContextMenu.tabId)}
          onClose={() => setTabContextMenu(null)}
        />
      )}
    </div>
  )

  return (
    <PortalAppearanceContext value="rukksh-surface">
      <DashboardWindowProvider value={contextValue}>
        <InternalWindow
          label="Dashboard"
          chrome={tabBar}
          maximized={maximized}
          onToggleMaximize={() => setMaximized(value => !value)}
          closeLabel="关闭 Dashboard 窗口"
          onClose={onClose}
          className={`dash-win${workSurface ? ' work-surface' : ''}`}
        >
          <div
            ref={paneRef}
            className={`dash-win__pane sl-page__main scrollbar-slim${bleed ? ' is-bleed' : ''}`}
            onScroll={event => {
              scrollByTabRef.current.set(activeTab.id, event.currentTarget.scrollTop)
            }}
          >
            {renderDashboardPage(route, handleBoundBrowser)}
          </div>
        </InternalWindow>
      </DashboardWindowProvider>
    </PortalAppearanceContext>
  )
}
