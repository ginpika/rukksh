import { useEffect, useId, useMemo, useState } from 'react'
import { sessionContextUsage, type ChatContextUsage, type ModelView } from '../../api/client'
import type { ChatMsg } from '../../components/chatLive'
import './composerContext.css'

type Props = {
  sessionId: string | null
  model?: ModelView
  history: ChatMsg[]
  busy: boolean
  paused: boolean
  draft: string
  hasFiles: boolean
}

// Match the server's text heuristic without uploading the draft.
function estimateText(text: string) {
  const wide = text.match(/[\u3000-\u9fff\uac00-\ud7af\uf900-\ufaff\uff00-\uffef]/g)?.length ?? 0
  return wide + Math.ceil((text.length - wide) / 3.8)
}

const fmt = (n: number) => n.toLocaleString('zh-CN')

export default function ComposerContext({ sessionId, model, history, busy, paused, draft, hasFiles }: Props) {
  const id = useId()
  const [open, setOpen] = useState(false)
  const [preview, setPreview] = useState<ChatContextUsage | null>()
  const lastId = history.at(-1)?.id
  useEffect(() => {
    if (!open) return
    const close = (event: KeyboardEvent) => { if (event.key === 'Escape') setOpen(false) }
    document.addEventListener('keydown', close)
    return () => document.removeEventListener('keydown', close)
  }, [open])
  useEffect(() => {
    if (!sessionId || paused || busy) return
    const controller = new AbortController()
    const { signal } = controller
    // A completed stream is followed by a history backfill. Coalesce the two updates.
    let timer: number
    const refresh = async () => {
      try {
        const data = await sessionContextUsage(sessionId, model?.id, signal)
        if (signal.aborted) return
        setPreview(data?.windowTokens > 0 ? data : null)
        if (data?.compacting) timer = window.setTimeout(refresh, 2000)
      } catch {
        if (!signal.aborted) setPreview(null)
      }
    }
    timer = window.setTimeout(refresh, 150)
    return () => { window.clearTimeout(timer); controller.abort() }
  }, [sessionId, model?.id, paused, busy, lastId, history.length])

  const dialogue = useMemo(() => preview?.dialogueTokens ??
    history.reduce((sum, message) => sum + estimateText(message.content), 0), [history, preview])
  const draftTokens = useMemo(() => estimateText(draft.trim()), [draft])
  const parts = [
    ['对话历史', dialogue, 'var(--sl-accent)'],
    ['系统提示', preview?.systemTokens, '#638df3'],
    ['工具定义', preview?.toolTokens, '#a17ced'],
    ['记忆与任务资料', preview?.contextTokens, '#25b6ba'],
    ['请求开销与校准', preview?.overheadTokens, '#99a3af'],
    ['当前草稿', draftTokens, '#e7a347'],
  ] as const
  const used = parts.reduce((sum, [, count]) => sum + (count ?? 0), 0)
  const capacity = preview?.windowTokens || model?.contextWindow || 262144
  const reserved = preview ? preview.reservedOutputTokens + preview.safetyTokens : 0
  const remaining = Math.max(0, capacity - used - reserved)
  const ratio = used / capacity
  const percent = ratio > 0 && ratio < .001 ? '<0.1%' : fmt(Math.round(ratio * 1000) / 10) + '%'
  const note = busy ? '生成中，显示本轮开始前的估算。'
    : !sessionId ? '首次发送前仅估算草稿文本。'
    : preview === null ? '预览不可用，仅估算可见对话和草稿。'
    : !preview ? '正在读取上下文…' : ''

  return <div className="sl-context"
    onPointerEnter={e => { if (e.pointerType === 'mouse') setOpen(true) }}
    onPointerLeave={e => { if (e.pointerType === 'mouse') setOpen(false) }}>
    <button type="button" className={'sl-context__ring' + (ratio >= .95 ? ' is-full' : ratio >= .8 ? ' is-high' : '')}
      aria-label={`上下文占用 ${percent}`} aria-describedby={open ? id : undefined}
      onFocus={e => { if (e.currentTarget.matches(':focus-visible')) setOpen(true) }}
      onBlur={() => setOpen(false)} onClick={e => { e.currentTarget.focus({ preventScroll: true }); setOpen(true) }}>
      <svg width="17" height="17" viewBox="0 0 20 20" fill="none" strokeWidth="3" aria-hidden="true">
        <circle cx="10" cy="10" r="8" stroke="var(--sl-muted)" opacity=".36" />
        <circle cx="10" cy="10" r="8" stroke="currentColor" pathLength="100" transform="rotate(-90 10 10)"
          strokeDasharray={Math.min(100, ratio * 100) + ' 100'} />
      </svg>
    </button>
    {open && <div className="sl-context__tip" role="tooltip" id={id}>
      <div className="sl-context__card scrollbar-slim">
        <div className="sl-context__head"><strong>上下文占用</strong><b>{percent}</b></div>
        <div>约 {fmt(used)} / {fmt(capacity)} Token</div>
        <div className="sl-context__bar" aria-hidden="true">
          {parts.map(([name, count, color]) => <i key={name} style={{ background: color, flexGrow: count ?? 0 }} />)}
          <i style={{ flexGrow: Math.max(0, capacity - used) }} />
        </div>
        <dl>
          {parts.map(([name, count, color]) => count ? <div key={name}>
            <dt><i style={{ background: color }} />{name}</dt><dd>{fmt(count)}</dd>
          </div> : null)}
        </dl>
        {preview && <dl className="sl-context__budget">
          <div><dt>输出预留</dt><dd>{fmt(preview.reservedOutputTokens)}</dd></div>
          <div><dt>安全余量</dt><dd>{fmt(preview.safetyTokens)}</dd></div>
          <div><dt>可用输入</dt><dd>{fmt(remaining)}</dd></div>
        </dl>}
        {preview && <dl className="sl-context__budget">
          {!!preview.lastInputTokens && <div><dt>上轮末次实际输入</dt><dd>{fmt(preview.lastInputTokens)}</dd></div>}
          {preview.retainedTurns != null && <div><dt>回放原文</dt><dd>{fmt(preview.retainedTurns)} 轮</dd></div>}
          {(preview.compacting || !!preview.compactedMessages) && <div><dt>早期摘要</dt>
            <dd>{preview.compacting ? '正在压缩…' : '已覆盖 ' + fmt(preview.compactedMessages ?? 0) + ' 条消息'}</dd></div>}
        </dl>}
        {(note || hasFiles || (!preview && !model?.contextWindow)) && <p>{note}{hasFiles && '待发送附件未计入。'}
          {!preview && !model?.contextWindow && '按默认窗口估算。'}</p>}
      </div>
    </div>}
  </div>
}
