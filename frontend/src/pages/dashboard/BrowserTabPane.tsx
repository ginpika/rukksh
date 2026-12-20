import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ClipboardEvent,
  type FormEvent,
  type KeyboardEvent,
  type MouseEvent,
} from 'react'
import { Volume2, VolumeX } from 'lucide-react'
import { createSession, loginUrlOf } from '../../api/client'
import { isDesktopShell, openExternalUrl } from '../../api/desktop'
import { normalizeBrowserUrl, readableUrl } from '../../api/readableUrl'
import {
  captureBrowser,
  interactLiveBrowser,
  openLiveBrowser,
  saveSnapshot,
  updateBrowserSharing,
  webError,
  type BrowserInput,
  type WebSnapshot,
} from '../../api/webSnapshots'
import { AppIcon } from '../../components/AppIcon'
import ChatMarkdown from '../../components/ChatMarkdown'
import Toast from '../../components/Toast'
import {
  muteLiveBrowser,
  removeLiveBrowser,
  upsertLiveBrowserView,
  useLiveBrowser,
  useLiveBrowsers,
  type LiveBrowserSession,
} from '../../components/browserLive'
import { bindBrowserWheel } from '../../components/browserWheel'
import { bindBrowserFrames } from '../../components/browserFrames'
import { BrowserAudio } from '../../components/browserAudio'
import { getActiveChatSession, startChat, stopChat, useLiveChat } from '../../components/chatLive'
import { useDashboardTabTitle, useDashboardWindow } from './dashboardContext'
import { DASHBOARD_TOOLS } from './dashboardTabs'
import './browserTabPane.css'

const LAST_SESSION_KEY = 'rukksh.agent.lastSession'
const VIEWPORT_W = 1280
const VIEWPORT_H = 800

function viewportPoint(image: HTMLImageElement, event: { clientX: number; clientY: number }) {
  const rect = image.getBoundingClientRect()
  if (!rect.width || !rect.height) return null
  return {
    x: Math.max(0, Math.min(VIEWPORT_W - 1, Math.round((event.clientX - rect.left) * VIEWPORT_W / rect.width))),
    y: Math.max(0, Math.min(VIEWPORT_H - 1, Math.round((event.clientY - rect.top) * VIEWPORT_H / rect.height))),
  }
}

const QUICK_SITES = [
  { label: 'Wikipedia', url: 'https://zh.wikipedia.org/', desc: '中文维基百科' },
  { label: 'GitHub', url: 'https://github.com/', desc: '开源项目与代码' },
  { label: 'MDN Docs', url: 'https://developer.mozilla.org/zh-CN/', desc: 'Web 开发文档' },
  { label: 'Hacker News', url: 'https://news.ycombinator.com/', desc: '科技与工程讨论' },
]

const QUICK_PROMPTS = [
  { label: '总结当前页面', prompt: '请阅读当前随行网页，并用要点总结核心内容。' },
  { label: '提取关键信息', prompt: '请提取当前随行网页中最关键的数据、结论和重要链接。' },
  { label: '检查可操作项', prompt: '请查看当前随行网页上有哪些主要导航或可操作元素，并告诉我下一步建议。' },
]

const QUICK_DASHBOARD_PATHS = ['/workspace', '/memory', '/knowledge', '/snapshots', '/settings']

const SPECIAL_KEYS = new Set([
  'Enter', 'Tab', 'Escape', 'ArrowDown', 'ArrowUp', 'ArrowLeft', 'ArrowRight', 'Backspace', 'Delete',
])

function isDraftBrowserId(browserId: string): boolean {
  return browserId === 'new' || browserId.startsWith('new-')
}

function hostOf(url?: string | null): string {
  if (!url) return ''
  try {
    return new URL(url).hostname.replace(/^www\./, '')
  } catch {
    return url
  }
}

function resolveChatSessionId(preferred?: string | null): string | null {
  if (preferred) return preferred
  const active = getActiveChatSession()
  if (active) return active
  try {
    return localStorage.getItem(LAST_SESSION_KEY)
  } catch {
    return null
  }
}

function formatTime(ts: number): string {
  try {
    return new Date(ts).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' })
  } catch {
    return ''
  }
}

function AccessNotice() {
  const [dismissed, setDismissed] = useState(false)
  return dismissed ? null : (
    <Toast kind="error" message="目标网站要求人机验证或限制了访问。可点击地址栏右侧的「在外部浏览器打开」。"
      onClose={() => setDismissed(true)} />
  )
}

