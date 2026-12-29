/**
 * SystemObservatoryPanel：系统设置 · 观测台子页。
 *
 * 展示全部智能体的心跳节拍与跨成员后台执行批次，仅在面板处于激活状态时建立实时 SSE 连接，
 * 切换至其他设置分类时自动暂停连接并保留已加载快照与筛选状态。
 */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import {
  ApiError,
  agentExec,
  loginUrlOf,
  systemPulse,
  systemStream,
  type ExecKind,
  type ExecView,
  type PulseView,
} from '../../api/client'
import { AppIcon } from '../../components/AppIcon'
import { btnQuiet, miniBtn } from '../../components/buttonStyles'
import { LoadState } from '../../components/LoadState'
import { Badge } from '../../components/PageElements'
import { Panel } from '../../components/SettingsFields'
import { ResultDetail, StatusDot } from '../AgentBackground'
import { fmtDay, fmtDur, textPreview } from '../agent/backgroundModel'
import { useDashboardWindow } from '../dashboard/dashboardContext'

/** 心跳重连间隔（后端单条流有最长保持时长，断开属正常） */
const RECONNECT_MS = 1500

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

function fmtInterval(ms: number): string {
  if (!ms || ms <= 0) return '—'
  if (ms % 3_600_000 === 0) return `${ms / 3_600_000} 小时`
  if (ms % 60_000 === 0) return `${ms / 60_000} 分钟`
  if (ms % 1000 === 0) return `${ms / 1000} 秒`
  if (ms >= 1000) return `${(ms / 1000).toFixed(1)} 秒`
  return `${ms} ms`
}

const STATUS_LABELS: Record<string, string> = {
  done: '已完成',
  failed: '失败',
  interrupted: '已中断',
  running: '执行中',
}

const STATUS_TONES: Record<string, 'ok' | 'danger' | 'warn' | 'accent' | 'default'> = {
  done: 'ok',
  failed: 'danger',
  interrupted: 'warn',
  running: 'accent',
}

const TRIGGER_LABELS: Record<string, string> = {
  manual: '手动触发',
  chat: '对话委托',
}

const EXEC_KIND_LABELS: Record<ExecKind, string> = {
  heartbeat: '心跳主会话',
  plan: '常驻职责',
  agent: '子代理',
}

const RUN_FILTER_OPTIONS = [
  { key: 'all', label: '全部' },
  { key: 'running', label: '执行中' },
  { key: 'done', label: '已完成' },
  { key: 'failed', label: '失败' },
  { key: 'interrupted', label: '已中断' },
] as const

type RunFilter = (typeof RUN_FILTER_OPTIONS)[number]['key']

function isValidExecView(value: unknown): value is ExecView {
  return Boolean(
    value
    && typeof value === 'object'
    && !Array.isArray(value)
    && 'id' in value
    && Array.isArray((value as ExecView).trace)
    && Array.isArray((value as ExecView).edits),
  )
}

function RunStatus({ status }: { status: string }) {
  return (
    <Badge tone={STATUS_TONES[status] ?? 'default'}>
      <span className="sl-sys__status-badge">
        <StatusDot status={status} />
        {STATUS_LABELS[status] ?? status}
      </span>
    </Badge>
  )
}

