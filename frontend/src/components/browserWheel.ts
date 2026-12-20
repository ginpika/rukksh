export type BrowserWheel = { x: number; y: number; deltaX: number; deltaY: number }
export type BrowserViewportSize = { width: number; height: number }

const DEFAULT_VIEWPORT: BrowserViewportSize = { width: 1280, height: 800 }

/** Capture wheel input only over the screenshot, coalescing events into serial browser operations. */
export function bindBrowserWheel(
  surface: HTMLElement,
  send: (wheel: BrowserWheel) => Promise<void>,
  delay = 80,
  getViewport: () => BrowserViewportSize = () => DEFAULT_VIEWPORT,
) {
  let timer: ReturnType<typeof setTimeout> | undefined
  let pending = false, disposed = false
  let deltaX = 0, deltaY = 0, x = 640, y = 400
  const clamp = (value: number, max: number) => Math.max(-max, Math.min(max, value))
  const schedule = () => {
    if (!disposed && !pending && timer === undefined && (deltaX || deltaY)) timer = setTimeout(() => void flush(), delay)
  }
  const flush = async () => {
    timer = undefined
    if (disposed || pending || (!deltaX && !deltaY)) return
    const movement = { x, y, deltaX: clamp(deltaX, 2000), deltaY: clamp(deltaY, 2000) }
    deltaX -= movement.deltaX; deltaY -= movement.deltaY
    pending = true
    try { await send(movement) }
    catch { deltaX = 0; deltaY = 0 }
    finally { pending = false; schedule() }
  }
  const wheel = (event: WheelEvent) => {
    if (disposed || event.ctrlKey || !event.cancelable || !Number.isFinite(event.deltaX) || !Number.isFinite(event.deltaY)) return
    const bounds = surface.getBoundingClientRect()
    if (!bounds.width || !bounds.height) return
    event.preventDefault()
    const vp = getViewport()
    const vw = vp.width > 0 ? vp.width : DEFAULT_VIEWPORT.width
    const vh = vp.height > 0 ? vp.height : DEFAULT_VIEWPORT.height
    const scale = Math.min(bounds.width / vw, bounds.height / vh)
    const contentW = vw * scale
    const contentH = vh * scale
    x = Math.max(0, Math.min(vw - 1, Math.round((event.clientX - bounds.left) * vw / contentW)))
    y = Math.max(0, Math.min(vh - 1, Math.round((event.clientY - bounds.top) * vh / contentH)))
    const unitX = event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? contentW : 1
    const unitY = event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? contentH : 1
    deltaX = clamp(deltaX + event.deltaX * unitX * vw / contentW, 8000)
    deltaY = clamp(deltaY + event.deltaY * unitY * vh / contentH, 8000)
    schedule()
  }
  surface.addEventListener('wheel', wheel, { passive: false })
  return () => {
    disposed = true
    if (timer !== undefined) clearTimeout(timer)
    surface.removeEventListener('wheel', wheel)
  }
}
