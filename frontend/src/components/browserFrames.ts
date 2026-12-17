import { apiFetch } from '../api/desktop'

// HTTP chunks may split the four-byte length or carry several complete JPEGs.
export async function readBrowserFrames(body: ReadableStream<Uint8Array>, receive: (frame: Uint8Array<ArrayBuffer>) => void) {
  const reader = body.getReader()
  const header = new Uint8Array(4)
  let target = header, used = 0
  try {
    for (;;) {
      const { done, value } = await reader.read()
      if (done) return
      for (let offset = 0; offset < value.length;) {
        const length = Math.min(target.length - used, value.length - offset)
        target.set(value.subarray(offset, offset + length), used)
        used += length
        offset += length
        if (used !== target.length) continue
        used = 0
        if (target === header) {
          const size = new DataView(header.buffer).getUint32(0)
          if (size > 4 * 1024 * 1024) throw new Error('网页画面数据过大')
          if (size) target = new Uint8Array(size)
          else receive(new Uint8Array())
        } else {
          receive(target)
          target = header
        }
      }
    }
  } finally {
    reader.releaseLock()
  }
}

/** Keep one decode in flight and one replacement frame. No React render per frame. */
export function bindBrowserFrames(id: string, canvas: HTMLCanvasElement, ready: (value: boolean) => void) {
  const ctx = canvas.getContext('2d', { alpha: false })
  if (!ctx || typeof createImageBitmap !== 'function') return
  let controller: AbortController | undefined
  let retry: number | undefined
  let backoff = 500

  async function connect() {
    const ac = new AbortController()
    controller = ac
    let pending: Uint8Array<ArrayBuffer> | undefined
    let drawing = false, presented = false
    let lastPacket = performance.now()
    const timeout = window.setInterval(() => {
      if (performance.now() - lastPacket > 6000) ac.abort()
    }, 2000)
    const draw = async () => {
      if (!pending || drawing || ac.signal.aborted) return
      drawing = true
      const frame = pending
      pending = undefined
      try {
        const bitmap = await createImageBitmap(new Blob([frame], { type: 'image/jpeg' }))
        try {
          if (ac.signal.aborted) return
          ctx!.drawImage(bitmap, 0, 0, canvas.width, canvas.height)
          if (!presented) {
            presented = true
            backoff = 500
            canvas.hidden = false
            ready(true)
          }
        } finally { bitmap.close() }
      } catch {
        ac.abort()
      } finally {
        drawing = false
        if (pending && !ac.signal.aborted) void draw()
      }
    }
    try {
      const response = await apiFetch('/api/web/browser/' + encodeURIComponent(id) + '/frames', {
        signal: ac.signal, cache: 'no-store', credentials: 'same-origin',
      })
      if (!response.ok || !response.body || !response.headers.get('content-type')?.startsWith('application/octet-stream')) {
        if ([400, 401, 403, 404].includes(response.status) || response.ok) backoff = 0
        return
      }
      await readBrowserFrames(response.body, frame => {
        if (presented || frame.length) lastPacket = performance.now()
        if (!frame.length) return
        pending = frame
        if (!drawing) void draw()
      })
    } catch {
      // Disconnected or unsupported. The regular interaction endpoint still returns a JPEG.
    } finally {
      ac.abort()
      clearInterval(timeout)
      if (controller === ac) {
        ready(false)
        if (backoff) {
          retry = window.setTimeout(connect, presented ? 50 : backoff)
          backoff = Math.min(backoff * 2, 15000)
        }
      }
    }
  }

  function stop() {
    clearTimeout(retry)
    const active = controller
    controller = undefined
    active?.abort()
    ready(false)
  }
  function visibility() {
    stop()
    if (!document.hidden) void connect()
  }
  document.addEventListener('visibilitychange', visibility)
  visibility()
  return () => {
    document.removeEventListener('visibilitychange', visibility)
    stop()
  }
}
