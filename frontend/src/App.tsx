import { useCallback, useEffect, useId, useMemo, useRef, useState, type ReactNode } from 'react'
import { ArrowLeftToLine, Download, Settings as SettingsIcon, UserRound } from 'lucide-react'
import { loginUrlOf, logout, me, type SsoUser } from './api/client'
import { isDesktopShell, backToLauncher, openDesktopHome } from './api/desktop'
import { promptPwaInstall, usePwaState } from './pwa/pwaStore'
import AgentHome from './pages/agent/AgentHome'
import SidebarDeepSeekBalance from './pages/agent/SidebarDeepSeekBalance'
import AgentConversation from './pages/agent/AgentConversation'
import DashboardWindow from './pages/dashboard/DashboardWindow'
import {
  browserTabHref,
  createInitialDashboardTabs,
  ensureBackgroundBrowserTab,
  isDashboardRoute,
  openOrActivateDashboardTab,
  removeBrowserTabIfPresent,
  type DashboardTabState,
} from './pages/dashboard/dashboardTabs'
import {
  selectActiveAgentBrowser,
  subscribeBrowserLifecycle,
  useBrowserLiveStream,
  useLiveBrowsers,
} from './components/browserLive'
import { DesktopFrame } from './shell/DesktopFrame'
import { browserRoute, routeFromHash } from './shell/routes'
import { PortalAppearanceContext } from './components/portalAppearance'
import ChatNotifier from './components/ChatNotifier'
import { requestOpenSession } from './components/chatOpener'

// Some static hosts serve index.html even for unknown paths.
const appEntry = import.meta.env.MODE === 'pages' || window.location.pathname === '/' || window.location.pathname === '/index.html'

function readHashLocation() {
  const hash = window.location.hash || '#/'
  return { hash, route: appEntry ? browserRoute(hash) : null }
}

function UserMenu({
  user,
  onLogout,
  open,
  onOpenChange,
  balance,
}: {
  user: SsoUser
  onLogout: () => void
  open: boolean
  onOpenChange: (next: boolean) => void
  balance?: ReactNode
}) {
  const boxRef = useRef<HTMLDivElement>(null)
  const triggerRef = useRef<HTMLButtonElement>(null)
  const panelId = useId()
  const pwa = usePwaState()
  const [failedAvatarUrl, setFailedAvatarUrl] = useState<string>()

  useEffect(() => {
    if (!open) return
    const onDown = (e: MouseEvent) => {
      if (boxRef.current && !boxRef.current.contains(e.target as Node)) onOpenChange(false)
    }
    const onKey = (e: KeyboardEvent) => {
      if (!e.defaultPrevented && e.key === 'Escape') onOpenChange(false)
    }
    document.addEventListener('mousedown', onDown)
    document.addEventListener('keydown', onKey)
    return () => {
      document.removeEventListener('mousedown', onDown)
      document.removeEventListener('keydown', onKey)
    }
  }, [open, onOpenChange])

  const name = user.nickname || user.username
  const avatarUrl = user.avatarUrl?.trim()
  const renderAvatar = (size: string, alt = name) =>
    avatarUrl && avatarUrl !== failedAvatarUrl ? (
      <img
        src={avatarUrl}
        alt={alt}
        onError={() => setFailedAvatarUrl(avatarUrl)}
        className={`${size} shrink-0 rounded-full object-cover`}
      />
    ) : (
      <span
        aria-hidden="true"
        className={`${size} flex shrink-0 items-center justify-center rounded-full bg-fg/10 text-muted`}
      >
        <UserRound size={20} />
      </span>
    )

  return (
    <div
      ref={boxRef}
      className="relative min-w-0"
      onKeyDown={open ? (event) => {
        if (event.key !== 'Escape') return
        event.preventDefault()
        onOpenChange(false)
        triggerRef.current?.focus()
      } : undefined}
    >
      <button
        ref={triggerRef}
        type="button"
        aria-label="用户"
        aria-expanded={open}
        aria-controls={open ? panelId : undefined}
        title={name}
        onClick={() => onOpenChange(!open)}
        className="sl-agents__account-button"
      >
        {renderAvatar('h-full w-full')}
      </button>
      {open && (
        <div id={panelId} className="sl-agents__account-panel scrollbar-slim">
          <div className="sl-agents__account-identity">
            {renderAvatar('h-8 w-8', '')}
            <span>{name}</span>
          </div>
          {balance}
          <hr className="sl-agents__account-divider" />
          <a href="#/settings" className="sl-agents__account-action" onClick={() => onOpenChange(false)}>
            <SettingsIcon size={15} aria-hidden="true" />
            设置
          </a>
          {pwa.canInstall && !pwa.installed && !pwa.desktopShell && (
            <button
              type="button"
              className="sl-agents__account-action"
              disabled={pwa.installing}
              onClick={() => {
                onOpenChange(false)
                void promptPwaInstall()
              }}
            >
              <Download size={15} aria-hidden="true" />
              安装应用
            </button>
          )}
          {isDesktopShell() && (
            <button type="button" className="sl-agents__account-action" onClick={() => {
              onOpenChange(false)
              openDesktopHome()
            }}>
              <ArrowLeftToLine size={15} aria-hidden="true" />
              返回标题
            </button>
          )}
          {user.id !== 'local-dev' && (
            <button type="button" className="sl-agents__account-action" onClick={() => {
              onOpenChange(false)
              onLogout()
            }}>登出</button>
          )}
        </div>
      )}
    </div>
  )
}

