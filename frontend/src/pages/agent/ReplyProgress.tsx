import { memo, useEffect, useState, type ReactNode } from 'react'
import { ChevronDown } from 'lucide-react'
import { sessionToolResult, type ChatToolActivity, type TraceSegment } from '../../api/client'
import type { ChatMsg } from '../../components/chatLive'
import ChatMarkdown from '../../components/ChatMarkdown'
import { ToolStep } from './ComposerActivity'

type Props = { sessionId: string | null; message: ChatMsg; activeTools?: ChatToolActivity[] }

function durationLabel(message: ChatMsg) {
  const measured = message.streaming ? message.progressMs : message.trace?.at(-1)?.progressMs ?? message.progressMs
  const elapsed = measured ?? message.estimatedMs
  if (elapsed == null || !Number.isFinite(elapsed) || elapsed < 0) return '处理过程'
  const seconds = Math.floor(elapsed / 1000)
  if (!seconds) return '用时不足 1 秒'
  const minutes = Math.floor(seconds / 60)
  return `用时${measured == null ? '约' : ''} ${minutes ? minutes + ' 分钟 ' : ''}${seconds % 60} 秒`
}

export default memo(function ReplyProgress({ sessionId, message, activeTools }: Props) {
  const { streaming, trace, reasoning, content } = message
  // Some providers return only reasoning, which the server then promotes to the answer.
  const matchesAnswer = (text?: string | null) => !streaming && !!content && text?.trim() === content.trim()
  // Keep the original tool ordinals for the detail endpoint even when speak has its own bubble.
  const tools = trace?.filter(step => step.type === 'tool') ?? []
  const ordinals = new Map(tools.map((step, index) => [step, index]))
  const segments = trace?.filter(step => step.type === 'tool' ? step.name !== 'speak' : step.text?.trim() && !matchesAnswer(step.text)) ?? []
  const activeByStep = new Map(activeTools?.map(tool => [
    tools.findLast(step => step.callId ? step.callId === tool.callId : step.name === tool.name), tool,
  ]))
  const legacy = !trace?.some(step => step.type === 'reasoning') && !matchesAnswer(reasoning) && reasoning?.trim()
  const hasSteps = !!(segments.length || legacy)
  if (!hasSteps) {
    return streaming && !content ? <span className="sl-progress__waiting">正在准备回复…</span> : null
  }

  const working = !!streaming && (!content.trim() || !!activeTools?.length)
  const label = working ? activeTools?.length ? '正在使用工具' : '正在思考' : durationLabel(message)
  return <Disclosure key={working ? 'working' : 'answer'} initialOpen={working} label={label}>
    {legacy && <Reasoning text={legacy} live={streaming} />}
    {segments.map((step, index) => {
      if (step.type === 'reasoning') return <Reasoning key={index} text={step.text ?? ''}
        live={streaming && !content && index === segments.length - 1} />
      const ordinal = ordinals.get(step)!
      const active = activeByStep.get(step)
      return <ToolStep key={`tool-${ordinal}`} name={step.name} active={active}>
        <ToolDetails step={step} sessionId={sessionId} messageId={message.id} index={ordinal}
          pending={!!streaming} running={!!active} />
      </ToolStep>
    })}
  </Disclosure>
})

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