type Props = {
  browserId: string
  onBoundBrowser: (draftBrowserId: string, realBrowserId: string, title: string) => void
}

export default function BrowserTabPane({ browserId, onBoundBrowser }: Props) {
  const isDraft = isDraftBrowserId(browserId)
  const live = useLiveBrowser(isDraft ? null : browserId)
  const allLive = useLiveBrowsers()
  const dashWin = useDashboardWindow()

  const [urlInput, setUrlInput] = useState(() => (live?.url ? readableUrl(live.url) : ''))
  const [urlEditing, setUrlEditing] = useState(false)
  const [draftShared, setDraftShared] = useState(true)
  const [busy, setBusy] = useState<string>('')
  const [error, setError] = useState<string | null>(null)
  const [savedSnapshot, setSavedSnapshot] = useState<WebSnapshot | null>(null)
  const [logOpen, setLogOpen] = useState(false)
  const [userClickMark, setUserClickMark] = useState<{ x: number; y: number; seq: number } | null>(null)

  // Inline AI Co-Browse dock state
  const [copilotInput, setCopilotInput] = useState('')
  const [copilotSessionId, setCopilotSessionId] = useState<string | null>(() =>
    resolveChatSessionId(live?.chatSessionId),
  )
  const [replyOpen, setReplyOpen] = useState(false)
  const [sendingCopilot, setSendingCopilot] = useState(false)

  const effectiveCopilotSessionId = copilotSessionId ?? live?.chatSessionId ?? null
  const liveChat = useLiveChat(effectiveCopilotSessionId)
  const urlInputRef = useRef<HTMLInputElement>(null)
  const stageRef = useRef<HTMLDivElement>(null)
  const imageRef = useRef<HTMLImageElement>(null)
  const canvasRef = useRef<HTMLCanvasElement>(null)
  const streaming = useRef(false)
  const inputTail = useRef(Promise.resolve())
  const inputGeneration = useRef(0)
  const workingRef = useRef(false)
  const typeBufferRef = useRef('')
  const typeTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null)

  const displayTitle = isDraft
    ? '新标签页'
    : (live?.title?.trim() || hostOf(live?.url) || '网页')
  useDashboardTabTitle(displayTitle)

  // Keep address bar synced with live URL unless user is actively typing in it.
  const syncedUrl = live?.url ? readableUrl(live.url) : ''
  const shownUrl = urlEditing ? urlInput : (syncedUrl || urlInput)
  const savedNotice = useMemo(() => savedSnapshot && (
    <>已保存为本地网页快照「{savedSnapshot.title}」{' '}
      <a className="text-accent underline" href={`#/snapshots/${savedSnapshot.id}`}>查看快照 →</a>
    </>
  ), [savedSnapshot])

  // Auto-focus URL bar on a fresh new tab.
  useEffect(() => {
    if (!isDraft) return
    const timer = window.setTimeout(() => {
      urlInputRef.current?.focus({ preventScroll: true })
    }, 40)
    return () => window.clearTimeout(timer)
  }, [isDraft, browserId])

  // Clear transient user click feedback ring after animation.
  useEffect(() => {
    if (!userClickMark) return
    const timer = window.setTimeout(() => setUserClickMark(null), 650)
    return () => window.clearTimeout(timer)
  }, [userClickMark])

  // Clear pending typing debounce timer on unmount.
  useEffect(() => () => {
    inputGeneration.current++
    if (typeTimerRef.current) clearTimeout(typeTimerRef.current)
  }, [])

  // Dismiss action-log popover on Escape or outside click without closing InternalWindow.
  useEffect(() => {
    if (!logOpen) return
    const onKeyDown = (e: globalThis.KeyboardEvent) => {
      if (e.key !== 'Escape') return
      e.preventDefault()
      e.stopPropagation()
      setLogOpen(false)
    }
    const onPointerDown = (e: PointerEvent) => {
      const target = e.target instanceof Element ? e.target : null
      if (target?.closest('.cb-log-popover, [aria-label="动作记录"]')) return
      setLogOpen(false)
    }
    window.addEventListener('keydown', onKeyDown, true)
    document.addEventListener('pointerdown', onPointerDown)
    return () => {
      window.removeEventListener('keydown', onKeyDown, true)
      document.removeEventListener('pointerdown', onPointerDown)
    }
  }, [logOpen])

  const handleFailure = useCallback((err: unknown) => {
    const login = loginUrlOf(err)
    if (login) {
      window.location.assign(login)
      return
    }
    setError(webError(err))
  }, [])

  const navigateTo = useCallback(async (rawUrl: string) => {
    if (workingRef.current) return
    let normalized: string
    try {
      normalized = normalizeBrowserUrl(rawUrl)
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err))
      return
    }
    workingRef.current = true
    setBusy('正在加载网页…')
    setError(null)
    setSavedSnapshot(null)
    try {
      await inputTail.current
      const chatId = resolveChatSessionId(live?.chatSessionId)
      const view = await openLiveBrowser({
        browserId: isDraft || !live ? null : live.browserId,
        url: normalized,
        chatSessionId: chatId,
        shared: live ? live.shared : draftShared,
      })
      upsertLiveBrowserView(view)
      setUrlEditing(false)
      setUrlInput(readableUrl(view.url))
      if (isDraft || view.browserId !== browserId) {
        onBoundBrowser(browserId, view.browserId, view.title?.trim() || hostOf(view.url) || '网页')
      }
    } catch (err) {
      handleFailure(err)
    } finally {
      workingRef.current = false
      setBusy('')
    }
  }, [browserId, draftShared, handleFailure, isDraft, live, onBoundBrowser])

  const liveBrowserId = live?.browserId ?? null
  const [audioBlocked, setAudioBlocked] = useState(false)
  const [audio] = useState(() => new BrowserAudio(setAudioBlocked))
  const soundOff = live?.muted || audioBlocked
  useEffect(() => { audio.setMuted(!!live?.muted) }, [audio, live?.muted])
  useEffect(() => () => audio.close(), [audio])
  const sendInteract = useCallback((command: BrowserInput, label = '') => {
    if (!liveBrowserId || workingRef.current) return Promise.resolve()
    const generation = inputGeneration.current
    // Keep key and pointer order even when a preceding request is still in flight.
    inputTail.current = inputTail.current.then(async () => {
      if (generation !== inputGeneration.current) return
      if (command.action === 'move' && !streaming.current) return
      const showBusy = label && (!streaming.current || ['back', 'forward', 'reload'].includes(command.action))
      if (showBusy) setBusy(label)
      if (command.action !== 'move') setError(null)
      try {
        const result = await interactLiveBrowser(liveBrowserId, command, streaming.current)
        if (result) {
          upsertLiveBrowserView(result)
        } else if (command.action === 'close') {
          removeLiveBrowser(liveBrowserId)
        }
      } catch (err) {
        if (command.action !== 'move') handleFailure(err)
      } finally {
        if (showBusy) setBusy('')
      }
    })
    return inputTail.current
  }, [handleFailure, liveBrowserId])

  const hasImage = !!live?.screenshot
  useEffect(() => {
    const image = imageRef.current, canvas = canvasRef.current
    if (!liveBrowserId || !image || !canvas) return
    const stop = bindBrowserFrames(liveBrowserId, canvas, audio, active => { streaming.current = active })
    const unbind = bindBrowserWheel(image, movement => sendInteract({ action: 'scroll', ...movement }), 0)
    let latest: globalThis.MouseEvent | null = null
    let timer = 0, pending = false
    const move = async () => {
      timer = 0
      if (!latest || !streaming.current) return
      const point = viewportPoint(image, latest)
      latest = null
      if (!point) return
      pending = true
      await sendInteract({ action: 'move', ...point })
      pending = false
      if (latest) timer = requestAnimationFrame(move)
    }
    const hover = (event: globalThis.MouseEvent) => {
      if (!streaming.current) return
      latest = event
      if (!pending && !timer) timer = requestAnimationFrame(move)
    }
    image.addEventListener('mousemove', hover)
    return () => {
      latest = null
      cancelAnimationFrame(timer)
      image.removeEventListener('mousemove', hover)
      unbind()
      stop?.()
    }
  }, [audio, liveBrowserId, hasImage, sendInteract])

  const handleToggleSharing = useCallback(async () => {
    if (!live) {
      setDraftShared(prev => !prev)
      return
    }
    if (live.ownerKind === 'agent' || workingRef.current) return
    workingRef.current = true
    setError(null)
    try {
      const nextShared = !live.shared
      const updated = await updateBrowserSharing(
        live.browserId,
        nextShared,
        resolveChatSessionId(live.chatSessionId),
      )
      upsertLiveBrowserView(updated)
    } catch (err) {
      handleFailure(err)
    } finally {
      workingRef.current = false
    }
  }, [handleFailure, live])

  const handleSaveSnapshot = useCallback(async () => {
    if (!live || workingRef.current) return
    workingRef.current = true
    setBusy('正在提取并保存快照…')
    setError(null)
    try {
      const captured = await captureBrowser(live.browserId)
      const saved = await saveSnapshot({
        captureId: captured.captureId,
        title: captured.title || live.title || hostOf(live.url) || '网页快照',
        summary: '',
        rationale: '用户通过内置随行浏览器保存网页正文快照。',
        claims: [],
        model: '',
      })
      setSavedSnapshot(saved)
    } catch (err) {
      handleFailure(err)
    } finally {
      workingRef.current = false
      setBusy('')
    }
  }, [handleFailure, live])

  const handleCanvasClick = useCallback((event: MouseEvent<HTMLImageElement>) => {
    if (!live || !imageRef.current) return
    stageRef.current?.focus({ preventScroll: true })
    const point = viewportPoint(imageRef.current, event)
    if (!point) return
    const { x, y } = point
    setUserClickMark({ x, y, seq: Date.now() })
    const isDouble = event.detail >= 2
    void sendInteract(
      isDouble ? { action: 'double_click', x, y } : { action: 'click', x, y },
      isDouble ? '正在双击…' : '正在点击…',
    )
  }, [live, sendInteract])

  const flushTypeBuffer = useCallback(() => {
    typeTimerRef.current = null
    const text = typeBufferRef.current
    typeBufferRef.current = ''
    if (!text) return
    void sendInteract({ action: 'type', text }, '正在输入…')
  }, [sendInteract])

  const handleCanvasKeyDown = useCallback((event: KeyboardEvent<HTMLDivElement>) => {
    if (!live) return
    if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 'a') {
      event.preventDefault()
      void sendInteract({ action: 'press', text: 'ControlOrMeta+A' })
      return
    }
    if (event.metaKey || event.ctrlKey || event.altKey) return
    if (SPECIAL_KEYS.has(event.key)) {
      event.preventDefault()
      if (typeBufferRef.current) {
        if (typeTimerRef.current) clearTimeout(typeTimerRef.current)
        flushTypeBuffer()
      }
      void sendInteract({ action: 'press', text: event.key })
      return
    }
    if (event.key.length === 1) {
      event.preventDefault()
      typeBufferRef.current += event.key
      if (typeTimerRef.current) clearTimeout(typeTimerRef.current)
      typeTimerRef.current = setTimeout(flushTypeBuffer, 24)
    }
  }, [flushTypeBuffer, live, sendInteract])

  const handleCanvasPaste = useCallback((event: ClipboardEvent<HTMLDivElement>) => {
    if (!live) return
    const text = event.clipboardData.getData('text')
    if (!text) return
    event.preventDefault()
    void sendInteract({ action: 'type', text: text.slice(0, 4000) }, '正在输入…')
  }, [live, sendInteract])

  const handleSendCopilot = useCallback(async (promptOverride?: string) => {
    if (!live || sendingCopilot) return
    const text = (promptOverride ?? copilotInput).trim()
    if (!text) return
    setSendingCopilot(true)
    setError(null)
    try {
      let sid: string | null = resolveChatSessionId(copilotSessionId ?? live.chatSessionId)
      if (!sid) {
        const created = await createSession(null, false)
        sid = created.id
        try { localStorage.setItem(LAST_SESSION_KEY, sid) } catch { /* ignore */ }
      }
      const targetSid = sid
      // Ensure the webpage is shared with the Agent before sending the instruction.
      if (live.ownerKind === 'user' && (!live.shared || (live.chatSessionId && live.chatSessionId !== targetSid))) {
        const updated = await updateBrowserSharing(live.browserId, true, null)
        upsertLiveBrowserView(updated)
      }
      setCopilotSessionId(targetSid)
      setReplyOpen(true)
      if (!promptOverride) setCopilotInput('')

      const pageHint = `[AI 随行当前网页: browser_id=${live.browserId} | 标题=${live.title || '未命名'} | URL=${live.url}]`
      startChat({
        sessionId: targetSid,
        text: `${pageHint}\n${text}`,
      })
    } catch (err) {
      handleFailure(err)
    } finally {
      setSendingCopilot(false)
    }
  }, [copilotInput, copilotSessionId, handleFailure, live, sendingCopilot])

  const handleUrlSubmit = (event: FormEvent) => {
    event.preventDefault()
    if (!shownUrl.trim()) return
    void navigateTo(shownUrl)
  }

  const handleCopilotSubmit = (event: FormEvent) => {
    event.preventDefault()
    void handleSendCopilot()
  }

  const quickDashTools = useMemo(
    () => DASHBOARD_TOOLS.filter(tool => QUICK_DASHBOARD_PATHS.includes(tool.path)),
    [],
  )

  const agentPointerVisible = Boolean(
    live && live.lastActor === 'agent' && live.lastX != null && live.lastY != null,
  )
  const agentPointerLeft = live?.lastX != null ? `${(live.lastX / VIEWPORT_W) * 100}%` : '50%'
  const agentPointerTop = live?.lastY != null ? `${(live.lastY / VIEWPORT_H) * 100}%` : '50%'
  const pointerNearRight = (live?.lastX ?? 0) > VIEWPORT_W * 0.68
  const pointerNearBottom = (live?.lastY ?? 0) > VIEWPORT_H * 0.82

  const openChatHome = () => {
    dashWin?.closeWindow()
  }

  const renderStartPage = (closedHint?: boolean) => (
    <div className="cb-start scrollbar-slim">
      <div className="cb-start__hero">
        <div className="cb-start__badge">
          <AppIcon name="sparkles" size={14} />
          <span>Playwright 实时互联 · AI 随行浏览</span>
        </div>
        <h2 className="cb-start__title">
          {closedHint ? '该网页会话已结束' : '在内置浏览器中与 AI 一起浏览'}
        </h2>
        <p className="cb-start__desc">
          {closedHint
            ? '你可以在上方地址栏输入网址重新打开，或切换到下方其他实时浏览会话。'
            : '在这里打开的网页默认开启「AI 随行」，你可以直接让 Agent 阅读、总结或操作页面；当 Agent 自己调用浏览器工作时，画面和动作也会实时呈现在这里。'}
        </p>

        <form className="cb-start__search" onSubmit={handleUrlSubmit}>
          <AppIcon name="globe" size={16} />
          <input
            ref={urlInputRef}
            type="text"
            aria-label="输入网页地址"
            placeholder="输入网址，例如 example.com 或 https://github.com"
            value={shownUrl}
            onFocus={() => {
              setUrlEditing(true)
              setUrlInput(shownUrl)
            }}
            onChange={e => {
              setUrlEditing(true)
              setUrlInput(e.target.value)
            }}
            disabled={!!busy}
          />
          <button type="submit" className="cb-start__go" disabled={!!busy || !shownUrl.trim()}>
            {busy ? '打开中…' : '打开网页'}
          </button>
        </form>

        <div className="cb-start__share-row">
          <button
            type="button"
            className={`cb-share-chip${draftShared ? ' is-on' : ''}`}
            aria-pressed={draftShared}
            onClick={() => setDraftShared(prev => !prev)}
          >
            <AppIcon name={draftShared ? 'sparkles' : 'eye-off'} size={13} />
            <span>{draftShared ? 'AI 随行已开启（Agent 可阅读与协助操作）' : '仅自己可见（不向 Agent 共享）'}</span>
          </button>
        </div>
      </div>

      {allLive.length > 0 && (
        <section className="cb-start__section" aria-label="实时浏览器会话">
          <h3 className="cb-start__label">正在进行的浏览会话 ({allLive.length})</h3>
          <div className="cb-start__live-list">
            {allLive.map((item: LiveBrowserSession) => (
              <button
                key={item.browserId}
                type="button"
                className="cb-live-card"
                onClick={() => dashWin?.openHref(`#/browser/${encodeURIComponent(item.browserId)}`)}
              >
                <span className={`cb-live-card__dot${item.ownerKind === 'agent' || item.lastActor === 'agent' ? ' is-agent' : ''}`} />
                <span className="cb-live-card__body">
                  <strong>{item.title || hostOf(item.url) || '网页'}</strong>
                  <small>{readableUrl(item.url)}</small>
                </span>
                <span className="cb-live-card__tag">
                  {item.ownerKind === 'agent' ? 'AI 打开' : item.shared ? 'AI 随行' : '仅自己'}
                </span>
              </button>
            ))}
          </div>
        </section>
      )}

      <section className="cb-start__section" aria-label="快速访问网站">
        <h3 className="cb-start__label">常用站点</h3>
        <div className="cb-start__sites">
          {QUICK_SITES.map(site => (
            <button
              key={site.url}
              type="button"
              className="cb-site-card"
              disabled={!!busy}
              onClick={() => void navigateTo(site.url)}
            >
              <AppIcon name="globe" size={15} />
              <span>
                <strong>{site.label}</strong>
                <small>{site.desc}</small>
              </span>
            </button>
          ))}
        </div>
      </section>

      <section className="cb-start__section" aria-label="Dashboard 模块快捷入口">
        <h3 className="cb-start__label">Dashboard 模块</h3>
        <div className="cb-start__tools">
          {quickDashTools.map(tool => (
            <button
              key={tool.path}
              type="button"
              className="cb-tool-chip"
              onClick={() => dashWin?.openHref(tool.href)}
            >
              <AppIcon name={tool.icon} size={14} />
              <span>{tool.label}</span>
            </button>
          ))}
        </div>
      </section>
    </div>
  )

  const errorNotice = <Toast kind="error" message={error} duration={5000} onClose={() => setError(null)} />
  if (isDraft || !live) {
    return (
      <div className="cb-pane" data-page="browser-tab">
        {errorNotice}
        {renderStartPage(!isDraft && !live)}
      </div>
    )
  }

  return (
    <div className="cb-pane" data-page="browser-tab">
      {/* Compact single-row browser chrome */}
      <div className="cb-toolbar">
        <div className="cb-toolbar__nav">
          <button
            type="button"
            className="cb-icon-btn"
            aria-label="后退"
            title="后退"
            disabled={!!busy}
            onClick={() => void sendInteract({ action: 'back' }, '正在后退…')}
          >
            <AppIcon name="arrow-left" size={14} />
          </button>
          <button
            type="button"
            className="cb-icon-btn"
            aria-label="前进"
            title="前进"
            disabled={!!busy}
            onClick={() => void sendInteract({ action: 'forward' }, '正在前进…')}
          >
            <AppIcon name="arrow-right" size={14} />
          </button>
          <button
            type="button"
            className={`cb-icon-btn${busy ? ' is-spinning' : ''}`}
            aria-label="刷新网页"
            title="刷新网页"
            disabled={!!busy}
            onClick={() => void sendInteract({ action: 'reload' }, '正在刷新…')}
          >
            <AppIcon name="refresh" size={14} />
          </button>
        </div>

        <form className="cb-address" onSubmit={handleUrlSubmit}>
          <AppIcon name="globe" size={13} className="cb-address__icon" />
          <input
            ref={urlInputRef}
            type="text"
            aria-label="网页地址"
            value={shownUrl}
            onFocus={e => {
              setUrlEditing(true)
              setUrlInput(syncedUrl)
              e.currentTarget.select()
            }}
            onBlur={() => setUrlEditing(false)}
            onChange={e => setUrlInput(e.target.value)}
            onKeyDown={e => {
              if (e.key === 'Escape') {
                setUrlEditing(false)
                setUrlInput(syncedUrl)
                e.currentTarget.blur()
              }
            }}
            placeholder="输入网址并按 Enter…"
          />
          {busy && <span className="cb-address__busy" role="status">{busy}</span>}
          {!urlEditing && /^https?:\/\//i.test(live.url) && (
            <a
              className="cb-icon-btn cb-address__external"
              href={live.url}
              target="_blank"
              rel="noopener noreferrer"
              title="在外部浏览器打开，使用本机登录状态和音频"
              aria-label="在外部浏览器打开"
              onClick={event => {
                if (!isDesktopShell()) return
                event.preventDefault()
                void openExternalUrl(live.url).catch(handleFailure)
              }}
            >
              <AppIcon name="external" size={14} />
            </a>
          )}
        </form>

        <div className="cb-toolbar__right">
          {live.ownerKind === 'agent' ? (
            <span className="cb-copilot-badge is-agent" title="Agent 正在驱动此页面，你也可以直接点击或滚动接管">
              <span className="cb-copilot-badge__dot" />
              <AppIcon name="agent" size={13} />
              <span>AI 正在浏览</span>
            </span>
          ) : (
            <button
              type="button"
              className={`cb-copilot-badge${live.shared ? ' is-shared' : ''}`}
              aria-pressed={live.shared}
              title={live.shared ? '点击暂停 AI 随行共享' : '点击允许 Agent 阅读与操作此页面'}
              onClick={() => void handleToggleSharing()}
            >
              <AppIcon name={live.shared ? 'sparkles' : 'eye-off'} size={13} />
              <span>{live.shared ? 'AI 随行' : '仅自己可见'}</span>
            </button>
          )}

          <button
            type="button"
            className="cb-icon-btn"
            aria-label={soundOff ? '开启网页声音' : '静音网页'}
            title={soundOff ? '开启网页声音' : '静音网页'}
            onClick={() => {
              audio.setMuted(!soundOff)
              muteLiveBrowser(live.browserId, !soundOff)
              if (soundOff) audio.unlock()
            }}
          >
            {soundOff ? <VolumeX size={15} /> : <Volume2 size={15} />}
          </button>

          <button
            type="button"
            className="cb-icon-btn"
            aria-label="保存网页快照"
            title="保存为本地网页快照"
            disabled={!!busy || live.blocked}
            onClick={() => void handleSaveSnapshot()}
          >
            <AppIcon name="snapshot" size={14} />
          </button>

          <button
            type="button"
            className={`cb-icon-btn${logOpen ? ' is-active' : ''}`}
            aria-label="动作记录"
            aria-expanded={logOpen}
            title="查看实时操作轨迹"
            onClick={() => setLogOpen(open => !open)}
          >
            <AppIcon name="clock" size={14} />
            {live.actionLog.length > 0 && <span className="cb-icon-btn__count">{live.actionLog.length}</span>}
          </button>
        </div>
      </div>

      {errorNotice}
      {live.blocked && <AccessNotice key={live.url} />}
      <Toast message={savedNotice} onClose={() => setSavedSnapshot(null)} />

      {/* Interactive live Playwright viewport */}
      <div className="cb-stage-wrap">
        <div
          ref={stageRef}
          className="cb-stage"
          tabIndex={0}
          role="application"
          aria-label="实时 Playwright 网页画面，点击或滚动可直接操作"
          onPointerDownCapture={audio.unlock}
          onKeyDownCapture={audio.unlock}
          onKeyDown={handleCanvasKeyDown}
          onPaste={handleCanvasPaste}
        >
          {/* Floating real-time Agent action status pill */}
          {live.lastActor === 'agent' && live.lastDetail && (
            <div className="cb-live-status" role="status" aria-live="polite">
              <span className="cb-live-status__pulse" />
              <AppIcon name="agent" size={13} />
              <span>AI 动作：{live.lastDetail}</span>
            </div>
          )}

          {live.screenshot ? (
            <div className="cb-viewport">
              <img
                ref={imageRef}
                src={`data:image/jpeg;base64,${live.screenshot}`}
                alt={live.title || live.url || '实时网页画面'}
                className="cb-viewport__img"
                onLoad={() => { if (canvasRef.current && !streaming.current) canvasRef.current.hidden = true }}
                draggable={false}
                onClick={handleCanvasClick}
              />
              <canvas ref={canvasRef} hidden aria-hidden="true" width={VIEWPORT_W} height={VIEWPORT_H}
                className="cb-viewport__frames" />

              {/* Animated AI cursor & ripple marker at exact Playwright action coordinates */}
              {agentPointerVisible && (
                <div
                  key={`ai-${live.agentPulse}`}
                  className={`cb-ai-pointer${pointerNearRight ? ' is-left' : ''}${pointerNearBottom ? ' is-up' : ''}`}
                  style={{ left: agentPointerLeft, top: agentPointerTop }}
                  data-ai-cursor="true"
                >
                  <span className="cb-ai-pointer__ring" />
                  <span className="cb-ai-pointer__dot" />
                  <span className="cb-ai-pointer__tag">
                    <AppIcon name="agent" size={11} />
                    <span>{live.lastDetail || live.lastAction}</span>
                  </span>
                </div>
              )}

              {/* Subtle user click ripple */}
              {userClickMark && (
                <span
                  key={`u-${userClickMark.seq}`}
                  className="cb-user-ripple"
                  style={{
                    left: `${(userClickMark.x / VIEWPORT_W) * 100}%`,
                    top: `${(userClickMark.y / VIEWPORT_H) * 100}%`,
                  }}
                />
              )}
            </div>
          ) : (
            <div className="cb-stage__empty">
              <AppIcon name="globe" size={24} />
              <span>正在等待网页画面渲染…</span>
            </div>
          )}

          {/* Action log overlay drawer */}
          {logOpen && (
            <aside className="cb-log-popover scrollbar-slim" aria-label="实时操作轨迹">
              <div className="cb-log-popover__head">
                <strong>实时协作轨迹</strong>
                <button type="button" onClick={() => setLogOpen(false)} aria-label="关闭操作轨迹">
                  <AppIcon name="close" size={13} />
                </button>
              </div>
              {live.actionLog.length === 0 ? (
                <p className="cb-log-popover__empty">暂无操作记录</p>
              ) : (
                <ul className="cb-log-list">
                  {live.actionLog.map(entry => (
                    <li key={entry.id} className={`cb-log-item is-${entry.actor}`}>
                      <span className="cb-log-item__who">
                        {entry.actor === 'agent' ? 'AI' : entry.actor === 'user' ? '我' : '系统'}
                      </span>
                      <span className="cb-log-item__text">{entry.detail}</span>
                      <time>{formatTime(entry.at)}</time>
                    </li>
                  ))}
                </ul>
              )}
            </aside>
          )}
        </div>
      </div>

      {/* Inline AI Co-Browse Copilot Dock */}
      <div className="cb-dock">
        {replyOpen && liveChat && (
          <div className="cb-dock__reply scrollbar-slim" role="region" aria-label="AI 随行回复">
            <div className="cb-dock__reply-head">
              <span className="cb-dock__reply-title">
                <AppIcon name="sparkles" size={13} />
                <span>
                  {liveChat.running
                    ? (liveChat.activeTools.length > 0
                        ? `AI 正在执行 ${liveChat.activeTools.map(t => t.name).join(', ')}…`
                        : 'AI 正在思考并阅读页面…')
                    : 'AI 随行回复'}
                </span>
              </span>
              <div className="cb-dock__reply-actions">
                {liveChat.running && (
                  <button
                    type="button"
                    className="cb-dock__mini-btn is-danger"
                    onClick={() => stopChat(liveChat.sessionId)}
                  >
                    停止
                  </button>
                )}
                <button type="button" className="cb-dock__mini-btn" onClick={openChatHome}>
                  回到主对话
                </button>
                <button
                  type="button"
                  className="cb-dock__mini-btn"
                  aria-label="收起回复"
                  onClick={() => setReplyOpen(false)}
                >
                  <AppIcon name="chevron-down" size={13} />
                </button>
              </div>
            </div>
            <div className="cb-dock__reply-body">
              {liveChat.error ? (
                <p className="cb-dock__reply-err">{liveChat.error}</p>
              ) : liveChat.content ? (
                <div className="cb-dock__reply-md"><ChatMarkdown content={liveChat.content} /></div>
              ) : (
                <p className="cb-dock__reply-wait">正在连接 Agent 分析当前网页…</p>
              )}
            </div>
          </div>
        )}

        <div className="cb-dock__chips">
          {QUICK_PROMPTS.map(item => (
            <button
              key={item.label}
              type="button"
              className="cb-dock__chip"
              disabled={sendingCopilot || liveChat?.running}
              onClick={() => void handleSendCopilot(item.prompt)}
            >
              {item.label}
            </button>
          ))}
          {liveChat && !replyOpen && (
            <button
              type="button"
              className="cb-dock__chip is-accent"
              onClick={() => setReplyOpen(true)}
            >
              {liveChat.running ? 'AI 回复中…' : '查看 AI 回复'}
            </button>
          )}
        </div>

        <form className="cb-dock__form" onSubmit={handleCopilotSubmit}>
          <AppIcon name="sparkles" size={14} className="cb-dock__spark" />
          <input
            type="text"
            aria-label="让 AI 随行阅读或操作当前网页"
            placeholder="让 AI 阅读、总结或操作当前网页…"
            value={copilotInput}
            onChange={e => setCopilotInput(e.target.value)}
            disabled={sendingCopilot || liveChat?.running}
          />
          <button
            type="submit"
            className="cb-dock__send"
            disabled={sendingCopilot || liveChat?.running || !copilotInput.trim()}
            aria-label="发送 AI 随行指令"
          >
            <AppIcon name="send" size={13} />
            <span>随行发送</span>
          </button>
        </form>
      </div>
    </div>
  )
}