function App() {
  const [location, setLocation] = useState(readHashLocation)
  const { route } = location
  const [dashboardOpen, setDashboardOpen] = useState(false)
  const [dashboardTabs, setDashboardTabs] = useState<DashboardTabState>(createInitialDashboardTabs)

  const openDashboard = useCallback((href: string) => {
    setDashboardTabs(current => openOrActivateDashboardTab(current, href))
    setDashboardOpen(true)
  }, [])

  const closeDashboardWindow = useCallback(() => {
    setDashboardOpen(false)
  }, [])

  useEffect(() => {
    const onChange = () => {
      setLocation(readHashLocation())
      setDashboardOpen(false)
      window.scrollTo(0, 0)
    }
    window.addEventListener('hashchange', onChange)
    return () => window.removeEventListener('hashchange', onChange)
  }, [])

  useEffect(() => {
    if (route !== '/') return
    // Capture in-app links, including clicks in portals and dialogs.
    const onLink = (event: MouseEvent) => {
      if (event.defaultPrevented || event.button > 1) return
      const link = event.target instanceof Element ? event.target.closest('a[href]') : null
      if (!(link instanceof HTMLAnchorElement) || link.hasAttribute('download')) return
      const href = link.getAttribute('href')
      if (!href?.startsWith('#/')) return
      // Markdown links may target a new browser tab. Internal destinations only exist here.
      if (isDashboardRoute(routeFromHash(href))) {
        event.preventDefault()
        openDashboard(href)
        return
      }
      if (!link.closest('[data-internal-window]')) return
      if (href.startsWith('#/?workChat=')) {
        event.preventDefault()
        const id = new URLSearchParams(href.slice(3)).get('workChat')
        if (id) { requestOpenSession(id); closeDashboardWindow() }
      } else if (href.startsWith('#/?groupProject=') || href.startsWith('#/?codingRun=')) {
        event.preventDefault()
        setLocation({ route: '/', hash: href })
        closeDashboardWindow()
      }
    }
    document.addEventListener('click', onLink, true)
    document.addEventListener('auxclick', onLink, true)
    return () => {
      document.removeEventListener('click', onLink, true)
      document.removeEventListener('auxclick', onLink, true)
    }
  }, [route, openDashboard, closeDashboardWindow])

  const [user, setUser] = useState<SsoUser | null>(null)
  const [connErr, setConnErr] = useState<string | null>(null)

  // Keep real-time Playwright co-browsing SSE active while signed in, syncing live tabs automatically.
  useBrowserLiveStream(Boolean(user))
  const liveBrowsers = useLiveBrowsers()

  useEffect(() => subscribeBrowserLifecycle({
    onOpened: session => {
      const fallbackTitle = (() => {
        try { return new URL(session.url).hostname.replace(/^www\./, '') } catch { return '网页' }
      })()
      setDashboardTabs(current => ensureBackgroundBrowserTab(
        current,
        session.browserId,
        session.title || fallbackTitle,
      ))
    },
    onClosed: browserId => {
      setDashboardTabs(current => removeBrowserTabIfPresent(current, browserId).state)
    },
  }), [])

  const activeAgentBrowser = useMemo(() => selectActiveAgentBrowser(liveBrowsers), [liveBrowsers])
  const bannerBrowser = activeAgentBrowser ?? liveBrowsers[0] ?? null
  const [userOpen, setUserOpen] = useState(false)

  useEffect(() => {
    me()
      .then(setUser)
      .catch((e: unknown) => {
        const loginUrl = loginUrlOf(e)
        if (loginUrl) {
          window.location.assign(loginUrl)
        } else {
          setConnErr(e instanceof Error ? e.message : String(e))
        }
      })
  }, [])

  const handleLogout = async () => {
    try {
      await logout()
    } catch {
      // 即使后端不可达也刷新本地状态
    }
    // 桌面端：交回壳处理——回到引导页，别让窗口被后端 302 到 hostid 登录页
    if (isDesktopShell()) {
      backToLauncher()
      return
    }
    window.location.reload()
  }

  let content: ReactNode
  if (route === '/') {
    content = (
      <div className="rukksh-app-host rukksh-surface">
        <div
          className="rukksh-app-host__home"
          aria-hidden={dashboardOpen || undefined}
          inert={dashboardOpen || undefined}
        >
          <AgentHome
            connErr={connErr}
            homeLocation={location}
            openDashboard={openDashboard}
            occluded={dashboardOpen}
            userSlot={settings => user && (
              <UserMenu user={user} onLogout={handleLogout} open={userOpen} onOpenChange={setUserOpen}
                balance={<SidebarDeepSeekBalance settings={settings} />} />
            )}
          />
        </div>
        {!dashboardOpen && bannerBrowser && (
          <a
            href={browserTabHref(bannerBrowser.browserId)}
            className="live-browser-pill"
            aria-label={activeAgentBrowser ? '查看 AI 实时浏览器' : '打开 AI 随行网页'}
          >
            <span className={`live-browser-pill__dot${activeAgentBrowser ? '' : ' is-shared'}`} />
            <span className="live-browser-pill__text">
              {activeAgentBrowser
                ? `AI 正在浏览：${activeAgentBrowser.lastDetail || activeAgentBrowser.title || '网页'}`
                : `AI 随行网页 · ${bannerBrowser.title || '网页'}${liveBrowsers.length > 1 ? ` (${liveBrowsers.length})` : ''}`}
            </span>
            <span className="live-browser-pill__cta">
              {activeAgentBrowser ? '实时查看' : '继续浏览'}
            </span>
          </a>
        )}
        {dashboardOpen && (
          <DashboardWindow tabState={dashboardTabs} setTabState={setDashboardTabs} onClose={closeDashboardWindow} />
        )}
      </div>
    )
  } else {
    content = route === '/agent-conversation' ? <AgentConversation /> : <NotFound />
  }

  return (
    <PortalAppearanceContext value="rukksh-surface">
      {isDesktopShell() ? <DesktopFrame>{content}</DesktopFrame> : content}
      {route && <ChatNotifier onOpenHome={route === '/' ? closeDashboardWindow : undefined} />}
    </PortalAppearanceContext>
  )
}

function NotFound() {
  return (
    <div className="rukksh-surface flex h-dvh items-center justify-center overflow-y-auto px-6 py-16">
      <div className="flex w-full max-w-md flex-col items-center gap-3 rounded-xl border border-line bg-[var(--sl-panel)] px-8 py-10 text-center">
        <span className="rounded-full bg-[var(--sl-side)] px-3 py-1 font-mono text-xs font-semibold tracking-wider text-muted">
          404
        </span>
        <h1 className="text-lg font-semibold text-fg">页面不存在</h1>
        <p className="text-sm leading-relaxed text-muted">
          你访问的地址没有对应页面，可能已被移动或链接有误。
        </p>
        <a
          href={appEntry ? '#/' : '/'}
          className="mt-2 inline-flex h-9 items-center rounded-md bg-[var(--sl-accent)] px-4 text-sm font-medium text-[var(--sl-on-accent)] transition hover:bg-[var(--sl-accent-hover)]"
        >
          返回首页
        </a>
      </div>
    </div>
  )
}

export default App
