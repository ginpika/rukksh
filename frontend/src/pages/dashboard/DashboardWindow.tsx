import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode, type RefObject } from 'react'
import { createPortal } from 'react-dom'
import { ArrowRightToLine, Ellipsis, ListX, Plus, X } from 'lucide-react'
import { interactLiveBrowser } from '../../api/webSnapshots'
import { AppIcon } from '../../components/AppIcon'
import { removeLiveBrowser, useLiveBrowsers } from '../../components/browserLive'
import InternalWindow from '../../components/InternalWindow'
import { PortalAppearanceContext } from '../../components/portalAppearance'
import { PageSlot } from '../../theme/overrides'
import Dashboard from '../Dashboard'
import Knowledge from '../Knowledge'
import Graph from '../Graph'
import Articles from '../Articles'
import ArticleDetailPage from '../ArticleDetail'
import Import from '../Import'
import Snapshots from '../Snapshots'
import Analyze from '../Analyze'
import MultiAgent from '../MultiAgent'
import SystemPanel from '../SystemPanel'
import MemoryPanel from '../MemoryPanel'
import MemoryPage from '../MemoryPage'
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
  DASHBOARD_GROUPS,
  DASHBOARD_HOME_ID,
  DASHBOARD_QUICK_LINKS,
  DASHBOARD_TOOLS,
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
  return route === '/coding' || route === '/browser' || route.startsWith('/browser/')
}

function isWorkRoute(route: string): boolean {
  return route === '/todos' || route === '/todos/projects' || route === '/todos/tasks'
}

let draftBrowserSeq = 0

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
      return <div data-page="todos"><PageSlot route="todos" props={{}} fallback={<Todos />} /></div>
    case '/workspace':
      return <div data-page="workspace"><PageSlot route="workspace" props={{}} fallback={<Workspace />} /></div>
    case '/memory':
      return <div data-page="memory"><PageSlot route="memory" props={{}} fallback={<MemoryPage />} /></div>
    case '/memory/ops':
      return <div data-page="memory-ops" className="dash-win__ops"><MemoryPanel /></div>
    case '/knowledge':
      return <div data-page="knowledge"><Knowledge /></div>
    case '/articles':
      return <div data-page="articles"><PageSlot route="articles" props={{}} fallback={<Articles />} /></div>
    case '/import':
      return <div data-page="import"><PageSlot route="import" props={{}} fallback={<Import />} /></div>
    case '/analyze':
      return <div data-page="analyze"><PageSlot route="analyze" props={{}} fallback={<Analyze />} /></div>
    case '/graph':
      return <div data-page="graph"><PageSlot route="graph" props={{}} fallback={<Graph />} /></div>
    case '/snapshots':
      return <div data-page="snapshots"><Snapshots /></div>
    case '/multi-agent':
      return <div data-page="multi-agent"><PageSlot route="multi-agent" props={{}} fallback={<MultiAgent />} /></div>
    case '/system':
      return <div data-page="system"><PageSlot route="subconscious" props={{}} fallback={<SystemPanel />} /></div>
    case '/stats':
      return <div data-page="stats"><PageSlot route="stats" props={{}} fallback={<Stats />} /></div>
    case '/settings':
      return <div data-page="settings"><PageSlot route="settings" props={{}} fallback={<Settings />} /></div>
    case '/debug':
      return <div data-page="debug"><ContextDebug /></div>
  }

  const articleMatch = /^\/article\/(.+)$/.exec(route)
  if (articleMatch) {
    const articleUrl = decodeURIComponent(articleMatch[1])
    return (
      <div data-page="article">
        <PageSlot route="article" props={{ url: articleUrl }} fallback={<ArticleDetailPage url={articleUrl} />} />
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
    return <PageSlot route="agent" props={{ id: peerId }} fallback={<AgentDetail key={peerId} peerId={peerId} />} />
  }

  const browserId = browserIdFromRoute(route)
  if (browserId) {
    return <BrowserTabPane key={browserId} browserId={browserId} onBoundBrowser={onBoundBrowser} />
  }

  return null
}

