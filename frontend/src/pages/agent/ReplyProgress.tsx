import { memo, useEffect, useState, type ReactNode } from 'react'
import { ChevronDown, ChevronRight, LoaderCircle } from 'lucide-react'
import { sessionToolResult, type ChatToolActivity, type TraceSegment } from '../../api/client'
import type { ChatMsg } from '../../components/chatLive'
import ChatMarkdown from '../../components/ChatMarkdown'
import { describeTool } from './toolActivity'
import { actionLabel, type ActionGroup, type ActionStep } from './actionGroups'

type Props = { message: ChatMsg; activeTools?: ChatToolActivity[] }

function durationLabel(message: ChatMsg) {
  const measured = message.streaming ? message.progressMs : message.trace?.at(-1)?.progressMs ?? message.progressMs
  const elapsed = measured ?? message.estimatedMs
  if (elapsed == null || !Number.isFinite(elapsed) || elapsed < 0) return '处理过程'
  const seconds = Math.floor(elapsed / 1000)
  if (!seconds) return '用时不足 1 秒'
  const minutes = Math.floor(seconds / 60)
  return `用时${measured == null ? '约' : ''} ${minutes ? minutes + ' 分钟 ' : ''}${seconds % 60} 秒`
}

export default memo(function ReplyProgress({ message, activeTools }: Props) {
  const { streaming, trace, reasoning, content } = message
  // Some providers return only reasoning, which the server then promotes to the answer.
  const matchesAnswer = (text?: string | null) => !streaming && !!content && text?.trim() === content.trim()
  const segments = trace?.filter(step => step.type === 'reasoning' && step.text?.trim() && !matchesAnswer(step.text)) ?? []
  const legacy = !trace?.some(step => step.type === 'reasoning') && !matchesAnswer(reasoning) && reasoning?.trim()
  const hasSteps = !!(segments.length || legacy)
  if (!hasSteps) {
    return streaming && !content && !trace?.length ? <span className="sl-progress__waiting">正在准备回复…</span> : null
  }

  const working = !!streaming && (!content.trim() || !!activeTools?.length)
  const label = working ? activeTools?.length ? '正在使用工具' : '正在思考' : durationLabel(message)
  return <Disclosure key={working ? 'working' : 'answer'} initialOpen={working} label={label}>
    {legacy && <Reasoning text={legacy} live={streaming} />}
    {segments.map((step, index) => <Reasoning key={index} text={step.text ?? ''}
      live={streaming && !content && step === trace?.at(-1)} />)}
  </Disclosure>
})

type GroupProps = { sessionId: string | null; advanced: boolean }

export function ActionGroups({ groups, ...props }: GroupProps & { groups: ActionGroup[] }) {
  return <div className="sl-actions">{groups.map(group =>
    <ActionPhase key={group.steps[0].ordinal} group={group} {...props} />)}</div>
}

function ActionPhase({ group, ...props }: GroupProps & { group: ActionGroup }) {
  const [choice, setChoice] = useState<boolean>()
  const [now, setNow] = useState(() => Date.now())
  const running = group.status === 'running'
  const ticking = running && group.startedAtMs != null
  useEffect(() => {
    if (!ticking) return
    const timer = window.setInterval(() => setNow(Date.now()), 1000)
    return () => window.clearInterval(timer)
  }, [ticking])
  const open = choice ?? running
  const { Icon } = describeTool(group.steps[0].trace.name)
  return <div className="sl-actions__phase" data-state={group.status}>
    <button type="button" aria-expanded={open} onClick={() => setChoice(!open)}>
      {running
        ? <LoaderCircle size={16} className="motion-safe:animate-spin" aria-hidden="true" />
        : <Icon size={16} aria-hidden="true" />}
      <span>{actionLabel(group, ticking ? now : undefined)}</span>
      <ChevronDown size={14} aria-hidden="true" />
    </button>
    {open && <div className="sl-actions__steps">{group.steps.map(step =>
      <ToolStep key={step.ordinal} step={step} reply={group.reply} {...props} />)}</div>}
  </div>
}

