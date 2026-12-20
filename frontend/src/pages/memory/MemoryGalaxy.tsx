import { useEffect, useRef, useState } from 'react'
import { defaultAgentAvatar } from '../../components/defaultAgentAvatar'
import { AppIcon } from '../../components/AppIcon'
import { hashId, type Pt } from '../../components/graphLayout'
import { types, type GalaxyGraph, type GalaxyNode } from './galaxyModel'

type Props = {
  graph: GalaxyGraph
  active: string | null
  onPick: (node: GalaxyNode | null) => void
}
const camera = () => ({ yaw: 0, pitch: 0, zoom: 1, x: 0, y: 0 })
type Camera = ReturnType<typeof camera>
type Dot = Pt & { node: GalaxyNode; z: number; r: number; color: string }
type Rect = { x: number; y: number; w: number; h: number }
const intersects = (a: Rect, b: Rect) => a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h
const short = (value: string, max = 9) => {
  const chars = Array.from(value.replace(/\s+/g, ' ').trim().slice(0, 80))
  return chars.length > max ? chars.slice(0, max).join('') + '…' : chars.join('')
}

function zoom(c: Camera, ratio: number, x = 0, y = 0) {
  const next = Math.min(24, Math.max(.35, c.zoom * ratio))
  c.x = x + (c.x - x) * next / c.zoom
  c.y = y + (c.y - y) * next / c.zoom
  c.zoom = next
}

