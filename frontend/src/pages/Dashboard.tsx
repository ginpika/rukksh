import { useMemo, useState } from 'react'
import { ArrowUpRight, Search, X } from 'lucide-react'
import { BRAND } from '../branding'
import { AppIcon } from '../components/AppIcon'
import {
  DASHBOARD_GROUPS,
  DASHBOARD_HOME_ID,
  DASHBOARD_QUICK_LINKS,
  DASHBOARD_TOOLS,
  type DashboardQuickLink,
  type DashboardToolDef,
} from './dashboard/dashboardTabs'
import { useDashboardWindow } from './dashboard/dashboardContext'
import './dashboard.css'

function matchesQuery(query: string, fields: string[]): boolean {
  if (!query) return true
  return fields.some(field => field.toLowerCase().includes(query))
}

export default function Dashboard() {
  const win = useDashboardWindow()
  const [query, setQuery] = useState('')
  const normalized = query.trim().toLowerCase()

  const openTabs = useMemo(
    () => (win?.tabs ?? []).filter(tab => tab.id !== DASHBOARD_HOME_ID),
    [win?.tabs],
  )
  const openTabByRoute = useMemo(() => new Map(openTabs.map(tab => [tab.route, tab])), [openTabs])

  const filteredGroups = useMemo(() => (
    DASHBOARD_GROUPS.map(group => ({
      ...group,
      tools: DASHBOARD_TOOLS.filter(tool => (
        tool.group === group.id
        && matchesQuery(normalized, [tool.label, tool.description, tool.path, ...tool.keywords])
      )),
    })).filter(group => group.tools.length > 0)
  ), [normalized])

  const filteredQuickLinks = useMemo(() => (
    DASHBOARD_QUICK_LINKS.filter(link => (
      matchesQuery(normalized, [link.label, link.parent, link.path, ...link.keywords])
    ))
  ), [normalized])

  const firstMatch: DashboardToolDef | DashboardQuickLink | undefined =
    filteredGroups[0]?.tools[0] ?? filteredQuickLinks[0]
  const hasMatches = filteredGroups.length > 0 || filteredQuickLinks.length > 0

  return (
    <div className="dash-home" data-page="dashboard">
      <header className="dash-home__hero">
        <div className="dash-home__intro">
          <p className="dash-home__eyebrow">
            <span className="dash-home__dot" aria-hidden="true" />
            {BRAND.name} · WORKSPACE
          </p>
          <h1>Dashboard</h1>
          <p className="dash-home__lead">
            所有模块与内置 Playwright 网页均以标签页管理，点击顶部 + 号即可开启 AI 随行浏览，或在右上角一键关闭回到对话。
          </p>
        </div>

        <form
          className="dash-home__search"
          role="search"
          onSubmit={event => {
            event.preventDefault()
            if (normalized && firstMatch) {
              if (win) win.openHref(firstMatch.href)
              else window.location.hash = firstMatch.href
            }
          }}
        >
          <Search size={15} aria-hidden="true" />
          <input
            type="search"
            value={query}
            onChange={event => setQuery(event.target.value)}
            placeholder="快速筛选模块或页面…"
            aria-label="筛选 Dashboard 模块"
            autoComplete="off"
          />
          {query && (
            <button
              type="button"
              className="dash-home__search-clear"
              aria-label="清空筛选"
              onClick={() => setQuery('')}
            >
              <X size={14} aria-hidden="true" />
            </button>
          )}
        </form>
      </header>

      {openTabs.length > 0 && !normalized && (
        <section className="dash-open-strip" aria-label="已打开的标签页">
          <span className="dash-open-strip__label">已打开 ({openTabs.length})</span>
          <div className="dash-open-strip__list">
            {openTabs.map(tab => (
              <a
                key={tab.id}
                href={tab.href}
                className="dash-open-pill"
              >
                <AppIcon name={tab.icon} size={13} />
                <span>{tab.title}</span>
              </a>
            ))}
          </div>
          {win && (
            <button
              type="button"
              className="dash-open-strip__clear"
              onClick={win.closeAllTabs}
            >
              关闭全部标签
            </button>
          )}
        </section>
      )}

      {!hasMatches ? (
        <div className="dash-empty" role="status">
          <p>没有找到与「{query.trim()}」匹配的模块或页面。</p>
          <button type="button" onClick={() => setQuery('')}>清空筛选</button>
        </div>
      ) : (
        <nav className="dash-sections" aria-label="工具入口">
          {filteredGroups.map(group => (
            <section key={group.id} className="dash-section" aria-labelledby={`dash-group-${group.id}`}>
              <div className="dash-section__head">
                <h2 id={`dash-group-${group.id}`}>{group.title}</h2>
                <span>{group.subtitle}</span>
              </div>
              <ul className="dash-cards" role="list">
                {group.tools.map(tool => {
                  const openTab = openTabByRoute.get(tool.path)
                  const isOpen = Boolean(openTab)
                  return (
                    <li key={tool.path}>
                      <a className={`dash-card${isOpen ? ' is-open' : ''}`} href={openTab?.href ?? tool.href}>
                        <div className="dash-card__top">
                          <span className="dash-card__icon">
                            <AppIcon name={tool.icon} size={20} />
                          </span>
                          {isOpen ? (
                            <span className="dash-card__badge">
                              <i aria-hidden="true" />已打开
                            </span>
                          ) : (
                            <span className="dash-card__arrow" aria-hidden="true">
                              <ArrowUpRight size={15} />
                            </span>
                          )}
                        </div>
                        <strong className="dash-card__title">{tool.label}</strong>
                        <p className="dash-card__desc">{tool.description}</p>
                      </a>
                    </li>
                  )
                })}
              </ul>
            </section>
          ))}

          {filteredQuickLinks.length > 0 && (
            <section className="dash-section dash-section--quick" aria-labelledby="dash-group-quick">
              <div className="dash-section__head">
                <h2 id="dash-group-quick">快捷直达</h2>
                <span>常用子页面直接以独立标签打开</span>
              </div>
              <div className="dash-quick-grid">
                {filteredQuickLinks.map(link => {
                  const openTab = openTabByRoute.get(link.path)
                  const isOpen = Boolean(openTab)
                  return (
                    <a
                      key={link.path}
                      href={openTab?.href ?? link.href}
                      className={`dash-quick-pill${isOpen ? ' is-open' : ''}`}
                    >
                      <AppIcon name={link.icon} size={14} />
                      <span className="dash-quick-pill__label">{link.label}</span>
                      <span className="dash-quick-pill__parent">{link.parent}</span>
                    </a>
                  )
                })}
              </div>
            </section>
          )}
        </nav>
      )}
    </div>
  )
}