const problemLabels = { failed: '失败', denied: '未获授权', uncertain: '结果待确认', cancelled: '已停止' }

function ToolStep({ step, reply, sessionId, advanced }: GroupProps & { step: ActionStep; reply: ChatMsg }) {
  const [open, setOpen] = useState(false)
  const { trace, ordinal, active, target, command } = step
  const { Icon, label } = describeTool(trace.name)
  const outcome = trace.outcome
  const problem = outcome && outcome !== 'done' ? problemLabels[outcome] : ''
  const text = active ? '正在' + label : problem ? label + ' · ' + problem : outcome === 'done' ? '已' + label : label
  const isCommand = trace.name === 'run_command' && !!command
  const expandable = advanced || isCommand
  const row = <><Icon size={15} aria-hidden="true" /><span>
    <span className="sl-actions__step-label">{text}</span>
    {target && (isCommand ? <code className="sl-actions__cmd">{target}</code> : <em>{target}</em>)}
  </span></>
  return <div className={'sl-progress__tool' + (active ? ' is-active' : '') + (problem ? ' is-problem' : '')}>
    {expandable ? <button type="button" aria-expanded={open} onClick={() => setOpen(!open)}>
      {row}<ChevronRight size={13} aria-hidden="true" />
    </button> : <div className="sl-actions__step">{row}</div>}
    {open && (advanced
      ? <ToolDetails step={trace} sessionId={sessionId} messageId={reply.id} index={ordinal}
          pending={!!reply.streaming} running={!!active} />
      : isCommand && <div className="sl-progress__detail">
          <div><span>执行命令</span></div>
          <pre className="scrollbar-slim">{command}</pre>
        </div>)}
  </div>
}

function Disclosure({ initialOpen, label, children }: { initialOpen: boolean; label: string; children: ReactNode }) {
  const [open, setOpen] = useState(initialOpen)
  return <div className="sl-progress">
    <button type="button" aria-expanded={open} onClick={() => setOpen(!open)}>
      {label}<ChevronDown size={14} aria-hidden="true" />
    </button>
    {open && <div className="sl-progress__steps">{children}</div>}
  </div>
}

function Reasoning({ text, live }: { text: string; live?: boolean }) {
  return <div className="sl-progress__text">{live ? <span className="sl-chat__stream">{text}</span> : <ChatMarkdown content={text} />}</div>
}

function formatPayload(value: string) {
  const first = value.trimStart()[0]
  // Keep long numeric IDs verbatim instead of rounding them through a JS number.
  if ((first !== '{' && first !== '[') || /\d{16}/.test(value)) return value
  try { return JSON.stringify(JSON.parse(value), null, 2) }
  catch { return value }
}

const ToolDetails = memo(function ToolDetails({ step, sessionId, messageId, index, pending, running }: {
  step: TraceSegment; sessionId: string | null; messageId?: number; index: number; pending: boolean; running: boolean
}) {
  const [saved, setSaved] = useState<string | null>()
  const fetchSaved = step.result == null && !!sessionId && messageId != null
  useEffect(() => {
    if (!fetchSaved) return
    const controller = new AbortController()
    const { signal } = controller
    sessionToolResult(sessionId, messageId, index, signal).then(({ result }) => {
      if (!signal.aborted) setSaved(result ?? null)
    }).catch(() => {
      if (!signal.aborted) setSaved('读取失败，请收起后重试。')
    })
    return () => controller.abort()
  }, [fetchSaved, sessionId, messageId, index])

  const result = step.result ?? saved
  const status = running ? '正在执行…' : pending ? '等待执行结果…'
    : fetchSaved && saved === undefined ? '正在读取…' : '没有保存执行结果'
  return <div className="sl-progress__detail">
    <div><span>调用参数</span><code>{step.name}</code></div>
    <pre className="scrollbar-slim">{step.args ? formatPayload(step.args) : '无参数'}</pre>
    <div><span>执行结果</span></div>
    <pre className="scrollbar-slim">{result == null ? status : formatPayload(result) || '无文本输出'}</pre>
  </div>
})
