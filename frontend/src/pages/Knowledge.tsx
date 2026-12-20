import { useEffect, useState } from 'react'
import { articles, loginUrlOf, type ArticleItem } from '../api/client'
import { listSnapshots, type WebSnapshot } from '../api/webSnapshots'
import { AppIcon } from '../components/AppIcon'
import { useDashboardWindow } from './dashboard/dashboardContext'
import './knowledge.css'

const RECENT_LIMIT = 6
type FeedKind = 'articles' | 'snapshots'

function fmtShortDate(ts?: number): string {
  if (typeof ts !== 'number' || !Number.isFinite(ts) || ts <= 0) return ''
  return new Date(ts).toLocaleDateString('zh-CN', { month: 'numeric', day: 'numeric' })
}

function hostOf(rawUrl: string): string {
  try {
    return new URL(rawUrl).hostname.replace(/^www\./, '')
  } catch {
    return ''
  }
}

export default function Knowledge() {
  const win = useDashboardWindow()
  const [feed, setFeed] = useState<FeedKind>('articles')
  const [reloadTick, setReloadTick] = useState(0)

  const [docState, setDocState] = useState<{
    loading: boolean
    error: boolean
    total: number | null
    items: ArticleItem[]
  }>({ loading: true, error: false, total: null, items: [] })

  const [snapState, setSnapState] = useState<{
    loading: boolean
    error: boolean
    items: WebSnapshot[]
  }>({ loading: true, error: false, items: [] })

  const hrefOf = (path: string) => win?.tabs.find(tab => tab.route === path)?.href ?? `#${path}`

  useEffect(() => {
    let active = true

    void articles(1, RECENT_LIMIT)
      .then((res) => {
        if (!active) return
        const list = res && Array.isArray(res.items) ? res.items : []
        const total = res && typeof res.total === 'number' ? res.total : list.length
        setDocState({ loading: false, error: false, total, items: list })
      })
      .catch((err: unknown) => {
        if (!active) return
        const loginUrl = loginUrlOf(err)
        if (loginUrl) {
          window.location.assign(loginUrl)
          return
        }
        setDocState(prev => ({ ...prev, loading: false, error: true }))
      })

    void listSnapshots(1)
      .then((res) => {
        if (!active) return
        const list = Array.isArray(res) ? res.filter(item => item && typeof item.id === 'string') : []
        setSnapState({ loading: false, error: false, items: list })
      })
      .catch((err: unknown) => {
        if (!active) return
        const loginUrl = loginUrlOf(err)
        if (loginUrl) {
          window.location.assign(loginUrl)
          return
        }
        setSnapState(prev => ({ ...prev, loading: false, error: true }))
      })

    return () => { active = false }
  }, [reloadTick])

  const retryLoad = () => {
    setDocState(prev => ({ ...prev, loading: true, error: false }))
    setSnapState(prev => ({ ...prev, loading: true, error: false }))
    setReloadTick(v => v + 1)
  }

  const docMeta = docState.total !== null
    ? `${docState.total} 篇`
    : docState.loading ? '读取中…' : '目录'

  const snapMeta = !snapState.loading && !snapState.error
    ? `${snapState.items.length >= 20 ? '20+' : snapState.items.length} 条`
    : snapState.loading ? '读取中…' : '快照库'

  const recentSnapshots = snapState.items.slice(0, RECENT_LIMIT)
  const activeLoading = feed === 'articles' ? docState.loading : snapState.loading
  const activeError = feed === 'articles' ? docState.error : snapState.error
  const activeCount = feed === 'articles' ? docState.items.length : recentSnapshots.length

  return (
    <div className="kn-page kn-hub">
      <header className="kn-hub__head">
        <h1 className="kn-hub__title">知识库</h1>
        <div className="kn-hub__actions">
          <a className="kn-btn kn-btn--sm" href={hrefOf('/analyze')}>
            <AppIcon name="analyze" size={14} />
            文档分析
          </a>
          <a className="kn-btn kn-btn--sm kn-btn--primary" href={hrefOf('/import')}>
            <AppIcon name="import" size={14} />
            文档导入
          </a>
        </div>
      </header>

      <nav className="kn-hub__grid" aria-label="知识库目录">
        <a className="kn-hub__tile" href={hrefOf('/articles')}>
          <span className="kn-hub__tile-icon"><AppIcon name="doc" size={18} /></span>
          <span className="kn-hub__tile-body">
            <strong>文档</strong>
            <span>{docMeta}</span>
          </span>
          <AppIcon className="kn-hub__tile-chevron" name="chevron-right" size={15} />
        </a>

        <a className="kn-hub__tile" href={hrefOf('/snapshots')}>
          <span className="kn-hub__tile-icon"><AppIcon name="snapshot" size={18} /></span>
          <span className="kn-hub__tile-body">
            <strong>网页快照</strong>
            <span>{snapMeta}</span>
          </span>
          <AppIcon className="kn-hub__tile-chevron" name="chevron-right" size={15} />
        </a>

        <a className="kn-hub__tile" href={hrefOf('/graph')}>
          <span className="kn-hub__tile-icon"><AppIcon name="graph" size={18} /></span>
          <span className="kn-hub__tile-body">
            <strong>知识图谱</strong>
            <span>实体关系</span>
          </span>
          <AppIcon className="kn-hub__tile-chevron" name="chevron-right" size={15} />
        </a>
      </nav>

      <section className="kn-hub__panel" aria-label="最近内容">
        <div className="kn-hub__panel-head">
          <div className="kn-hub__switch" role="tablist" aria-label="内容类型">
            <button
              type="button"
              role="tab"
              aria-selected={feed === 'articles'}
              className="kn-hub__switch-btn"
              onClick={() => setFeed('articles')}
            >
              最近文档
            </button>
            <button
              type="button"
              role="tab"
              aria-selected={feed === 'snapshots'}
              className="kn-hub__switch-btn"
              onClick={() => setFeed('snapshots')}
            >
              最近快照
            </button>
          </div>
          <a className="kn-hub__all" href={hrefOf(feed === 'articles' ? '/articles' : '/snapshots')}>
            全部
            <AppIcon name="chevron-right" size={14} />
          </a>
        </div>

        {activeError ? (
          <div className="kn-hub__state" role="alert">
            <span>{feed === 'articles' ? '文档列表读取失败' : '快照列表读取失败'}</span>
            <button type="button" className="kn-hub__state-action" onClick={retryLoad}>
              重试
            </button>
          </div>
        ) : activeLoading && activeCount === 0 ? (
          <p className="kn-hub__state" role="status">正在读取…</p>
        ) : activeCount === 0 ? (
          <div className="kn-hub__state">
            <span>{feed === 'articles' ? '暂无文档' : '暂无网页快照'}</span>
            <a className="kn-hub__state-action" href={hrefOf(feed === 'articles' ? '/import' : '/snapshots')}>
              {feed === 'articles' ? '文档导入' : '去获取'}
            </a>
          </div>
        ) : (
          <ul className="kn-hub__list" role="list">
            {feed === 'articles'
              ? docState.items.map((item) => {
                  const date = fmtShortDate(item.createdAt)
                  return (
                    <li key={item.url}>
                      <a className="kn-hub__row" href={`#/article/${encodeURIComponent(item.url)}`}>
                        <AppIcon className="kn-hub__row-icon" name="doc" size={15} />
                        <span className="kn-hub__row-title">{item.title}</span>
                        {date && <span className="kn-hub__row-meta">{date}</span>}
                      </a>
                    </li>
                  )
                })
              : recentSnapshots.map((item) => {
                  const host = hostOf(item.url)
                  const date = fmtShortDate(item.capturedAt || item.savedAt)
                  const meta = [host, date].filter(Boolean).join(' · ')
                  return (
                    <li key={item.id}>
                      <a className="kn-hub__row" href={`#/snapshots/${encodeURIComponent(item.id)}`}>
                        <AppIcon className="kn-hub__row-icon" name="snapshot" size={15} />
                        <span className="kn-hub__row-title">{item.title}</span>
                        {meta && <span className="kn-hub__row-meta">{meta}</span>}
                      </a>
                    </li>
                  )
                })}
          </ul>
        )}
      </section>
    </div>
  )
}