export default function SystemObservatoryPanel({
  active,
  onNotice,
}: {
  active: boolean
  onNotice: (kind: 'success' | 'error', msg: string) => void
}) {
  const dashboard = useDashboardWindow()
  const [pulse, setPulse] = useState<PulseView | null>(null)
  const [loading, setLoading] = useState(true)
  const [refreshing, setRefreshing] = useState(false)
  const [loadError, setLoadError] = useState<string | null>(null)
  const [retry, setRetry] = useState(0)
  const [live, setLive] = useState(false)
  const [runFilter, setRunFilter] = useState<RunFilter>('all')
  const [detail, setDetail] = useState<ExecView | null>(null)
  const execReqRef = useRef(0)

  useEffect(() => {
    if (!active) return
    let alive = true
    systemPulse()
      .then((next) => {
        if (!alive) return
        setPulse(next)
        setLoadError(null)
      })
      .catch((e: unknown) => {
        if (!alive) return
        const loginUrl = loginUrlOf(e)
        if (loginUrl) {
          window.location.assign(loginUrl)
          return
        }
        setLoadError(errMsg(e))
      })
      .finally(() => {
        if (alive) setLoading(false)
      })
    return () => {
      alive = false
    }
  }, [active, retry])

  const refreshPulse = async () => {
    setRefreshing(true)
    try {
      const next = await systemPulse()
      setPulse(next)
      setLoadError(null)
    } catch (e: unknown) {
      const loginUrl = loginUrlOf(e)
      if (loginUrl) {
        window.location.assign(loginUrl)
        return
      }
      onNotice('error', errMsg(e))
    } finally {
      setLoading(false)
      setRefreshing(false)
    }
  }

  /* 观测台实时流：仅在当前面板激活时保持连接，循环重连（单条流有时长上限，断开属正常） */
  useEffect(() => {
    if (!active) return
    const ac = new AbortController()
    let stopped = false
    const pump = async () => {
      while (!stopped) {
        try {
          await systemStream((p) => {
            setLive(true)
            setPulse(p)
            setLoading(false)
            setLoadError(null)
          }, ac.signal)
        } catch {
          /* 断流 / 后端重启：落到下方重连 */
        }
        if (stopped) break
        setLive(false)
        await new Promise((r) => setTimeout(r, RECONNECT_MS))
      }
    }
    void pump()
    return () => {
      stopped = true
      ac.abort()
      setLive(false)
    }
  }, [active])

  const openExecDetail = useCallback((agentId: string, exec: ExecView) => {
    setDetail(exec)
    if (exec.context != null) return
    const reqId = ++execReqRef.current
    void agentExec(agentId, exec.id)
      .then((full) => {
        if (execReqRef.current !== reqId || !isValidExecView(full)) return
        setDetail((current) => (current?.id === exec.id ? full : current))
      })
      .catch(() => {
        /* 已展示快照中的基础字段，详情拉取失败时静默保持当前窗口 */
      })
  }, [])

  const closeExecDetail = useCallback(() => {
    execReqRef.current += 1
    setDetail(null)
  }, [])

  const heartbeats = useMemo(() => pulse?.heartbeats ?? [], [pulse])
  const runs = useMemo(() => pulse?.recentRuns ?? [], [pulse])
  const agentNameMap = useMemo(
    () => new Map(heartbeats.map((h) => [h.agentId, h.name])),
    [heartbeats],
  )
  const nameOf = (agentId: string) => agentNameMap.get(agentId) ?? agentId

  const enabledHeartbeats = heartbeats.filter((h) => h.enabled).length
  const runningHeartbeats = heartbeats.filter((h) => h.running).length
  const runningRuns = runs.filter(({ run }) => run.status === 'running').length
  const failedRuns = runs.filter(({ run }) => run.status === 'failed').length
  const interruptedRuns = runs.filter(({ run }) => run.status === 'interrupted').length
  const totalExecs = runs.reduce((acc, item) => acc + item.execs.length, 0)
  const totalEdits = runs.reduce(
    (acc, item) => acc + item.execs.reduce((sum, exec) => sum + exec.edits.length, 0),
    0,
  )
  const activeCount = runningHeartbeats + runningRuns

  const filteredRuns = useMemo(
    () => (runFilter === 'all' ? runs : runs.filter(({ run }) => run.status === runFilter)),
    [runs, runFilter],
  )

  const visibleFilterOptions = RUN_FILTER_OPTIONS.filter(
    (opt) => opt.key !== 'interrupted' || interruptedRuns > 0 || runFilter === 'interrupted',
  )

  const isLive = active && live

  return (
    <Panel
      title="观测台"
      meta={
        <div className="sl-sys__header-meta">
          <span
            className={`sl-sys__live-pill${isLive ? ' is-live' : pulse ? ' is-reconnecting' : ''}`}
            role="status"
          >
            <span className="sl-sys__live-dot" aria-hidden="true" />
            {isLive ? '实时更新' : pulse ? '正在重连' : '正在连接'}
          </span>
          <button
            type="button"
            className={miniBtn}
            disabled={refreshing}
            onClick={() => void refreshPulse()}
          >
            <AppIcon name="refresh" size={14} className={refreshing ? 'animate-spin' : undefined} />
            刷新
          </button>
        </div>
      }
    >
      <p className="text-sm leading-relaxed text-muted">
        全局监控所有智能体的心跳节拍与跨成员后台执行批次，点击任意执行条目可查看上下文、过程与写库明细。
      </p>

      <LoadState
        label="观测台"
        loading={loading}
        error={loadError}
        hasData={!!pulse}
        onRetry={() => {
          setLoading(true)
          setLoadError(null)
          setRetry((v) => v + 1)
        }}
      />

      {pulse && (
        <div className="sl-sys__stack">
          <div className="sl-sys__summary" aria-label="系统运行概览">
            <div className="sl-sys__metric">
              <span className="sl-sys__metric-label">启用心跳</span>
              <strong className="sl-sys__metric-value">{enabledHeartbeats}</strong>
              <span className="sl-sys__metric-hint">
                {runningHeartbeats > 0
                  ? `${runningHeartbeats} 个正在执行`
                  : enabledHeartbeats > 0
                    ? '全部待命'
                    : '未启用'}
              </span>
            </div>
            <div className="sl-sys__metric">
              <span className="sl-sys__metric-label">活跃任务</span>
              <strong className={`sl-sys__metric-value${activeCount > 0 ? ' is-accent' : ''}`}>
                {activeCount}
              </strong>
              <span className="sl-sys__metric-hint">
                {activeCount > 0 ? '后台运行中' : '当前空闲'}
              </span>
            </div>
            <div className="sl-sys__metric">
              <span className="sl-sys__metric-label">最近批次</span>
              <strong className="sl-sys__metric-value">{runs.length}</strong>
              <span className={`sl-sys__metric-hint${failedRuns > 0 ? ' is-danger' : ''}`}>
                {failedRuns > 0 ? `含 ${failedRuns} 批失败` : '状态正常'}
              </span>
            </div>
            <div className="sl-sys__metric">
              <span className="sl-sys__metric-label">执行产出</span>
              <strong className="sl-sys__metric-value">{totalExecs}</strong>
              <span className="sl-sys__metric-hint">
                {totalEdits > 0 ? `写库 ${totalEdits} 次` : '点击可查看详情'}
              </span>
            </div>
          </div>

          <section className="sl-sys__card" aria-labelledby="sys-heartbeat-heading">
            <header className="sl-sys__card-head">
              <div className="sl-sys__card-title">
                <h3 id="sys-heartbeat-heading">智能体心跳</h3>
                <span className="sl-sys__card-count">{heartbeats.length} 个成员</span>
              </div>
            </header>
            {heartbeats.length === 0 ? (
              <div className="sl-settings__empty">
                <AppIcon name="activity" size={24} />
                <p className="font-semibold text-fg">暂无已启用的心跳</p>
                <p>可在「智能体」成员详情的后台运行中开启并配置心跳节拍。</p>
                {dashboard && (
                  <button
                    type="button"
                    className={`${btnQuiet('ui-btn--sm')} mt-1`}
                    onClick={() => dashboard.openHref('#/multi-agent')}
                  >
                    前往智能体
                  </button>
                )}
              </div>
            ) : (
              <ul className="sl-sys__list" role="list">
                {heartbeats.map((h) => (
                  <li key={h.agentId} className="sl-sys__row">
                    <div className="sl-sys__row-main">
                      <div className="sl-sys__row-title">
                        <strong>{h.name}</strong>
                        <Badge tone={h.running ? 'accent' : h.enabled ? 'ok' : 'default'}>
                          <span className="sl-sys__status-badge">
                            <span
                              className={`sl-sys__dot${h.running ? ' is-running' : h.enabled ? ' is-ok' : ''}`}
                              aria-hidden="true"
                            />
                            {h.running ? '执行中' : h.enabled ? '待命' : '已停用'}
                          </span>
                        </Badge>
                      </div>
                      <p className="sl-sys__meta">
                        <code>{h.agentId}</code>
                        <span>节拍 {fmtInterval(h.tickMs)}</span>
                        <span>最近敲响 {fmtDay(h.lastBeatAt)}</span>
                      </p>
                    </div>
                    {dashboard && (
                      <div className="sl-sys__row-actions">
                        <button
                          type="button"
                          className={miniBtn}
                          onClick={() => dashboard.openHref(`#/multi-agent/${encodeURIComponent(h.agentId)}`)}
                        >
                          成员详情
                        </button>
                      </div>
                    )}
                  </li>
                ))}
              </ul>
            )}
          </section>

          <section className="sl-sys__card" aria-labelledby="sys-recent-heading">
            <header className="sl-sys__card-head">
              <div className="sl-sys__card-title">
                <h3 id="sys-recent-heading">最近事件</h3>
                <span className="sl-sys__card-count">
                  {filteredRuns.length}
                  {runFilter !== 'all' ? ` / ${runs.length}` : ''} 批
                </span>
              </div>
              {runs.length > 0 && (
                <div className="sl-sys__pills" role="group" aria-label="按执行状态筛选">
                  {visibleFilterOptions.map((opt) => (
                    <button
                      key={opt.key}
                      type="button"
                      className="sl-sys__pill sl-sys__pill--sm"
                      aria-pressed={runFilter === opt.key}
                      onClick={() => setRunFilter(opt.key)}
                    >
                      {opt.label}
                    </button>
                  ))}
                </div>
              )}
            </header>
            {runs.length === 0 ? (
              <div className="sl-settings__empty">
                <AppIcon name="clock" size={24} />
                <p className="font-semibold text-fg">暂无执行记录</p>
                <p>心跳触发或对话委托后台任务后，执行批次将实时显示在此处。</p>
              </div>
            ) : filteredRuns.length === 0 ? (
              <div className="sl-settings__empty">
                <AppIcon name="search" size={24} />
                <p className="font-semibold text-fg">当前状态下没有执行批次</p>
                <p>切换筛选条件以查看其他批次记录。</p>
                <button
                  type="button"
                  className={`${btnQuiet('ui-btn--sm')} mt-1`}
                  onClick={() => setRunFilter('all')}
                >
                  显示全部
                </button>
              </div>
            ) : (
              <ul className="sl-sys__list" role="list">
                {filteredRuns.map(({ run, execs }) => (
                  <li key={run.id} className="sl-sys__run">
                    <div className="sl-sys__run-head">
                      <div className="sl-sys__row-title">
                        <strong>{nameOf(run.agentId)}</strong>
                        <span className="sl-sys__beat">#{run.beat}</span>
                        <Badge>{TRIGGER_LABELS[run.trigger] ?? '心跳触发'}</Badge>
                      </div>
                      <RunStatus status={run.status} />
                    </div>
                    <p className="sl-sys__meta">
                      <span>{fmtDay(run.startedAt)}</span>
                      <span>耗时 {fmtDur(run.startedAt, run.finishedAt)}</span>
                      <span>{run.agentCount} 次执行</span>
                    </p>
                    {run.note && <p className="sl-sys__note">{run.note}</p>}

                    {execs.length === 0 ? (
                      <p className="sl-sys__meta">本批没有执行产出</p>
                    ) : (
                      <div className="sl-sys__execs">
                        {execs.map((r) => (
                          <button
                            key={r.id}
                            type="button"
                            onClick={() => openExecDetail(run.agentId, r)}
                            title={textPreview(r.error ?? r.output, 300) || '（无结论）'}
                            className="sl-sys__exec"
                          >
                            <StatusDot status={r.status} />
                            <span className="sl-sys__exec-title">{r.title ?? '（未知）'}</span>
                            <span className="sl-sys__exec-kind">{EXEC_KIND_LABELS[r.kind] ?? r.kind}</span>
                            <span className="sl-sys__exec-dur">{fmtDur(r.startedAt, r.finishedAt)}</span>
                            {r.edits.length > 0 && <Badge tone="warn">写库 {r.edits.length}</Badge>}
                            <AppIcon name="chevron-right" size={14} className="sl-sys__exec-chevron" />
                          </button>
                        ))}
                      </div>
                    )}
                  </li>
                ))}
              </ul>
            )}
          </section>
        </div>
      )}

      {detail && <ResultDetail detail={detail} onClose={closeExecDetail} />}
    </Panel>
  )
}
