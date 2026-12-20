import { useCallback, useEffect, useId, useMemo, useRef, useState, type ReactNode } from 'react'
import { ArrowLeftToLine, Download, Settings as SettingsIcon } from 'lucide-react'
import { loginUrlOf, logout, me, type SsoUser } from './api/client'
import { isDesktopShell, backToLauncher, openDesktopHome } from './api/desktop'
import { promptPwaInstall, usePwaState } from './pwa/pwaStore'
import AgentHome from './pages/agent/AgentHome'
import SidebarDeepSeekBalance from './pages/agent/SidebarDeepSeekBalance'
import AgentConversation from './pages/agent/AgentConversation'
import Search from './pages/Search'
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
import { ThemePanel } from './theme/registry'
import { useThemeState } from './theme/store'
import { PageSlot } from './theme/overrides'
import { AppShell } from './shell'
import { DesktopFrame } from './shell/DesktopFrame'
import { ShellIcon } from './shell/icons'
import { activePathOf } from './shell/nav'
import { isKnownRoute, routeFromHash } from './shell/routes'
import { btnOutline } from './components/ui'
import { PortalAppearanceContext } from './components/portalAppearance'
import ChatNotifier, { requestOpenSession } from './components/ChatNotifier'

function readHashLocation() {
  const hash = window.location.hash || '#/'
  return { hash, route: routeFromHash(hash) }
}

/** hostid 角色 → 展示名（未知角色原样回显） */
const ROLE_LABELS: Record<string, string> = {
  admin: '管理员',
  user: '普通用户',
}

type UserMenuVariant = 'plain' | 'chip' | 'sidebar'

/** 用户菜单里的一行只读信息：左标签右值（值可换行，长 id / 邮箱不截断） */
function InfoRow({ label, value }: { label: string; value: string }) {
  return (
    <div className="flex items-baseline gap-3">
      <dt className="shrink-0 text-faint">{label}</dt>
      <dd className="min-w-0 flex-1 break-all text-right text-fg-2">{value}</dd>
    </div>
  )
}

/**
 * header 最右侧的圆形头像按钮：点击展开简单用户菜单（信息 + 登出）。
 * 开合状态由 App 持有：切换主题会替换 shell 组件导致子树重挂，
 * 状态放在这里才不会在切主题时被重置。
 */
