import { apiFetch } from '../api/desktop'
import type { BrowserAudio } from './browserAudio'

// HTTP chunks can split a header or contain multiple JPEG and PCM packets.
export async function readBrowserFrames(body: ReadableStream<Uint8Array>, receive: (frame: Uint8Array<ArrayBuffer>, audio: boolean) => void) {
  const reader = body.getReader()
  const header = new Uint8Array(4)
  let target = header, used = 0, audio = false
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
          const lengthWord = new DataView(header.buffer).getUint32(0)
          audio = (lengthWord >>> 31) === 1
          const size = lengthWord & 0x7fffffff
          if (size > (audio ? 32776 : 4 * 1024 * 1024)) throw new Error('网页媒体数据过大')
          if (size) target = new Uint8Array(size)
          else receive(new Uint8Array(), false)
        } else {
          receive(target, audio)
          target = header
        }
      }
    }
  } finally {
    reader.releaseLock()
  }
}

/** Keep one decode in flight and one replacement frame. No React render per frame. */
export function bindBrowserFrames(id: string, canvas: HTMLCanvasElement, audio: BrowserAudio, ready: (value: boolean) => void) {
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
          if (bitmap.width > 0 && bitmap.height > 0 && (canvas.width !== bitmap.width || canvas.height !== bitmap.height)) {
            canvas.width = bitmap.width
            canvas.height = bitmap.height
          }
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
      const response = await apiFetch('/api/web/browser/' + encodeURIComponent(id) + '/frames?audio=true', {
        signal: ac.signal, cache: 'no-store', credentials: 'same-origin',
      })
      if (!response.ok || !response.body || !response.headers.get('content-type')?.startsWith('application/octet-stream')) {
        if ([400, 401, 403, 404].includes(response.status) || response.ok) backoff = 0
        return
      }
      await readBrowserFrames(response.body, (frame, isAudio) => {
        if (ac.signal.aborted) return
        // A static page playing audio may receive no further JPEGs or idle heartbeats.
        if (presented || (!isAudio && frame.length)) lastPacket = performance.now()
        if (isAudio) {
          audio.play(frame)
          return
        }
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
        audio.flush()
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
    audio.flush()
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
