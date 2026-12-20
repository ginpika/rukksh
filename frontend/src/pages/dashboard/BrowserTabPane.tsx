import {
  useCallback,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  type ClipboardEvent,
  type FormEvent,
  type KeyboardEvent,
  type MouseEvent,
} from 'react'
import { Volume2, VolumeX } from 'lucide-react'
import { loginUrlOf } from '../../api/client'
import { isDesktopShell, openExternalUrl } from '../../api/desktop'
import { normalizeBrowserUrl, readableUrl } from '../../api/readableUrl'
import {
  captureBrowser,
  interactLiveBrowser,
  openLiveBrowser,
  saveSnapshot,
  updateBrowserSharing,
  updateBrowserViewport,
  webError,
  type BrowserInput,
  type WebSnapshot,
} from '../../api/webSnapshots'
import { AppIcon } from '../../components/AppIcon'
import Toast from '../../components/Toast'
import {
  muteLiveBrowser,
  patchLiveBrowserViewport,
  removeLiveBrowser,
  upsertLiveBrowserView,
  useLiveBrowser,
  useLiveBrowsers,
  type LiveBrowserSession,
} from '../../components/browserLive'
import { bindBrowserWheel } from '../../components/browserWheel'
import { bindBrowserFrames } from '../../components/browserFrames'
import { BrowserAudio } from '../../components/browserAudio'
import { getActiveChatSession } from '../../components/chatLive'
import { useDashboardTabTitle, useDashboardWindow } from './dashboardContext'
import './browserTabPane.css'

const LAST_SESSION_KEY = 'rukksh.agent.lastSession'
const DEFAULT_VIEWPORT_W = 1280
const DEFAULT_VIEWPORT_H = 800
const MIN_VIEWPORT_W = 320
const MAX_VIEWPORT_W = 2560
const MIN_VIEWPORT_H = 240
const MAX_VIEWPORT_H = 1600
const TOOLBAR_ESTIMATED_H = 43

function clampViewport(width: number, height: number) {
  return {
    width: Math.max(MIN_VIEWPORT_W, Math.min(MAX_VIEWPORT_W, Math.round(width))),
    height: Math.max(MIN_VIEWPORT_H, Math.min(MAX_VIEWPORT_H, Math.round(height))),
  }
}

function viewportPoint(
  element: HTMLElement,
  event: { clientX: number; clientY: number },
  vw: number,
  vh: number,
) {
  const rect = element.getBoundingClientRect()
  if (!rect.width || !rect.height || !vw || !vh) return null
  const scale = Math.min(rect.width / vw, rect.height / vh)
  const contentW = vw * scale
  const contentH = vh * scale
  return {
    x: Math.max(0, Math.min(vw - 1, Math.round((event.clientX - rect.left) * vw / contentW))),
    y: Math.max(0, Math.min(vh - 1, Math.round((event.clientY - rect.top) * vh / contentH))),
  }
}

