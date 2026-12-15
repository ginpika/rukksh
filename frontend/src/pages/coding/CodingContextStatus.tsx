import { useEffect, useId, useRef, useState } from 'react'
import type { ModelView, StatsMoney } from '../../api/client'
import { codingContext, codingError, compactCodingContext, type CodingContext } from '../../api/coding'
import { AppIcon } from '../../components/AppIcon'
import { Button } from '../../components/ui'
import './contextStatus.css'

function tokens(value: number) {
  if (value < 1000) return String(value)
  const scale = value < 1_000_000 ? 1000 : 1_000_000
  return Number((value / scale).toFixed(1)) + (scale === 1000 ? 'k' : 'M')
}
const number = (n: number) => n.toLocaleString('zh-CN')

function cost(row: { costs: StatsMoney[]; calls: number; unpricedCalls: number }, compact = false) {
  if (!row.costs.length) return row.calls ? '未计价' : '—'
  if (compact && row.costs.length > 1) return '多币种'
  const amount = row.costs.map(({ currency, amount }) => {
    const unit = currency === 'CNY' ? '¥' : currency === 'USD' ? '$' : currency + ' '
    const digits = compact ? 2 : 8
    if (amount > 0 && amount < 10 ** -digits) return '<' + unit + 10 ** -digits
    return unit + amount.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: digits })
  }).join(' · ')
  return amount + (row.unpricedCalls ? ' *' : '')
}

function Details({ view, expanded }: { view: CodingContext; expanded: boolean }) {
  const { totals, models } = view.usage
  const parts = [
    ['系统提示', view.systemTokens], ['对话与记忆', view.dialogueTokens],
    ['工具结果', view.resultTokens], ['工具定义', view.toolsKnown ? view.toolTokens : null],
  ] as const
  const windowSize = view.windowTokens
  return <>
    <div className="ctx-heading"><strong>上下文占用</strong><span>约 {number(view.usedTokens)} / {windowSize ? number(windowSize) : '未知'} Token</span></div>
    <div className="ctx-bar" aria-hidden="true">
      {parts.map(([label, value], i) => <i key={label} className={'ctx-part-' + i}
        style={{ width: (value || 0) / Math.max(1, windowSize, view.usedTokens) * 100 + '%' }} />)}
    </div>
    <dl className="ctx-parts">
      {parts.map(([label, value], i) => <div key={label}><dt><i className={'ctx-part-' + i} />{label}</dt><dd>{value == null ? '未知' : number(value)}</dd></div>)}
    </dl>
    {expanded && <p className="ctx-note">
      {view.model} · {view.messages} 条消息。按主任务最近保存的上下文估算{view.toolsKnown ? '。' : '，旧记录不含工具定义。'}
      {view.inputBudget > 0 && <>预留输出和安全空间后，输入预算为 {number(view.inputBudget)} Token。</>}
    </p>}
    <div className="ctx-heading ctx-total"><strong>会话累计</strong><span>{totals.calls} 次调用</span></div>
    <div className="ctx-metrics">
      <div>输入<b>{number(totals.promptTokens)}</b></div>
      <div>输出<b>{number(totals.completionTokens)}</b></div>
      <div>预估费用<b>{cost(totals)}</b></div>
    </div>
    {expanded && models.length > 0 && <div className="ctx-models">
      {models.map(row => <div key={row.key}>
        <span>{row.model || '未知模型'}</span><span>↑ {number(row.promptTokens)}　↓ {number(row.completionTokens)}</span><strong>{cost(row)}</strong>
      </div>)}
    </div>}
    {expanded && <p className="ctx-note">包含本会话各轮及子 Agent。按调用时生效的模型价格估算，币种分开统计。
      {totals.cachedTokens > 0 && <>输入中有 {number(totals.cachedTokens)} Token 命中缓存。</>}
      {totals.reasoningTokens > 0 && <>输出中含 {number(totals.reasoningTokens)} 思考 Token。</>}
    </p>}
    {(totals.estimatedCalls > 0 || totals.partialCalls > 0) && <p className="ctx-note">
      {totals.estimatedCalls > 0 && <>{totals.estimatedCalls} 次用量为估算。 </>}
      {totals.partialCalls > 0 && <>{totals.partialCalls} 次用量记录不完整。</>}
    </p>}
    {totals.unpricedCalls > 0 && <p className="ctx-note is-warn">{totals.costs.length
      ? `* ${totals.unpricedCalls} 次调用未计价，金额仅含可计价部分。`
      : '暂无可用费用，请在用量统计中核对模型价格和用量记录。'}</p>}
  </>
}

type Props = { runId: string; working: boolean; model?: ModelView; revision?: number; eventId?: number }

