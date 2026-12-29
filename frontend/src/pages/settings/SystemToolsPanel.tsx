/**
 * SystemToolsPanel：系统设置 · 工具子页（只读工具词典）。
 *
 * 展示后端注册的全部系统工具的名称、说明、调用面、并发/写库/子代理属性以及参数结构，
 * 默认全部展开便于检索，并支持关键词与多维属性筛选。
 */

import { useEffect, useMemo, useRef, useState } from 'react'
import { ApiError, loginUrlOf, systemTools, type ToolInfoView } from '../../api/client'
import { AppIcon } from '../../components/AppIcon'
import { btnQuiet, miniBtn } from '../../components/buttonStyles'
import { LoadState } from '../../components/LoadState'
import { Badge } from '../../components/PageElements'
import { Panel } from '../../components/SettingsFields'

/** 工具面中文名：模型一次调用里能看见哪些工具，由它落在哪些面上决定 */
const TOOL_SURFACE_ORDER = ['CHAT', 'HEARTBEAT', 'THREAD', 'PEER', 'EXTRACT', 'COMMIT'] as const

const TOOL_SURFACE_LABELS: Record<string, string> = {
  CHAT: '对话',
  HEARTBEAT: '心跳主会话',
  THREAD: '子代理会话',
  PEER: '智能体成员',
  EXTRACT: '文档分析 · 抽取',
  COMMIT: '文档分析 · 入库',
}

function errMsg(e: unknown): string {
  if (e instanceof ApiError) {
    const raw = e.body?.trim()
    if (raw) {
      try {
        const j = JSON.parse(raw) as { message?: string; error?: string }
        if (j.message) return j.message
        if (j.error) return j.error
      } catch {
        /* 非 JSON：原样展示 */
      }
      return raw
    }
    return `请求失败（${e.status}）`
  }
  return e instanceof Error ? e.message : String(e)
}

