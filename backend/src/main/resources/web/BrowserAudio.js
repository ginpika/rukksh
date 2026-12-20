// Runs in a Chromium isolated world. Read only page media, never live input streams.
(() => {
  if (window !== top || typeof rukkshAudioPacket !== 'function') return
  globalThis.stopRukkshAudio?.()
  rukkshAudioPacket('ready')
  if (typeof MediaStreamTrackProcessor !== 'function') return

  let current
  const retryAfter = new WeakMap()
  const audible = el => el.isConnected && !el.srcObject && el.readyState >= 2 &&
    !el.paused && !el.ended && !el.muted && el.volume > 0

  // Little-endian rate, channel count, then interleaved signed 16-bit PCM.
  function publish(data, volume) {
    const frames = data.numberOfFrames, channels = Math.min(2, data.numberOfChannels)
    if (!frames || !channels || frames > 8192) return
    const bytes = new Uint8Array(8 + frames * channels * 2)
    const view = new DataView(bytes.buffer)
    view.setUint32(0, data.sampleRate, true)
    view.setUint32(4, channels, true)
    const samples = new Float32Array(frames)
    for (let c = 0; c < channels; c++) {
      data.copyTo(samples, { planeIndex: c, format: 'f32-planar' })
      for (let i = 0; i < frames; i++) {
        const sample = Math.max(-1, Math.min(1, samples[i] * volume))
        view.setInt16(8 + (i * channels + c) * 2, Math.round(sample * 32767), true)
      }
    }
    rukkshAudioPacket(bytes.toBase64?.() ?? btoa(String.fromCharCode(...bytes)))
  }

  function release() {
    if (!current) return
    const { reader, track } = current
    current = undefined
    reader.cancel().catch(() => {})
    track.stop()
  }

  async function pump(source) {
    try {
      while (source === current) {
        const { value, done } = await source.reader.read()
        if (done) break
        try {
          if (source !== current || !audible(source.el)) break
          publish(value, source.el.volume)
        } finally { value.close() }
      }
    } catch {
      retryAfter.set(source.el, performance.now() + 3000)
    } finally {
      if (source === current) release()
    }
  }

  function select() {
    if (current && audible(current.el) && current.track.readyState === 'live') return
    release()
    for (const el of document.querySelectorAll('video, audio')) {
      if (!audible(el) || retryAfter.get(el) > performance.now()) continue
      let stream
      try {
        stream = el.captureStream()
        const track = stream.getAudioTracks()[0]
        if (track) {
          // A busy player can block its document thread while the audio track keeps advancing.
          const processor = new MediaStreamTrackProcessor({ track, maxBufferSize: 10 })
          current = { el, track, reader: processor.readable.getReader() }
          void pump(current)
          return
        }
      } catch {
        // Cross-origin and protected media may disallow capture.
      } finally {
        stream?.getTracks().forEach(track => { if (track !== current?.track) track.stop() })
      }
      retryAfter.set(el, performance.now() + 3000)
    }
  }

  const events = ['playing', 'volumechange', 'pause', 'emptied']
  for (const event of events) document.addEventListener(event, select, true)
  const timer = setInterval(select, 500)
  globalThis.stopRukkshAudio = () => {
    clearInterval(timer)
    for (const event of events) document.removeEventListener(event, select, true)
    release()
  }
  select()
})()