function UserMenu({
  user,
  onLogout,
  open,
  onOpenChange,
  placement = 'down',
  withName = false,
  variant = 'plain',
  balance,
}: {
  user: SsoUser
  onLogout: () => void
  open: boolean
  onOpenChange: (next: boolean) => void
  /** 面板弹出方向：底部栏向上，顶部栏向下 */
  placement?: 'up' | 'down'
  /** 按钮内是否展示昵称（底部栏的「头像 + 昵称」整体可点） */
  withName?: boolean
  /**
   * chip = 桌面框架标题栏里的身份胶囊（外观与引导页 .user-chip 同源，见 desktopFrame.css）；
   * plain = 外壳自己的用户按钮（跟随主题）；sidebar = 对话首页侧边栏
   */
  variant?: UserMenuVariant
  balance?: ReactNode
}) {
  const boxRef = useRef<HTMLDivElement>(null)
  const triggerRef = useRef<HTMLButtonElement>(null)
  const panelId = useId()
  const pwa = usePwaState()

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
  const roleLabel = user.role ? (ROLE_LABELS[user.role] ?? user.role) : ''
  const initial = name ? name[0].toUpperCase() : '?'
  const chip = variant === 'chip'
  const sidebar = variant === 'sidebar'
  const renderAvatar = (size: string, alt = name) =>
    user.avatarUrl ? (
      <img src={user.avatarUrl} alt={alt} className={`${size} shrink-0 rounded-full object-cover`} />
    ) : (
      <span
        aria-hidden={alt === '' || undefined}
        className={`${size} flex shrink-0 items-center justify-center rounded-full bg-fg/10 font-semibold text-fg`}
      >
        {initial}
      </span>
    )

  return (
    <div
      ref={boxRef}
      className="relative min-w-0"
      onKeyDown={sidebar && open ? (event) => {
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
        className={
          sidebar
            ? 'sl-agents__account-button'
            : chip
              ? 'df-chip'
              : withName
                ? `flex w-full min-w-0 items-center gap-2 rounded-md px-2 py-1.5 text-left transition hover:bg-fg/5 ${
                    open ? 'bg-fg/10' : ''
                  }`
                : `ui-btn ui-btn--icon h-[30px] w-[30px] overflow-hidden rounded-full border border-line transition hover:border-line-strong ${
                    open ? 'border-line-strong' : ''
                  }`
        }
      >
        {renderAvatar(chip ? 'df-chip__avatar' : withName ? 'h-7 w-7' : 'h-full w-full')}
        {(withName || chip) && (
          <span
            className={
              chip
                ? 'df-chip__name min-w-0 flex-1'
                : 'min-w-0 flex-1 truncate text-sm font-medium text-fg'
            }
          >
            {name}
          </span>
        )}
      </button>
      {open && (sidebar ? (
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
        </div>
      ) : (
        <div
          id={panelId}
          className={`ui-card ui-surface menu-pop z-[60] ${
            placement === 'up'
              ? 'absolute inset-x-0 bottom-[calc(100%+10px)]'
              : 'absolute right-0 top-[calc(100%+10px)] w-64'
          }`}
        >
          <div className="ui-card__in p-4 text-left">
            <div className="flex items-center gap-3">
              {renderAvatar('h-11 w-11')}
              <div className="min-w-0 flex-1">
                <p className="ui-heading truncate text-base">{name}</p>
                {user.username && (
                  <p className="truncate text-xs text-faint">@{user.username}</p>
                )}
              </div>
              {roleLabel && (
                <span
                  className="shrink-0 rounded-full px-2.5 py-0.5 text-2xs font-bold"
                  style={{ background: 'var(--c-accent-soft)', color: 'var(--c-accent)' }}
                >
                  {roleLabel}
                </span>
              )}
            </div>

            <dl className="mt-3 space-y-1 border-t border-line pt-3 text-xs">
              {user.email && <InfoRow label="邮箱" value={user.email} />}
              {user.id && <InfoRow label="用户 ID" value={user.id} />}
            </dl>

            {user.id !== 'local-dev' && (
              <button
                type="button"
                onClick={() => {
                  onOpenChange(false)
                  onLogout()
                }}
                className={btnOutline('mt-3 w-full')}
              >
                登出
              </button>
            )}
          </div>
        </div>
      ))}
    </div>
  )
}

function App() {
  const [location, setLocation] = useState(readHashLocation)
  // Bookmarked Dashboard URLs are entry points only. Tabs never write back to them.
  const route = isDashboardRoute(location.route) ? '/' : location.route
  const [dashboardOpen, setDashboardOpen] = useState(() => isDashboardRoute(location.route))
  const [hasVisitedHome, setHasVisitedHome] = useState(() => location.route === '/')
  const [dashboardTabs, setDashboardTabs] = useState<DashboardTabState>(() =>
    createInitialDashboardTabs(location.hash),
  )

  const openDashboard = useCallback((href: string) => {
    setDashboardTabs(current => openOrActivateDashboardTab(current, href))
    setDashboardOpen(true)
  }, [])

  const closeDashboardWindow = useCallback(() => {
    setHasVisitedHome(true)
    setDashboardOpen(false)
  }, [])

  useEffect(() => {
    const onChange = () => {
      const next = readHashLocation()
      setLocation(next)
      if (isDashboardRoute(next.route)) {
        openDashboard(next.hash)
      } else {
        setDashboardOpen(false)
        if (next.route === '/') setHasVisitedHome(true)
      }
      window.scrollTo(0, 0)
    }
    window.addEventListener('hashchange', onChange)
    return () => window.removeEventListener('hashchange', onChange)
  }, [openDashboard])

  useEffect(() => {
    // Capture links from every shell and portal, including dialogs that stop bubbling.
    const onLink = (event: MouseEvent) => {
      if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return
      const link = event.target instanceof Element ? event.target.closest('a[href]') : null
      if (!(link instanceof HTMLAnchorElement) || link.hasAttribute('download') || (link.target && link.target !== '_self')) return
      const href = link.getAttribute('href')
      if (!href?.startsWith('#/')) return
      if (isDashboardRoute(routeFromHash(href))) {
        event.preventDefault()
        openDashboard(href)
      } else if (href.startsWith('#/?workChat=') && link.closest('[data-internal-window]')) {
        event.preventDefault()
        const id = new URLSearchParams(href.slice(3)).get('workChat')
        if (id) { requestOpenSession(id); closeDashboardWindow() }
      } else if ((href.startsWith('#/?groupProject=') || href.startsWith('#/?codingRun=')) && link.closest('[data-internal-window]')) {
        event.preventDefault()
        setLocation({ route: '/', hash: href })
        closeDashboardWindow()
      }
    }
    document.addEventListener('click', onLink, true)
    return () => document.removeEventListener('click', onLink, true)
  }, [openDashboard, closeDashboardWindow])

  const [user, setUser] = useState<SsoUser | null>(null)
  const [connErr, setConnErr] = useState<string | null>(null)
  const mainRef = useRef<HTMLElement>(null)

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
  /* 外壳内的弹层开合状态必须放在这里（App 在 shell 之上，不会因换主题而重挂） */
  const [themeOpen, setThemeOpen] = useState(false)
  const [userOpen, setUserOpen] = useState(false)

  /* 非图谱路由的滚动容器是 main：切路由时回到顶部 */
  useEffect(() => {
    mainRef.current?.scrollTo(0, 0)
  }, [route])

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

  /* 每页包一层 data-page（语义锚点），内容由 PageSlot 决定：原生页面或注册表中的渲染版本 */
  const page = (
    <>
      {route === '/search' && (
        <div data-page="search" className="h-full">
          <PageSlot route="search" props={{}} fallback={<Search />} />
        </div>
      )}
      {!isKnownRoute(route) && (
        <div className="rukksh-surface flex min-h-[60vh] items-center justify-center !bg-transparent px-6 py-16">
          <div className="flex w-full max-w-md flex-col items-center gap-3 rounded-xl border border-line bg-[var(--sl-panel,var(--c-surface))] px-8 py-10 text-center">
            <span className="rounded-full bg-[var(--sl-side)] px-3 py-1 font-mono text-xs font-semibold tracking-wider text-muted">
              404
            </span>
            <h1 className="text-lg font-semibold text-fg">页面不存在</h1>
            <p className="text-sm leading-relaxed text-muted">
              你访问的地址没有对应页面，可能已被移动或链接有误。
            </p>
            <div className="mt-2 flex flex-wrap items-center justify-center gap-2.5">
              <a
                href="#/"
                className="inline-flex h-9 items-center rounded-md bg-[var(--sl-accent)] px-4 text-sm font-medium text-[var(--sl-on-accent)] transition hover:bg-[var(--sl-accent-hover)]"
              >
                返回首页
              </a>
              <button
                type="button"
                onClick={() => openDashboard('#/dashboard')}
                className="inline-flex h-9 items-center rounded-md border border-line bg-[var(--sl-side)] px-4 text-sm font-medium text-fg transition hover:bg-[var(--sl-hover)]"
              >
                打开 Dashboard
              </button>
            </div>
          </div>
        </div>
      )}
    </>
  )

  /* 桌面壳里窗口是无边框的，外壳外面还要套一层自绘框架（菜单栏 / 标题栏 / 窗口按钮）。
     身份胶囊随之挪到框架标题栏——那儿才是窗口的右上角，和窗口按钮同一行（与引导页一致）；
     因此桌面端要把外壳自己的那个槽位留空，否则同一个用户会渲染两次。
     浏览器访问时没有框架，外壳照旧自己渲染用户按钮。 */
  const desktop = isDesktopShell()
  /* 桌面端沉浸排布（默认开启，可在主题菜单里关闭）：隐藏外壳的 header/footer，
     主题按钮随之从 header 挪到窗口标题栏、身份胶囊左侧。关闭时一切照旧。 */
  const appearance = useThemeState()
  const hideChrome = desktop && (appearance.themeId === 'astrolabe' ? appearance.astrolabe.hideChrome : appearance.mono.hideChrome)
  const themePanel = (
    <ThemePanel
      open={themeOpen}
      onOpenChange={setThemeOpen}
      /* 挪到标题栏时改用深色轨按钮样式，与右侧窗口按钮统一 */
      variant={hideChrome ? 'chrome' : 'plain'}
    />
  )
  /* 桌面端标题栏的首页入口：回引导页的「启动」视图（视图一），落在身份胶囊左侧。
     点击让壳把窗口带回引导页（不登出，见 api/desktop 的 openDesktopHome）；
     样式复用标题栏工具钮（df__toolbtn） */
  const homeButton = (
    <button
      type="button"
      className="df__toolbtn"
      title="首页"
      aria-label="首页"
      onClick={openDesktopHome}
    >
      <ShellIcon name="home" />
    </button>
  )
  const renderUser = (slot: { placement: 'up' | 'down'; withName: boolean; variant?: UserMenuVariant; balance?: ReactNode }) =>
    user ? (
      <UserMenu
        user={user}
        onLogout={handleLogout}
        open={userOpen}
        onOpenChange={setUserOpen}
        {...slot}
      />
    ) : null

  /* 对话首页与叠在其上方的 Dashboard 内部多标签窗口共用无侧栏舞台。 */
  const dashboard = dashboardOpen && (
    <DashboardWindow tabState={dashboardTabs} setTabState={setDashboardTabs} onClose={closeDashboardWindow} />
  )
  let standalone: ReactNode = null
  if (route === '/') {
    standalone = (
      <PortalAppearanceContext value="rukksh-surface">
        <div className="rukksh-app-host rukksh-surface">
          {(hasVisitedHome || !dashboardOpen) && (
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
                userSlot={settings => renderUser({
                  placement: 'up', withName: false, variant: 'sidebar', balance: <SidebarDeepSeekBalance settings={settings} />,
                })}
              />
            </div>
          )}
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
          {dashboard}
        </div>
      </PortalAppearanceContext>
    )
  } else if (route === '/agent-conversation') {
    standalone = <PortalAppearanceContext value="rukksh-surface"><div className="contents" inert={dashboardOpen}><AgentConversation /></div></PortalAppearanceContext>
  }

  if (standalone) {
    return (
      <>
        {desktop ? (
          <DesktopFrame hideRail activePath={route}>
            {standalone}
          </DesktopFrame>
        ) : (
          standalone
        )}
        {route !== '/' && dashboard}
        <ChatNotifier onOpenHome={route === '/' ? closeDashboardWindow : undefined} />
      </>
    )
  }

  const shell = (
    <AppShell
      route={route}
      activePath={activePathOf(route)}
      fullBleed={false}
      hideChrome={hideChrome}
      tools={hideChrome ? null : themePanel}
      userSlot={desktop ? () => null : (slot) => renderUser(slot)}
      mainRef={mainRef}
    >
      {page}
    </AppShell>
  )

  return (
    <>
      <div className="contents" inert={dashboardOpen}>
        {desktop ? (
          <DesktopFrame
            activePath={activePathOf(route)}
            toolsSlot={hideChrome ? themePanel : null}
            homeSlot={homeButton}
            userSlot={renderUser({ placement: 'down', withName: true, variant: 'chip' })}
          >
            {shell}
          </DesktopFrame>
        ) : (
          shell
        )}
      </div>
      {dashboard}
      {/* 页级消息通知：大模型把应答异步投回会话时，无论当前在哪一页，左上角弹气泡提醒 */}
      <ChatNotifier />
    </>
  )
}

export default App