const QUICK_SITES = [
  { label: 'Wikipedia', url: 'https://zh.wikipedia.org/' },
  { label: 'GitHub', url: 'https://github.com/' },
  { label: 'MDN', url: 'https://developer.mozilla.org/zh-CN/' },
  { label: 'Hacker News', url: 'https://news.ycombinator.com/' },
]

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
  const [stageSize, setStageSize] = useState<{ width: number; height: number } | null>(null)

  const paneRef = useRef<HTMLDivElement>(null)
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
  const viewportWidth = live?.viewportWidth ?? DEFAULT_VIEWPORT_W
  const viewportHeight = live?.viewportHeight ?? DEFAULT_VIEWPORT_H
  const viewportRef = useRef({ width: viewportWidth, height: viewportHeight })
  const lastRequestedViewportRef = useRef<{ id: string; width: number; height: number } | null>(null)

  useLayoutEffect(() => {
    viewportRef.current = { width: viewportWidth, height: viewportHeight }
  }, [viewportWidth, viewportHeight])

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
      const stageEl = stageRef.current
      const paneEl = paneRef.current
      const targetViewport = stageEl && stageEl.clientWidth > 0 && stageEl.clientHeight > 0
        ? clampViewport(stageEl.clientWidth, stageEl.clientHeight)
        : paneEl && paneEl.clientWidth > 0 && paneEl.clientHeight > 0
          ? clampViewport(paneEl.clientWidth, Math.max(MIN_VIEWPORT_H, paneEl.clientHeight - TOOLBAR_ESTIMATED_H))
          : null
      const view = await openLiveBrowser({
        browserId: isDraft || !live ? null : live.browserId,
        url: normalized,
        chatSessionId: chatId,
        shared: live ? live.shared : draftShared,
        ...(targetViewport ? { viewportWidth: targetViewport.width, viewportHeight: targetViewport.height } : {}),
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

  useEffect(() => {
    const stage = stageRef.current
    if (!liveBrowserId || !stage) return
    let timer: ReturnType<typeof setTimeout> | null = null
    let disposed = false
    let resizeSeq = 0
    const syncViewport = () => {
      if (disposed) return
      const width = stage.clientWidth
      const height = stage.clientHeight
      if (!width || !height) return
      setStageSize(prev => (
        prev && Math.abs(prev.width - width) <= 0.5 && Math.abs(prev.height - height) <= 0.5
          ? prev
          : { width, height }
      ))
      const next = clampViewport(width, height)
      const current = viewportRef.current
      if (Math.abs(next.width - current.width) <= 2 && Math.abs(next.height - current.height) <= 2) return
      const last = lastRequestedViewportRef.current
      if (last && last.id === liveBrowserId && Math.abs(next.width - last.width) <= 2 && Math.abs(next.height - last.height) <= 2) return
      lastRequestedViewportRef.current = { id: liveBrowserId, width: next.width, height: next.height }
      const seq = ++resizeSeq
      void updateBrowserViewport(liveBrowserId, next.width, next.height, streaming.current)
        .then(updated => {
          if (disposed || seq !== resizeSeq || !updated) return
          patchLiveBrowserViewport(
            liveBrowserId,
            updated.viewportWidth ?? next.width,
            updated.viewportHeight ?? next.height,
            updated.screenshot,
          )
        })
        .catch(() => {
          if (lastRequestedViewportRef.current?.id === liveBrowserId
            && lastRequestedViewportRef.current.width === next.width
            && lastRequestedViewportRef.current.height === next.height) {
            lastRequestedViewportRef.current = null
          }
        })
    }
    const scheduleSync = () => {
      if (timer) clearTimeout(timer)
      timer = setTimeout(syncViewport, 100)
    }
    syncViewport()
    const observer = typeof ResizeObserver === 'function' ? new ResizeObserver(scheduleSync) : null
    observer?.observe(stage)
    window.addEventListener('resize', scheduleSync)
    return () => {
      disposed = true
      if (timer) clearTimeout(timer)
      observer?.disconnect()
      window.removeEventListener('resize', scheduleSync)
    }
  }, [liveBrowserId])

  const hasImage = !!live?.screenshot
  useEffect(() => {
    const image = imageRef.current, canvas = canvasRef.current
    if (!liveBrowserId || !image || !canvas) return
    const stop = bindBrowserFrames(liveBrowserId, canvas, audio, active => { streaming.current = active })
    const unbind = bindBrowserWheel(
      image,
      movement => sendInteract({ action: 'scroll', ...movement }),
      0,
      () => viewportRef.current,
    )
    let latest: globalThis.MouseEvent | null = null
    let timer = 0, pending = false
    const move = async () => {
      timer = 0
      if (!latest || !streaming.current) return
      const point = viewportPoint(image, latest, viewportRef.current.width, viewportRef.current.height)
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
    const point = viewportPoint(imageRef.current, event, viewportRef.current.width, viewportRef.current.height)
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

  const handleUrlSubmit = (event: FormEvent) => {
    event.preventDefault()
    if (!shownUrl.trim()) return
    void navigateTo(shownUrl)
  }

  const renderScale = stageSize
    ? Math.min(stageSize.width / viewportWidth, stageSize.height / viewportHeight)
    : 0
  const renderW = renderScale > 0 ? viewportWidth * renderScale : 0
  const renderH = renderScale > 0 ? viewportHeight * renderScale : 0
  const toOverlayPos = (x: number, y: number) => (renderW > 0 && renderH > 0
    ? { left: `${(x / viewportWidth) * renderW}px`, top: `${(y / viewportHeight) * renderH}px` }
    : { left: `${(x / viewportWidth) * 100}%`, top: `${(y / viewportHeight) * 100}%` })

  const agentPointerVisible = Boolean(
    live && live.lastActor === 'agent' && live.lastX != null && live.lastY != null,
  )
  const agentPointerPos = live?.lastX != null && live?.lastY != null
    ? toOverlayPos(live.lastX, live.lastY)
    : { left: '50%', top: '50%' }
  const pointerNearRight = (live?.lastX ?? 0) > viewportWidth * 0.68
  const pointerNearBottom = (live?.lastY ?? 0) > viewportHeight * 0.82

  const renderStartPage = (closedHint?: boolean) => (
    <div className="cb-start scrollbar-slim">
      <div className="cb-start__inner">
        <h2 className="sr-only">{closedHint ? '网页会话已结束' : '新标签页'}</h2>
        {closedHint && (
          <p className="cb-start__notice" role="status">
            网页会话已结束，输入网址重新打开
          </p>
        )}

        <form className="cb-start__search" onSubmit={handleUrlSubmit}>
          <AppIcon name="globe" size={16} />
          <input
            ref={urlInputRef}
            type="text"
            aria-label="输入网页地址"
            placeholder="输入网址，例如 example.com"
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
          <button
            type="submit"
            className="cb-start__go"
            aria-label="打开网页"
            disabled={!!busy || !shownUrl.trim()}
          >
            {busy ? '打开中…' : '打开'}
          </button>
        </form>

        <div className="cb-start__bar">
          <div className="cb-start__sites" role="group" aria-label="常用站点">
            {QUICK_SITES.map(site => (
              <button
                key={site.url}
                type="button"
                className="cb-site-link"
                disabled={!!busy}
                onClick={() => void navigateTo(site.url)}
              >
                {site.label}
              </button>
            ))}
          </div>

          <button
            type="button"
            className={`cb-share-chip${draftShared ? ' is-on' : ''}`}
            aria-pressed={draftShared}
            title={draftShared ? 'Agent 可阅读与协助操作此网页' : '仅自己可见，不向 Agent 共享'}
            onClick={() => setDraftShared(prev => !prev)}
          >
            <AppIcon name={draftShared ? 'sparkles' : 'eye-off'} size={13} />
            <span>{draftShared ? 'AI 随行' : '仅自己'}</span>
          </button>
        </div>

        {allLive.length > 0 && (
          <section className="cb-start__live" aria-label="实时浏览器会话">
            <header className="cb-start__live-head">
              <h3>进行中的会话</h3>
              <span>{allLive.length}</span>
            </header>
            <div className="cb-start__live-list">
              {allLive.map((item: LiveBrowserSession) => (
                <button
                  key={item.browserId}
                  type="button"
                  className="cb-live-row"
                  onClick={() => dashWin?.openHref(`#/browser/${encodeURIComponent(item.browserId)}`)}
                >
                  <span className={`cb-live-row__dot${item.ownerKind === 'agent' || item.lastActor === 'agent' ? ' is-agent' : ''}`} />
                  <span className="cb-live-row__title">{item.title || hostOf(item.url) || '网页'}</span>
                  <span className="cb-live-row__url">{hostOf(item.url)}</span>
                  <span className="cb-live-row__tag">
                    {item.ownerKind === 'agent' ? 'AI 打开' : item.shared ? 'AI 随行' : '仅自己'}
                  </span>
                </button>
              ))}
            </div>
          </section>
        )}
      </div>
    </div>
  )

  const errorNotice = <Toast kind="error" message={error} duration={5000} onClose={() => setError(null)} />
  if (isDraft || !live) {
    return (
      <div ref={paneRef} className="cb-pane" data-page="browser-tab">
        {errorNotice}
        {renderStartPage(!isDraft && !live)}
      </div>
    )
  }

  return (
    <div ref={paneRef} className="cb-pane" data-page="browser-tab">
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

      {/* Full-bleed interactive live Playwright viewport */}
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
          <>
            <img
              ref={imageRef}
              src={`data:image/jpeg;base64,${live.screenshot}`}
              alt={live.title || live.url || '实时网页画面'}
              className="cb-viewport__img"
              onLoad={() => { if (canvasRef.current && !streaming.current) canvasRef.current.hidden = true }}
              draggable={false}
              onClick={handleCanvasClick}
            />
            <canvas
              ref={canvasRef}
              hidden
              aria-hidden="true"
              className="cb-viewport__frames"
            />

            {/* Animated AI cursor & ripple marker at exact Playwright action coordinates */}
            {agentPointerVisible && (
              <div
                key={`ai-${live.agentPulse}`}
                className={`cb-ai-pointer${pointerNearRight ? ' is-left' : ''}${pointerNearBottom ? ' is-up' : ''}`}
                style={agentPointerPos}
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
                style={toOverlayPos(userClickMark.x, userClickMark.y)}
              />
            )}
          </>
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
  )
}
