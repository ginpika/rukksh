/** Client-side output for the active Dashboard tab. No microphone or device input. */
export class BrowserAudio {
  private context?: AudioContext
  private readonly scheduled = new Set<AudioBufferSourceNode>()
  private cursor = 0
  private muted = false
  private readonly onBlocked: (blocked: boolean) => void

  constructor(onBlocked: (blocked: boolean) => void) {
    this.onBlocked = onBlocked
  }

  private open() {
    if (!this.context && typeof AudioContext !== 'undefined') {
      const ctx = new AudioContext({ latencyHint: 'interactive' })
      this.context = ctx
      const update = () => this.onBlocked(ctx.state !== 'running')
      ctx.onstatechange = update
      update()
    }
    return this.context
  }

  // Some clients require the resume call directly inside a pointer or keyboard event.
  unlock = () => {
    if (this.muted) return
    try {
      const ctx = this.open()
      if (ctx?.state === 'suspended') void ctx.resume().catch(() => this.onBlocked(true))
    } catch { this.onBlocked(true) }
  }

  setMuted(muted: boolean) {
    this.muted = muted
    if (muted) this.flush()
  }

  play(packet: Uint8Array<ArrayBuffer>) {
    if (this.muted || document.hidden || packet.length <= 8) return
    const data = new DataView(packet.buffer, packet.byteOffset, packet.length)
    const rate = data.getUint32(0, true), channels = data.getUint32(4, true)
    if (rate < 8000 || rate > 96000 || (channels !== 1 && channels !== 2)) return
    const frames = (packet.length - 8) / (channels * 2)
    if (!Number.isInteger(frames) || frames > 8192) return
    try {
      const ctx = this.open()
      if (!ctx || ctx.state !== 'running') return
      const buffer = ctx.createBuffer(channels, frames, rate)
      for (let c = 0; c < channels; c++) {
        const out = buffer.getChannelData(c)
        for (let i = 0; i < frames; i++) out[i] = data.getInt16(8 + 2 * (i * channels + c), true) / 32768
      }
      // Absorb short delivery jitter. Never replay a backlog after a network stall.
      const now = ctx.currentTime
      if (this.cursor > now + 0.25) this.flush()
      if (this.cursor <= now) this.cursor = now + (this.cursor && now - this.cursor < 0.1 ? 0.035 : 0.1)
      const source = ctx.createBufferSource()
      source.buffer = buffer
      source.connect(ctx.destination)
      source.onended = () => this.scheduled.delete(source)
      source.start(this.cursor)
      this.scheduled.add(source)
      this.cursor += buffer.duration
    } catch {
      // An unavailable output device must not interrupt video decoding.
      this.onBlocked(true)
    }
  }

  flush() {
    for (const source of this.scheduled) source.stop()
    this.scheduled.clear()
    this.cursor = 0
  }

  close() {
    this.flush()
    if (this.context) {
      this.context.onstatechange = null
      void this.context.close().catch(() => {})
      this.context = undefined
    }
  }
}