export default function MemoryGalaxy({ graph, active, onPick }: Props) {
  const canvas = useRef<HTMLCanvasElement>(null)
  const view = useRef(camera())
  const selected = useRef(active)
  const choose = useRef(onPick)
  const draw = useRef(() => {})
  const [paused, setPaused] = useState(() => window.matchMedia('(prefers-reduced-motion: reduce)').matches)
  const [failure, setFailure] = useState(false)
  const [tip, setTip] = useState<{ title: string; meta: string; x: number; y: number } | null>(null)
  const animate = useRef(!paused)
  useEffect(() => {
    selected.current = active
    choose.current = onPick
    animate.current = !paused && !active
    draw.current()
  }, [active, onPick, paused])

  useEffect(() => {
    const el = canvas.current!
    const ctx = el.getContext('2d')
    if (!ctx) { setFailure(true); return }
    let width = 0, height = 0, span = 1, frame = 0, previous = 0
    let dots: Dot[] = [], base: Pt[] = []
    let hover: Dot | undefined
    const { nodes, links } = graph
    const index = new Map(nodes.map((node, i) => [node.id, i]))
    const edges = links.map(l => ({ ...l, a: index.get(l.from)!, b: index.get(l.to)! }))
    const degrees = new Uint32Array(nodes.length)
    for (const { a, b } of edges) { degrees[a]++; degrees[b]++ }
    const ranking = nodes.map((_, i) => i).sort((a, b) => degrees[b] - degrees[a])
    const images = new Map<string, HTMLImageElement>()
    for (const node of nodes) if (node.kind === 'agent' && node.ref !== 'shared') {
      const img = new Image()
      img.onload = redraw
      img.src = node.avatar?.startsWith('data:image/') ? node.avatar : defaultAgentAvatar(node.ref)
      images.set(node.id, img)
    }
    const style = getComputedStyle(el)
    const token = (k: string) => style.getPropertyValue(k).trim()
    const fill = (x: number, y: number, radius: number) => {
      ctx.beginPath()
      ctx.arc(x, y, radius, 0, Math.PI * 2)
      ctx.fill()
    }
    const pointers = new Map<number, Pt>()
    function paint(now: number) {
      frame = 0
      if (!base.length || !width || !height || document.hidden || !ctx) return
      const c = view.current
      const playing = animate.current && !hover && !pointers.size && nodes.length > 1
      if (playing) {
        // A slight oscillation keeps labels readable while the user can freely orbit in 3D.
        redraw()
        if (now - previous < (nodes.length >= 1500 ? 95 : 32)) return
        c.yaw += .000036 * Math.min(100, now - previous) * Math.cos(now / 6500)
        previous = now
      } else previous = now
      ctx.clearRect(0, 0, width, height)
      const fg = token('--sl-fg'), muted = token('--sl-muted'), bg = token('--sl-bg')
      const colors = { conversation: token('--mg-conversation'), long: token('--mg-long'), short: token('--mg-short'), entity: token('--mg-entity'),
        agent: fg, session: muted, task: muted }
      const sy = Math.sin(c.yaw), cy = Math.cos(c.yaw), sx = Math.sin(c.pitch), cx = Math.cos(c.pitch)
      const scale = Math.max(50, Math.min(width - 92, height - 134)) * .5 * c.zoom / span
      const size = Math.max(.27, Math.min(1, 6 / Math.sqrt(nodes.length))) * Math.min(1.7, Math.sqrt(c.zoom))
      const focus = hover?.node.id ?? selected.current
      const near = new Set<string>()
      dots.forEach((p, i) => {
        const x = base[i].x * cy + p.z * sy, z = p.z * cy - base[i].x * sy
        const depth = (base[i].y * sx + z * cx) / span
        p.x = width / 2 + c.x + x * scale
        p.y = height / 2 + c.y + (base[i].y * cx - z * sx) * scale
        p.color = colors[p.node.kind]
        p.r = (p.node.kind === 'agent' ? 13 : p.node.kind === 'session' || p.node.kind === 'task' ? 4.5
          : 5.4 + Math.min(4, degrees[i] * .7)) * size * (1 + depth * .17) + (p.node.id === focus ? 2 : 0)
      })
      for (const edge of edges) {
        const a = dots[edge.a], b = dots[edge.b]
        const lit = edge.from === focus || edge.to === focus
        if (lit) { near.add(edge.from); near.add(edge.to) }
        const context = edge.kind === 'context'
        ctx.globalAlpha = lit ? .92 : focus ? .09 : context ? .52 : .67
        ctx.lineWidth = lit ? 1.65 : context ? 1 : 1.25
        ctx.strokeStyle = ctx.fillStyle = context ? muted : edge.kind === 'knowledge' ? colors.entity : a.color
        ctx.setLineDash(context ? [3, 3] : [])
        ctx.beginPath()
        if (a === b) ctx.arc(a.x + a.r, a.y - a.r, a.r * 1.6, 0, Math.PI * 2)
        else { ctx.moveTo(a.x, a.y); ctx.lineTo(b.x, b.y) }
        ctx.stroke()
        if (!context && a !== b && (lit || edge.kind === 'knowledge')) {
          const t = Math.atan2(b.y - a.y, b.x - a.x)
          ctx.save()
          ctx.translate(b.x, b.y); ctx.rotate(t)
          ctx.beginPath(); ctx.moveTo(-b.r - 1, 0); ctx.lineTo(-b.r - 7, -3); ctx.lineTo(-b.r - 7, 3); ctx.fill()
          ctx.restore()
        }
      }
      ctx.setLineDash([])
      const occupied: Rect[] = [
        { x: 0, y: 0, w: width, h: 41 },
        { x: 0, y: height - 50, w: width, h: 50 },
      ]
      const inView = (p: Pt) => p.x >= -20 && p.y >= -20 && p.x < width + 20 && p.y < height + 20
      for (const p of dots) {
        if (!inView(p)) continue
        const { node, color, r, x, y } = p
        const current = focus === node.id, dim = focus && !current && !near.has(node.id)
        const inactive = node.kind === 'short' && node.state !== '进行中' && node.state !== '蒸馏中'
        if (!dim && r >= 3) {
          ctx.globalAlpha = current ? .21 : .105
          ctx.fillStyle = color
          fill(x, y, r * (current ? 2.2 : 1.65))
        }
        ctx.globalAlpha = dim ? .24 : 1
        ctx.fillStyle = bg; fill(x, y, r + 1)
        ctx.fillStyle = color; fill(x, y, r)
        if (inactive) { ctx.fillStyle = bg; fill(x, y, r * .55) }
        if (node.kind === 'agent' && r >= 8) {
          const img = images.get(node.id)
          if (img?.naturalWidth) {
            ctx.save(); ctx.beginPath(); ctx.arc(x, y, r, 0, Math.PI * 2); ctx.clip()
            ctx.fillStyle = bg; fill(x, y, r)
            ctx.drawImage(img, x - r, y - r, 2 * r, 2 * r); ctx.restore()
          } else {
            ctx.font = '600 11px system-ui'; ctx.fillStyle = bg; ctx.textAlign = 'center'
            ctx.fillText(Array.from(node.title)[0] ?? '', x, y + 4)
          }
        }
        const due = 'due' in node && node.due
        if (current || due) {
          ctx.strokeStyle = due ? token('--mg-due') : color; ctx.lineWidth = 1.6
          ctx.beginPath(); ctx.arc(x, y, r + 3, 0, Math.PI * 2); ctx.stroke()
        }
        if (nodes.length < 600) occupied.push({ x: x - r - 2, y: y - r - 2, w: r * 2 + 4, h: r * 2 + 4 })
      }
      ctx.globalAlpha = 1
      const label = (text: string, x: number, y: number, color: string, strong = false) => {
        ctx.font = (strong ? '600 12px' : '500 11.5px') + ' system-ui, sans-serif'
        const w = ctx.measureText(text).width + 8, h = 18
        const rect = { x: x - w / 2, y: y - h / 2, w, h }
        if (rect.x < 2 || rect.y < 2 || rect.x + w > width - 2 || rect.y + h > height - 2 || occupied.some(o => intersects(o, rect))) return false
        occupied.push(rect)
        ctx.textAlign = 'center'; ctx.lineJoin = 'round'; ctx.lineWidth = 4; ctx.strokeStyle = bg
        ctx.strokeText(text, x, y + 4); ctx.fillStyle = color; ctx.fillText(text, x, y + 4)
        return true
      }
      if (focus || nodes.length < 40) for (const e of edges) {
        if (focus ? e.from !== focus && e.to !== focus : e.kind !== 'knowledge') continue
        if (e.kind === 'context') continue
        const a = dots[e.a], b = dots[e.b]
        label(short(e.label), (a.x + b.x) / 2, (a.y + b.y) / 2, muted)
      }
      let left = Math.min(65, Math.max(5, Math.floor(width * height / 14900)))
      for (const i of ranking) {
        if (!left) break
        const p = dots[i], { node, r, x, y } = p
        if (!inView(p) || (focus && node.id !== focus && !near.has(node.id))) continue
        const primary = node.kind === 'agent' || node.kind === 'entity' || node.id === focus
        const text = short(node.title, primary ? 10 : 7)
        if (label(text, x, y + r + 14, primary ? fg : muted, primary)
          || label(text, x, y - r - 14, primary ? fg : muted, primary)) left--
      }
    }
    function redraw() { if (!frame) frame = requestAnimationFrame(paint) }
    draw.current = redraw
    const resize = new ResizeObserver(() => {
      const dpr = Math.min(2, window.devicePixelRatio || 1)
      width = el.clientWidth; height = el.clientHeight
      el.width = width * dpr; el.height = height * dpr
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0)
      redraw()
    })
    resize.observe(el)
    const theme = new MutationObserver(redraw)
    theme.observe(document.documentElement, { attributes: true, attributeFilter: ['data-scheme'] })
    document.addEventListener('visibilitychange', redraw)
    const layout = new Worker(new URL('./galaxyLayout.worker.ts', import.meta.url), { type: 'module' })
    layout.onmessage = (event: MessageEvent<Pt[]>) => {
      base = event.data
      let minX = Infinity, minY = Infinity, maxX = -Infinity, maxY = -Infinity
      for (const p of base) {
        minX = Math.min(minX, p.x); maxX = Math.max(maxX, p.x)
        minY = Math.min(minY, p.y); maxY = Math.max(maxY, p.y)
      }
      span = Math.max(60, (maxX - minX) / 2, (maxY - minY) / 2)
      dots = base.map((p, i) => {
        p.x -= (maxX + minX) / 2; p.y -= (maxY + minY) / 2
        const node = nodes[i]
        return { ...p, node, r: 1, color: '', z: (hashId(node.id) / 50000 - 1) * span * .42 }
      })
      view.current = camera()
      setTip(null); setFailure(false)
      redraw()
    }
    layout.onerror = () => setFailure(true)
    layout.postMessage({ nodes: nodes.map(({ id }) => ({ id })), links: links.map(({ from, to }) => ({ from, to })) })
    const hit = (x: number, y: number) => {
      let best: Dot | undefined, distance = Infinity
      for (const dot of dots) {
        const d = Math.hypot(x - dot.x, y - dot.y)
        if (d < distance && d < Math.max(10, dot.r + 4)) { distance = d; best = dot }
      }
      return best
    }
    let start: Pt | undefined, dragged = false
    const down = (e: PointerEvent) => {
      el.setPointerCapture(e.pointerId)
      start = { x: e.clientX, y: e.clientY }
      pointers.set(e.pointerId, start)
      dragged = pointers.size > 1
      leave()
    }
    const move = (e: PointerEvent) => {
      const prev = pointers.get(e.pointerId)
      if (!prev) {
        const p = hit(e.offsetX, e.offsetY)
        el.style.cursor = p ? 'pointer' : 'grab'
        if (hover === p) return
        hover = p
        const n = p?.node
        setTip(p && n ? { title: n.title, meta: 'subtitle' in n ? [types[n.kind], n.subtitle, n.state].filter(Boolean).join(' · ')
          : n.kind === 'agent' ? '点击筛选智能体' : n.ref, x: Math.max(6, Math.min(width - 220, p.x + 12)), y: Math.max(6, Math.min(height - 100, p.y + 16)) } : null)
        redraw()
        return
      }
      const next = { x: e.clientX, y: e.clientY }
      if (!start || Math.hypot(next.x - start.x, next.y - start.y) > 4) dragged = true
      if (!dragged) return
      const c = view.current, dx = next.x - prev.x, dy = next.y - prev.y
      const other = [...pointers].find(([id]) => id !== e.pointerId)?.[1]
      if (other) {
        const dist = (p: Pt) => Math.max(1, Math.hypot(p.x - other.x, p.y - other.y))
        zoom(c, dist(next) / dist(prev)); c.x += dx / 2; c.y += dy / 2
      } else if (e.shiftKey || c.zoom > 1.05) { c.x += dx; c.y += dy }
      else { c.yaw += dx * .009; c.pitch -= dy * .009 }
      pointers.set(e.pointerId, next)
      el.style.cursor = 'grabbing'
      redraw()
    }
    function leave() { hover = undefined; setTip(null); redraw() }
    const up = (e: PointerEvent) => {
      if (!pointers.delete(e.pointerId)) return
      if (!dragged && e.type === 'pointerup') choose.current(hit(e.offsetX, e.offsetY)?.node ?? null)
      el.style.cursor = 'grab'; redraw()
    }
    const wheel = (e: WheelEvent) => {
      e.preventDefault(); leave()
      zoom(view.current, Math.exp(-e.deltaY * .0015), e.offsetX - width / 2, e.offsetY - height / 2)
    }
    el.addEventListener('pointerdown', down); el.addEventListener('pointermove', move)
    el.addEventListener('pointerup', up); el.addEventListener('pointercancel', up)
    el.addEventListener('pointerleave', leave); el.addEventListener('wheel', wheel, { passive: false })
    return () => {
      layout.terminate(); resize.disconnect(); theme.disconnect()
      images.forEach(img => { img.onload = null })
      cancelAnimationFrame(frame)
      document.removeEventListener('visibilitychange', redraw)
      el.removeEventListener('pointerdown', down); el.removeEventListener('pointermove', move)
      el.removeEventListener('pointerup', up); el.removeEventListener('pointercancel', up)
      el.removeEventListener('pointerleave', leave); el.removeEventListener('wheel', wheel)
    }
  }, [graph])
  function adjust(ratio: number) {
    if (ratio) zoom(view.current, ratio)
    else view.current = camera()
    draw.current()
  }
  return <>
    <canvas ref={canvas} data-nodes={graph.nodes.length} data-links={graph.links.length} aria-label="记忆星云，拖动旋转，缩放后拖动平移。可通过索引查看节点。" />
    {failure && <p className="mg-empty" role="alert">星云绘制失败，请使用条目索引。</p>}
    {tip && <div className="mg-tip" style={{ left: tip.x, top: tip.y }}><strong>{tip.title}</strong><span>{tip.meta}</span></div>}
    <div className="mg-tools" role="group" aria-label="星云视图控制">
      <button aria-label="暂停星云动画" aria-pressed={paused} title={paused ? '播放动画' : '暂停动画'} onClick={() => setPaused(v => !v)}><AppIcon name={paused ? 'play' : 'pause'} /></button>
      <button aria-label="缩小星云" title="缩小" onClick={() => adjust(.8)}><AppIcon name="minimize" /></button>
      <button aria-label="放大星云" title="放大" onClick={() => adjust(1.25)}><AppIcon name="plus" /></button>
      <button aria-label="重置星云视角" title="重置视角" onClick={() => adjust(0)}><AppIcon name="center" /></button>
    </div>
  </>
}