function QuickTabMenu({
  anchorRef,
  openRoutes,
  activeId,
  dynamicCount,
  onNewBrowserTab,
  onSelectTool,
  onSelectHome,
  onCloseOther,
  onCloseAll,
  onClose,
}: {
  anchorRef: RefObject<HTMLButtonElement | null>
  openRoutes: ReadonlySet<string>
  activeId: string
  dynamicCount: number
  onNewBrowserTab: () => void
  onSelectTool: (path: string, href: string) => void
  onSelectHome: () => void
  onCloseOther: () => void
  onCloseAll: () => void
  onClose: () => void
}) {
  const menuRef = useRef<HTMLDivElement>(null)
  const [query, setQuery] = useState('')
  const [pos, setPos] = useState<{ left: number; top: number; maxHeight: number } | null>(null)

  useLayoutEffect(() => {
    const place = () => {
      const anchor = anchorRef.current
      if (!anchor) return
      const rect = anchor.getBoundingClientRect()
      const width = Math.min(280, window.innerWidth - 16)
      const left = Math.max(8, Math.min(rect.left, window.innerWidth - width - 8))
      const top = Math.min(rect.bottom + 6, window.innerHeight - 160)
      const maxHeight = Math.max(180, window.innerHeight - top - 12)
      setPos({ left, top, maxHeight })
    }
    place()
    window.addEventListener('resize', place)
    return () => window.removeEventListener('resize', place)
  }, [anchorRef])

  useEffect(() => {
    const onPointerDown = (event: PointerEvent) => {
      const target = event.target as Node
      if (menuRef.current?.contains(target) || anchorRef.current?.contains(target)) return
      onClose()
    }
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return
      event.preventDefault()
      event.stopPropagation()
      onClose()
      anchorRef.current?.focus({ preventScroll: true })
    }
    document.addEventListener('pointerdown', onPointerDown)
    window.addEventListener('keydown', onKeyDown, true)
    return () => {
      document.removeEventListener('pointerdown', onPointerDown)
      window.removeEventListener('keydown', onKeyDown, true)
    }
  }, [anchorRef, onClose])

  if (!pos) return null

  const filter = query.trim().toLowerCase()
  const groups = filter
    ? [{
        title: '搜索结果',
        items: [...DASHBOARD_TOOLS, ...DASHBOARD_QUICK_LINKS].filter(item =>
          [item.label, item.path, 'description' in item ? item.description : item.parent, ...item.keywords]
            .some(field => field.toLowerCase().includes(filter))),
      }]
    : DASHBOARD_GROUPS.map(group => ({
        title: group.title,
        items: DASHBOARD_TOOLS.filter(tool => tool.group === group.id),
      }))

  return createPortal(
    <div
      ref={menuRef}
      className="rukksh-surface dash-quickmenu scrollbar-slim"
      role="menu"
      aria-label="打开标签页"
      style={{ left: pos.left, top: pos.top, maxHeight: pos.maxHeight }}
    >
      <div className="dash-quickmenu__head">
        <form
          className="dash-quickmenu__search"
          role="search"
          onSubmit={event => {
            event.preventDefault()
            const first = groups[0]?.items[0]
            if (!filter || !first) return
            onSelectTool(first.path, first.href)
            onClose()
          }}
        >
          <input type="search" aria-label="筛选 Dashboard 模块" placeholder="搜索模块或页面"
            value={query} onChange={event => setQuery(event.target.value)} autoComplete="off" />
          {query && (
            <button type="button" aria-label="清空筛选" onClick={() => setQuery('')}>
              <X size={14} aria-hidden="true" />
            </button>
          )}
        </form>
        <button
          type="button"
          className="dash-quickmenu__home"
          role="menuitem"
          onClick={() => {
            onSelectHome()
            onClose()
          }}
        >
          Dashboard 总览
        </button>
      </div>
      {!filter && (
        <div className="dash-quickmenu__group">
          <button
            type="button"
            role="menuitem"
            className="dash-quickmenu__item is-open"
            onClick={() => {
              onNewBrowserTab()
              onClose()
            }}
          >
            <AppIcon name="globe" size={15} />
            <span>新建 AI 随行网页</span>
          </button>
        </div>
      )}
      {groups.map(({ title, items }) => (
        <div key={title} className="dash-quickmenu__group">
          <p className="dash-quickmenu__label">{items.length ? title : '未找到匹配的页面'}</p>
          {items.map(tool => {
            const isOpen = openRoutes.has(tool.path)
            return (
              <button
                key={tool.path}
                type="button"
                role="menuitem"
                className={`dash-quickmenu__item${isOpen ? ' is-open' : ''}`}
                onClick={() => {
                  onSelectTool(tool.path, tool.href)
                  onClose()
                }}
              >
                <AppIcon name={tool.icon} size={15} />
                <span>{tool.label}</span>
                {isOpen && <i className="dash-quickmenu__dot" aria-label="已打开" />}
              </button>
            )
          })}
        </div>
      ))}
      {dynamicCount > 0 && (
        <div className="dash-quickmenu__footer">
          {dynamicCount > 1 && activeId !== DASHBOARD_HOME_ID && (
            <button
              type="button"
              role="menuitem"
              onClick={() => {
                onCloseOther()
                onClose()
              }}
            >
              关闭其他标签
            </button>
          )}
          <button
            type="button"
            role="menuitem"
            className="is-danger"
            onClick={() => {
              onCloseAll()
              onClose()
            }}
          >
            关闭全部标签 ({dynamicCount})
          </button>
        </div>
      )}
    </div>,
    document.body,
  )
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
  const [quickOpen, setQuickOpen] = useState(false)
  const [tabContextMenu, setTabContextMenu] = useState<{
    tabId: string
    x: number
    y: number
    stripScrollLeft: number
  } | null>(null)
  const menuButtonRef = useRef<HTMLButtonElement>(null)
  const stripRef = useRef<HTMLDivElement>(null)
  const paneRef = useRef<HTMLDivElement>(null)
  const scrollByTabRef = useRef(new Map<string, number>())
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
  const openRoutes = useMemo(() => new Set(dynamicTabs.map(tab => tab.route)), [dynamicTabs])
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

  const openToolHref = useCallback((path: string, fallbackHref: string) => {
    const existing = tabStateRef.current.tabs.find(tab => tab.route === path)
    openHref(existing?.href ?? fallbackHref)
  }, [openHref])

  const activateTab = useCallback((tab: DashboardTab) => {
    setQuickOpen(false)
    setTabContextMenu(null)
    openHref(tab.href)
  }, [openHref])

  const openNewBrowserTab = useCallback(() => {
    setQuickOpen(false)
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
    <div className="dash-tabs" role="region" aria-label="Dashboard 标签页">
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
                setQuickOpen(false)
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
                onClick={() => activateTab(tab)}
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

      <button
        ref={menuButtonRef}
        type="button"
        className={`dash-tabs__action dash-tabs__more${quickOpen ? ' is-open' : ''}`}
        aria-label="更多标签页操作"
        aria-haspopup="menu"
        aria-expanded={quickOpen}
        title="快捷打开模块或管理标签"
        onClick={() => {
          setTabContextMenu(null)
          setQuickOpen(open => !open)
        }}
      >
        <Ellipsis size={15} aria-hidden="true" />
      </button>

      {quickOpen && (
        <QuickTabMenu
          anchorRef={menuButtonRef}
          openRoutes={openRoutes}
          activeId={activeTab.id}
          dynamicCount={dynamicTabs.length}
          onNewBrowserTab={openNewBrowserTab}
          onSelectTool={openToolHref}
          onSelectHome={() => activateTab(homeTab)}
          onCloseOther={() => handleCloseOther(activeTab.id)}
          onCloseAll={handleCloseAll}
          onClose={() => setQuickOpen(false)}
        />
      )}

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
