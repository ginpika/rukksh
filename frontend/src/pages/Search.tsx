import { useAsyncRead } from '../components/useAsyncRead'
import { knowledgeError } from './knowledgeError'
import { AppIcon } from '../components/AppIcon'
import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { search } from '../api/client'
import ResultCard from '../components/ResultCard'
import WebSearchResults from '../components/WebSearchResults'
import Toast from '../components/Toast'
import { Control } from '../components/ui'
import { btnPrimary } from '../components/buttonStyles'
import { Empty } from '../components/PageElements'

/** 读取 hash 查询串参数（#/search?q=…&rag=1） */
function paramFromHash(name: string): string {
  const h = window.location.hash
  const qi = h.indexOf('?')
  return qi < 0 ? '' : (new URLSearchParams(h.slice(qi + 1)).get(name) ?? '')
}

function qFromHash(): string {
  return paramFromHash('q')
}

/** RAG 测试模式（暗门）：rag=1 时全量召回且只返回 chunk 命中 */
function ragFromHash(): boolean {
  return paramFromHash('rag') === '1'
}

function SearchIcon() {
  return (
    <AppIcon name="search" className="h-4 w-4" />
  )
}

/** 独立检索页保留查询串与历史导航，rag=1 时仅展示知识片段。 */
export default function Search() {
  const [q, setQ] = useState(qFromHash)
  /* 已提交的检索词：输入框只更新 q，不触发检索（输入法组合期间逐字符重搜会把输入法卡死） */
  const [query, setQuery] = useState(qFromHash)
  const [rag, setRag] = useState(ragFromHash)
  const [ragToast, setRagToast] = useState(rag)
  const [dismissed, setDismissed] = useState(false)

  /* hash 变化（含本页改写 q、浏览器前进后退）时同步输入框、已提交检索词与模式并重新检索 */
  useEffect(() => {
    const onChange = () => {
      const h = qFromHash()
      setQ(h)
      setQuery(h)
      const nextRag = ragFromHash()
      if (nextRag !== rag) setRagToast(nextRag)
      setRag(nextRag)
      setDismissed(false)
    }
    window.addEventListener('hashchange', onChange)
    return () => window.removeEventListener('hashchange', onChange)
  }, [rag])

  const read = useCallback(async (signal: AbortSignal) => {
    const start = performance.now()
    const res = await search(query.trim(), rag, signal)
    return { res, ms: Math.round(performance.now() - start) }
  }, [query, rag])
  const { data, loading: busy, error } = useAsyncRead(query.trim() ? read : null, { reportError: knowledgeError })
  const res = data?.res
  const ms = data?.ms ?? null

  const submit = (e: FormEvent) => {
    e.preventDefault()
    const text = q.trim()
    if (!text) return
    setQuery(text)
    window.location.assign(
      `#/search?q=${encodeURIComponent(text)}${rag ? '&rag=1' : ''}`,
    )
  }

  /* 未提交过检索词且非 RAG 模式：引导态（编辑中的输入不会切走当前结果视图，避免输入法被打断）；
     RAG 模式直接进入贴顶搜索页布局 */
  if (!query.trim() && !rag) {
    return (
      <section className="flex flex-col gap-5 pt-6">
        <header className="border-b border-line pb-3">
          <h1 className="ui-heading text-xl">检索</h1>
          <p className="ui-label mt-1">SEARCH</p>
        </header>
        <p className="text-sm text-muted">输入关键词开始检索。</p>
        <form onSubmit={submit} className="w-full max-w-2xl">
          <Control className="w-full gap-2 rounded-full py-1.5 pl-5 pr-1.5">
            <span className="shrink-0 text-faint">
              <SearchIcon />
            </span>
            <input
              value={q}
              onChange={(ev) => setQ(ev.target.value)}
              aria-label="搜索关键词"
              placeholder="输入关键词或问题…"
              className="min-w-0 flex-1"
              autoFocus
            />
            {q && (
              <button
                type="button"
                aria-label="清空搜索"
                onClick={() => setQ('')}
                className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full text-muted transition hover:bg-fg/10 hover:text-fg"
              >
                <AppIcon name="close" className="h-3.5 w-3.5" />
              </button>
            )}
            <button type="submit" className={btnPrimary()}>
              搜索
            </button>
          </Control>
        </form>
      </section>
    )
  }

  return (
    /* 顶栏固定在滚动容器之外、结果区独立滚动：搜索栏不再随滚动抖动（满幅页骨架保留） */
    <section className="flex h-full min-h-0 flex-col">
      {/* 检索失败 / RAG 测试模式进入提示（message box）：视口顶部居中悬浮，自动/点击关闭 */}
      <Toast kind="error" message={!dismissed && error ? `检索失败：${error}` : null} onClose={() => setDismissed(true)} />
      <Toast
        message={ragToast ? '当前处于 RAG 测试模式 —— 全量召回，仅返回 chunk 命中' : null}
        onClose={() => setRagToast(false)}
      />
      {/* 顶栏：可编辑的搜索框（Google 结果页式样），固定不随内容滚动 */}
      <div className="-mx-6 shrink-0 border-b border-line bg-bg px-6 pb-3 pt-4">
        <form onSubmit={submit} className="flex w-full max-w-2xl items-center gap-2">
          <Control className="min-w-0 flex-1 gap-2 rounded-full py-1 pl-4 pr-1.5">
            <span className="shrink-0 text-faint">
              <SearchIcon />
            </span>
            <input
              value={q}
              onChange={(ev) => setQ(ev.target.value)}
              aria-label="搜索关键词"
              placeholder="输入关键词或问题…"
              className="min-w-0 flex-1"
            />
            {q && (
              <button
                type="button"
                aria-label="清空搜索"
                onClick={() => setQ('')}
                className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full text-muted transition hover:bg-fg/10 hover:text-fg"
              >
                <AppIcon name="close" className="h-3.5 w-3.5" />
              </button>
            )}
          </Control>
          <button
            type="submit"
            disabled={busy}
            className={`${btnPrimary()} flex shrink-0 items-center gap-1.5 disabled:opacity-40`}
          >
            <SearchIcon />
            搜索
          </button>
        </form>
      </div>

      {/* 内容滚动区：TailwindCSS 风格细滚动条，顶栏不参与滚动 */}
      <div className="scrollbar-slim min-h-0 flex-1 overflow-y-auto">
        {/* 统计行：Google 式「约 N 条结果（用时 X 秒）」 */}
        <div className="w-full max-w-3xl pt-5">
          {busy ? (
            <p className="text-sm text-hint">正在检索 …</p>
          ) : res ? (
            <p className="text-sm text-faint">
              约 {res.hits.length + (res.web?.results.length ?? 0)} 条结果
              {ms !== null && (<>（用时 {(ms / 1000).toFixed(2)} 秒）</>)}
            </p>
          ) : null}
        </div>

        {/* 结果列表（重检索时保留旧结果，Google 式原地刷新） */}
        {res && (
          <div className="mt-2 w-full max-w-3xl pb-10">
            {res.hits.length === 0 && !res.web?.results.length ? (
              <div className="py-10">
                <Empty>未找到与「{query.trim()}」相符的结果。</Empty>
                <ul className="mt-3 list-disc space-y-1.5 pl-5 text-base leading-relaxed text-muted">
                  <li>请检查输入字词有无错误，或去掉多余的条件</li>
                  <li>尝试更简短、更笼统的关键词</li>
                  <li>换个说法，或试试同义词</li>
                </ul>
              </div>
            ) : res.hits.length > 0 ? (
              /* 每条命中使用独立卡片，容器只负责以间隙分组 */
              <section className="w-full space-y-3" aria-label="内部搜索结果">
                <h2 className="text-xl font-bold">内部结果 <span className="text-sm font-normal text-muted">知识库</span></h2>
                <div className="flex flex-col gap-3">
                {res.hits.map((hit, i) => (
                  <ResultCard
                    key={`${hit.kind}-${hit.chunkId ?? hit.entityId ?? i}`}
                    hit={hit}
                  />
                ))}
                </div>
              </section>
            ) : null}
            <WebSearchResults web={res.web} />
          </div>
        )}
      </div>
    </section>
  )
}