export default function CodingContextStatus({ runId, working, model, revision, eventId }: Props) {
  const [view, setView] = useState<CodingContext>()
  const [open, setOpen] = useState(false)
  const [error, setError] = useState('')
  const [confirm, setConfirm] = useState<number>()
  const [busy, setBusy] = useState(false)
  const [notice, setNotice] = useState('')
  const [refresh, setRefresh] = useState(0)
  const dialog = useRef<HTMLDialogElement>(null)
  const tooltip = useId()
  const title = useId()
  const sequence = useRef(0)

  useEffect(() => {
    if (!runId || busy) return
    const current = ++sequence.current
    const controller = new AbortController()
    const load = async () => {
      try {
        const result = await codingContext(runId, controller.signal)
        if (current !== sequence.current || controller.signal.aborted) return
        if (result?.runId !== runId || !result.usage?.totals) throw new Error('暂时无法读取上下文')
        setView(result)
        setError('')
      } catch (err) {
        if (current === sequence.current && !controller.signal.aborted) setError(codingError(err))
      }
    }
    const timer = window.setTimeout(load, working ? 250 : 0)
    return () => { controller.abort(); window.clearTimeout(timer) }
  }, [runId, revision, eventId, working, refresh, open, busy])

  useEffect(() => {
    const el = dialog.current
    if (!open || !el) return
    el.showModal()
    return () => el.close()
  }, [open])

  const close = () => {
    if (busy) return
    setOpen(false)
    setConfirm(undefined)
    setNotice('')
  }
  const compact = async () => {
    if (!view || busy || confirm !== view.revision) return
    sequence.current++
    setBusy(true)
    try {
      const result = await compactCodingContext(runId, confirm)
      setView(result)
      setNotice('已压缩，预计释放 ' + number(Math.max(0, view.usedTokens - result.usedTokens)) + ' Token。')
    } catch (err) { setNotice(codingError(err)) }
    finally { setBusy(false); setConfirm(undefined) }
  }

  const totals = view?.usage.totals
  const ratio = view?.windowTokens ? view.usedTokens / view.windowTokens : 0
  const percent = !view && runId ? '—' : view && !view.windowTokens ? '—' : Math.round(ratio * 100) + '%'
  const input = totals ? tokens(totals.promptTokens) : runId ? '—' : '0'
  const output = totals ? tokens(totals.completionTokens) : runId ? '—' : '0'
  const fee = totals ? cost(totals, true) : '—'
  const empty = !runId ? <p>新会话尚无用量。{model?.contextWindow ? <>模型窗口为 {number(model.contextWindow)} Token。</> : null} 首次发送后可查看明细。</p>
    : <p>{error || '正在读取上下文…'}</p>
  const canCompact = !!view && !working && !error && !view.readOnlyReason && view.reclaimableTokens > 0
  const confirming = canCompact && confirm === view?.revision

  return <div className="coding-context">
    <button type="button" className={'ctx-trigger' + (ratio >= .8 ? ' is-high' : '')}
      aria-label={`管理上下文，已用 ${percent}，累计输入 ${input}，输出 ${output}，预估费用 ${fee}`}
      aria-describedby={!open ? tooltip : undefined} aria-haspopup="dialog" aria-expanded={open} onClick={() => setOpen(true)}>
      <span><svg viewBox="0 0 20 20" width="15" height="15" fill="none" stroke="currentColor" strokeWidth="3" aria-hidden="true">
        <circle cx="10" cy="10" r="8" opacity=".23" />
        <circle cx="10" cy="10" r="8" pathLength="100" strokeDasharray={Math.min(100, ratio * 100) + ' 100'} transform="rotate(-90 10 10)" />
      </svg>{percent}</span>
      <span><AppIcon name="arrow-up" size={13} />{input}</span>
      <span><AppIcon name="arrow-down" size={13} />{output}</span>
      <span>{fee}</span>
    </button>
    {!open && <div className="ctx-tip" role="tooltip" id={tooltip}>
      {view ? <Details view={view} expanded={false} /> : empty}
      {view && <p className="ctx-note">点击管理上下文与查看费用明细</p>}
    </div>}
    {open && <dialog ref={dialog} className="coding-run-settings ctx-dialog scrollbar-slim" aria-labelledby={title}
      onCancel={event => { event.preventDefault(); close() }}
      onClick={event => {
        if (event.target !== event.currentTarget) return
        const rect = event.currentTarget.getBoundingClientRect()
        if (event.clientX < rect.left || event.clientX > rect.right || event.clientY < rect.top || event.clientY > rect.bottom) close()
      }}>
      <header><h2 id={title}>上下文管理</h2><button type="button" aria-label="关闭上下文管理" disabled={busy} onClick={close}><AppIcon name="close" /></button></header>
      <div className="ctx-body">
        {view ? <Details view={view} expanded /> : empty}
        {error && view && <p role="alert" className="ctx-note is-warn">刷新失败，显示上次数据。{error}</p>}
        {notice && <p className="ctx-notice" role="status">{notice}</p>}
        {view && <div className="ctx-manage">
          <strong>压缩早期上下文</strong>
          <p className="ctx-note">{canCompact ? <>预计释放 {number(view.reclaimableTokens)} Token。本地生成摘要，保留初始目标和最近消息，不删除聊天记录，也不增加模型费用。</>
            : working ? '任务运行中，结束后可压缩。' : view.readOnlyReason || '暂无可压缩内容。'}</p>
          {confirming && <p className="ctx-note is-warn">早期细节可能丢失，后续对话将使用摘要。确认压缩吗？</p>}
        </div>}
      </div>
      {runId && <footer>
        <Button variant="quiet" disabled={busy} onClick={() => {
          if (confirming) setConfirm(undefined)
          else { setNotice(''); setRefresh(value => value + 1) }
        }}>{confirming ? '取消' : '刷新'}</Button>
        <Button variant="primary" disabled={busy || !canCompact} onClick={() => {
          if (confirming) void compact()
          else { setNotice(''); setConfirm(view?.revision) }
        }}>{busy ? '压缩中…' : confirming ? '确认压缩' : '压缩上下文'}</Button>
      </footer>}
    </dialog>}
  </div>
}