export default function SystemToolsPanel() {
  const [tools, setTools] = useState<ToolInfoView[] | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)
  const [retry, setRetry] = useState(0)
  const [query, setQuery] = useState('')
  const [surface, setSurface] = useState<string | null>(null)
  const [onlyWrites, setOnlyWrites] = useState(false)
  const [onlyParallel, setOnlyParallel] = useState(false)
  const [onlyRestricted, setOnlyRestricted] = useState(false)
  const [copiedName, setCopiedName] = useState<string | null>(null)
  const copyTimerRef = useRef<number | null>(null)

  useEffect(() => {
    let alive = true
    systemTools()
      .then((list) => {
        if (!alive) return
        setTools(list)
        setError(null)
      })
      .catch((e: unknown) => {
        if (!alive) return
        const loginUrl = loginUrlOf(e)
        if (loginUrl) {
          window.location.assign(loginUrl)
          return
        }
        setError(errMsg(e))
      })
      .finally(() => {
        if (alive) setLoading(false)
      })
    return () => {
      alive = false
    }
  }, [retry])

  useEffect(() => () => {
    if (copyTimerRef.current != null) window.clearTimeout(copyTimerRef.current)
  }, [])

  const availableSurfaces = useMemo(() => {
    if (!tools) return []
    const present = new Set(tools.flatMap((t) => t.surfaces))
    const ordered: string[] = TOOL_SURFACE_ORDER.filter((s) => present.has(s))
    for (const s of [...present].sort()) {
      if (!ordered.includes(s)) ordered.push(s)
    }
    return ordered
  }, [tools])

  const hasWrites = Boolean(tools?.some((t) => t.writes))
  const hasParallel = Boolean(tools?.some((t) => t.parallelizable))
  const hasRestricted = Boolean(tools?.some((t) => !t.agentsMayCall))

  const needle = query.trim().toLocaleLowerCase()
  const hasFilter = Boolean(needle || surface || onlyWrites || onlyParallel || onlyRestricted)

  const visibleTools = useMemo(() => {
    if (!tools) return []
    return tools.filter((t) => {
      if (surface && !t.surfaces.includes(surface)) return false
      if (onlyWrites && !t.writes) return false
      if (onlyParallel && !t.parallelizable) return false
      if (onlyRestricted && t.agentsMayCall) return false
      if (!needle) return true
      const paramText = Object.entries(t.parameters.properties ?? {})
        .map(([k, v]) => `${k} ${v.type ?? ''} ${v.description ?? ''}`)
        .join(' ')
      const surfaceText = t.surfaces.map((s) => `${s} ${TOOL_SURFACE_LABELS[s] ?? ''}`).join(' ')
      return `${t.name} ${t.description ?? ''} ${surfaceText} ${paramText}`
        .toLocaleLowerCase()
        .includes(needle)
    })
  }, [tools, surface, onlyWrites, onlyParallel, onlyRestricted, needle])

  const writeCount = visibleTools.filter((t) => t.writes).length
  const parallelCount = visibleTools.filter((t) => t.parallelizable).length

  const resetFilters = () => {
    setQuery('')
    setSurface(null)
    setOnlyWrites(false)
    setOnlyParallel(false)
    setOnlyRestricted(false)
  }

  const copyToolName = (name: string) => {
    void navigator.clipboard?.writeText(name).catch(() => {})
    setCopiedName(name)
    if (copyTimerRef.current != null) window.clearTimeout(copyTimerRef.current)
    copyTimerRef.current = window.setTimeout(() => setCopiedName(null), 1400)
  }

  return (
    <Panel
      title="工具"
      meta={tools ? <Badge>{tools.length} 个工具</Badge> : undefined}
    >
      <p className="text-sm leading-relaxed text-muted">
        系统注册的全部只读工具词典，展示各工具的调用面、并发与写库属性以及参数定义。
      </p>

      <LoadState
        label="工具清单"
        loading={loading}
        error={error}
        hasData={tools !== null}
        onRetry={() => {
          setLoading(true)
          setError(null)
          setRetry((v) => v + 1)
        }}
      />

      {tools && (
        <div className="sl-sys__stack">
          {tools.length > 0 && (
            <div className="sl-sys__toolbar">
              <div className="sl-sys__search-row">
                <label className="sl-sys__search">
                  <AppIcon name="search" size={15} />
                  <input
                    type="search"
                    value={query}
                    placeholder="搜索工具名、说明或参数…"
                    aria-label="筛选工具"
                    onChange={(e) => setQuery(e.target.value)}
                  />
                  {query && (
                    <button type="button" aria-label="清空筛选" onClick={() => setQuery('')}>
                      <AppIcon name="close" size={13} />
                    </button>
                  )}
                </label>
                {hasFilter && (
                  <button type="button" className={miniBtn} onClick={resetFilters}>
                    重置筛选
                  </button>
                )}
              </div>

              {(availableSurfaces.length > 1 || hasWrites || hasParallel || hasRestricted) && (
                <div className="sl-sys__filter-bar">
                  {availableSurfaces.length > 1 && (
                    <div className="sl-sys__pills" role="group" aria-label="按调用面筛选">
                      <button
                        type="button"
                        className="sl-sys__pill"
                        aria-pressed={surface === null}
                        onClick={() => setSurface(null)}
                      >
                        全部调用面
                      </button>
                      {availableSurfaces.map((s) => (
                        <button
                          key={s}
                          type="button"
                          className="sl-sys__pill"
                          aria-pressed={surface === s}
                          onClick={() => setSurface((cur) => (cur === s ? null : s))}
                        >
                          {TOOL_SURFACE_LABELS[s] ?? s}
                        </button>
                      ))}
                    </div>
                  )}

                  {(hasWrites || hasParallel || hasRestricted) && (
                    <div className="sl-sys__pills" role="group" aria-label="按工具属性筛选">
                      {hasWrites && (
                        <button
                          type="button"
                          className="sl-sys__pill"
                          aria-pressed={onlyWrites}
                          onClick={() => setOnlyWrites((v) => !v)}
                        >
                          仅写库
                        </button>
                      )}
                      {hasParallel && (
                        <button
                          type="button"
                          className="sl-sys__pill"
                          aria-pressed={onlyParallel}
                          onClick={() => setOnlyParallel((v) => !v)}
                        >
                          可并行
                        </button>
                      )}
                      {hasRestricted && (
                        <button
                          type="button"
                          className="sl-sys__pill"
                          aria-pressed={onlyRestricted}
                          onClick={() => setOnlyRestricted((v) => !v)}
                        >
                          子代理不可调
                        </button>
                      )}
                    </div>
                  )}
                </div>
              )}
            </div>
          )}

          <section className="sl-sys__card" aria-labelledby="sys-tools-heading">
            <header className="sl-sys__card-head">
              <div className="sl-sys__card-title">
                <h3 id="sys-tools-heading">工具清单</h3>
                <span className="sl-sys__card-count">
                  {visibleTools.length}
                  {hasFilter ? ` / ${tools.length}` : ''} 个
                </span>
              </div>
              {visibleTools.length > 0 && (
                <span className="sl-sys__card-stats">
                  写库 {writeCount} · 可并行 {parallelCount}
                </span>
              )}
            </header>

            {visibleTools.length === 0 ? (
              <div className="sl-settings__empty">
                <AppIcon name="wrench" size={24} />
                <p className="font-semibold text-fg">
                  {hasFilter ? '没有匹配的工具' : '暂无可用工具'}
                </p>
                <p>
                  {hasFilter
                    ? '尝试更换关键词或放宽调用面与属性筛选条件。'
                    : '当前后端未注册任何系统工具。'}
                </p>
                {hasFilter && (
                  <button
                    type="button"
                    className={`${btnQuiet('ui-btn--sm')} mt-1`}
                    onClick={resetFilters}
                  >
                    清空筛选
                  </button>
                )}
              </div>
            ) : (
              <ul className="sl-sys__list" role="list">
                {visibleTools.map((t) => {
                  const required = t.parameters.required ?? []
                  const props = Object.entries(t.parameters.properties ?? {})
                  const copied = copiedName === t.name
                  return (
                    <li key={t.name} className="sl-sys__tool">
                      <div className="sl-sys__tool-head">
                        <div className="sl-sys__tool-ident">
                          <code className="sl-sys__tool-name">{t.name}</code>
                          <button
                            type="button"
                            className="sl-sys__copy-btn"
                            aria-label={`复制工具名 ${t.name}`}
                            title={copied ? '已复制' : '复制工具名'}
                            onClick={() => copyToolName(t.name)}
                          >
                            <AppIcon name={copied ? 'check' : 'restore'} size={13} />
                          </button>
                        </div>
                        <div className="sl-sys__badges">
                          {t.surfaces.map((s) => (
                            <Badge key={s}>{TOOL_SURFACE_LABELS[s] ?? s}</Badge>
                          ))}
                          {t.writes && <Badge tone="warn">写库</Badge>}
                          {t.parallelizable && <Badge tone="accent">可并行</Badge>}
                          {!t.agentsMayCall && <Badge tone="danger">子代理不可调</Badge>}
                        </div>
                      </div>

                      {t.description && <p className="sl-sys__tool-desc">{t.description}</p>}

                      {props.length > 0 ? (
                        <dl className="sl-sys__params" aria-label="参数">
                          {props.map(([name, p]) => (
                            <div key={name} className="sl-sys__param">
                              <dt className="sl-sys__param-head">
                                <code>{name}</code>
                                {required.includes(name) && (
                                  <span className="sl-sys__param-req">必填</span>
                                )}
                                {p.type && <span className="sl-sys__param-type">{p.type}</span>}
                              </dt>
                              <dd className="sl-sys__param-desc">{p.description || '—'}</dd>
                            </div>
                          ))}
                        </dl>
                      ) : (
                        <p className="sl-sys__no-params">无参数</p>
                      )}
                    </li>
                  )
                })}
              </ul>
            )}
          </section>
        </div>
      )}
    </Panel>
  )
}
