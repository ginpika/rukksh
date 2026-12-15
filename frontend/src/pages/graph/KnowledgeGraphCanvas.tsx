import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import type { GraphEdge, GraphNode } from '../../api/client'
import { AppIcon } from '../../components/AppIcon'
import {
  forceLayout,
  PHYS_ALPHA_MIN,
  physicsTick,
  type PhysicsState,
  type Pt,
} from '../../components/graphLayout'
import { edgeKey, edgeSlots, topologyKey, type GraphSel } from '../../components/graphRendering'
import { normalizeType } from './graphModel'

type Props = {
  nodes: GraphNode[]
  edges: GraphEdge[]
  centerId: string | null
  selected: GraphSel | null
  hoveredNodeId: string | null
  typeColors: Map<string, string>
  physics: boolean
  fitOnUpdate: boolean
  onTogglePhysics: () => void
  onSelect: (sel: GraphSel | null) => void
  onExpand: (id: string) => void
}

type Camera = { x: number; y: number; zoom: number }
type Rect = { x: number; y: number; w: number; h: number }
type ScreenNode = {
  node: GraphNode
  x: number
  y: number
  r: number
  color: string
  degree: number
}
type ScreenEdge = {
  edge: GraphEdge
  key: string
  ax: number
  ay: number
  cx: number
  cy: number
  bx: number
  by: number
  isLoop: boolean
  loopHeight: number
  labelX: number
  labelY: number
  sourceColor: string
}
type HoverTarget =
  | { kind: 'node'; id: string }
  | { kind: 'edge'; key: string }
  | null

const intersects = (a: Rect, b: Rect) =>
  a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h

function shortText(value: string, max = 11): string {
  const chars = Array.from(value.replace(/\s+/g, ' ').trim().slice(0, 80))
  return chars.length > max ? chars.slice(0, max).join('') + '…' : chars.join('')
}

function zoomCamera(cam: Camera, ratio: number, anchorX = 0, anchorY = 0) {
  const next = Math.min(8, Math.max(0.22, cam.zoom * ratio))
  cam.x = anchorX + ((cam.x - anchorX) * next) / cam.zoom
  cam.y = anchorY + ((cam.y - anchorY) * next) / cam.zoom
  cam.zoom = next
}

function pointToQuadDistance(px: number, py: number, e: ScreenEdge): number {
  let best = Infinity
  if (e.isLoop) {
    const h = e.loopHeight
    const sx = e.ax
    const sy = e.ay
    const c1x = e.cx - h
    const c1y = e.cy - h * 2
    const c2x = e.cx + h
    const c2y = e.cy - h * 2
    const ex = e.bx
    const ey = e.by
    const steps = 16
    for (let i = 0; i <= steps; i++) {
      const t = i / steps
      const mt = 1 - t
      const x = mt ** 3 * sx + 3 * mt ** 2 * t * c1x + 3 * mt * t ** 2 * c2x + t ** 3 * ex
      const y = mt ** 3 * sy + 3 * mt ** 2 * t * c1y + 3 * mt * t ** 2 * c2y + t ** 3 * ey
      const d = Math.hypot(px - x, py - y)
      if (d < best) best = d
    }
    return best
  }
  const steps = 14
  for (let i = 0; i <= steps; i++) {
    const t = i / steps
    const mt = 1 - t
    const x = mt * mt * e.ax + 2 * mt * t * e.cx + t * t * e.bx
    const y = mt * mt * e.ay + 2 * mt * t * e.cy + t * t * e.by
    const d = Math.hypot(px - x, py - y)
    if (d < best) best = d
  }
  return best
}

export default function KnowledgeGraphCanvas({
  nodes,
  edges,
  centerId,
  selected,
  hoveredNodeId,
  typeColors,
  physics,
  fitOnUpdate,
  onTogglePhysics,
  onSelect,
  onExpand,
}: Props) {
  const canvasRef = useRef<HTMLCanvasElement>(null)
  const viewRef = useRef<Camera>({ x: 0, y: 0, zoom: 1 })
  const simRef = useRef<PhysicsState & { running: boolean; raf: number }>({
    pos: new Map(),
    vel: new Map(),
    alpha: 0,
    running: false,
    raf: 0,
  })
  const screenNodesRef = useRef<ScreenNode[]>([])
  const screenEdgesRef = useRef<ScreenEdge[]>([])
  const sizeRef = useRef({ w: 0, h: 0 })
  const hoverRef = useRef<HoverTarget>(null)
  const layoutKeyRef = useRef({ topology: '', centerId: null as string | null })
  const drawRef = useRef<() => void>(() => {})
  const fitRef = useRef<() => void>(() => {})

  const topology = topologyKey(nodes, edges)

  // Keep latest props available to imperative canvas event handlers without tearing down listeners.
  const propsRef = useRef({
    nodes,
    edges,
    centerId,
    selected,
    hoveredNodeId,
    typeColors,
    physics,
    fitOnUpdate,
    topology,
    onSelect,
    onExpand,
  })
  useLayoutEffect(() => {
    propsRef.current = {
      nodes,
      edges,
      centerId,
      selected,
      hoveredNodeId,
      typeColors,
      physics,
      fitOnUpdate,
      topology,
      onSelect,
      onExpand,
    }
  })

  const [failure, setFailure] = useState(false)
  const [tipState, setTipState] = useState<{
    topology: string
    title: string
    meta: string
    x: number
    y: number
  } | null>(null)
  const tip = tipState && tipState.topology === topology ? tipState : null

  // Fit world positions into the visible safe frame (keeping top legend & bottom tools clear).
  useLayoutEffect(() => {
    fitRef.current = () => {
      const { w, h } = sizeRef.current
      const curNodes = propsRef.current.nodes
      if (!w || !h || curNodes.length === 0) return
      const pos = simRef.current.pos
      if (curNodes.length === 1) {
        const p = pos.get(curNodes[0].id) ?? { x: 0, y: 0 }
        viewRef.current = { x: -p.x, y: -p.y, zoom: 1 }
        drawRef.current()
        return
      }
      let minX = Infinity
      let minY = Infinity
      let maxX = -Infinity
      let maxY = -Infinity
      for (const n of curNodes) {
        const p = pos.get(n.id)
        if (!p) continue
        minX = Math.min(minX, p.x)
        maxX = Math.max(maxX, p.x)
        minY = Math.min(minY, p.y)
        maxY = Math.max(maxY, p.y)
      }
      if (!Number.isFinite(minX)) return
      const padX = Math.max(54, w * 0.13)
      const padTop = w < 420 ? 82 : 68
      const padBottom = 74
      const availW = Math.max(80, w - padX * 2)
      const availH = Math.max(80, h - padTop - padBottom)
      const spanX = Math.max(80, maxX - minX + 90)
      const spanY = Math.max(80, maxY - minY + 90)
      const zoom = Math.min(2.1, Math.max(0.32, Math.min(availW / spanX, availH / spanY)))
      const cx = (minX + maxX) / 2
      const cy = (minY + maxY) / 2
      const offsetY = (padTop - padBottom) / 2
      viewRef.current = {
        x: -cx * zoom,
        y: -cy * zoom + offsetY,
        zoom,
      }
      drawRef.current()
    }
  }, [])

  // Set up canvas context, ResizeObserver, theme MutationObserver, and pointer/wheel handlers once.
  useEffect(() => {
    const el = canvasRef.current
    if (!el) return
    const ctx = el.getContext('2d')
    if (!ctx) {
      setFailure(true)
      return
    }

    const sim = simRef.current
    let paintRaf = 0
    const style = getComputedStyle(el)
    const token = (k: string) => style.getPropertyValue(k).trim()

    const fillCircle = (x: number, y: number, r: number) => {
      ctx.beginPath()
      ctx.arc(x, y, r, 0, Math.PI * 2)
      ctx.fill()
    }

    function paint() {
      paintRaf = 0
      if (!ctx || document.hidden) return
      const { w: width, h: height } = sizeRef.current
      if (!width || !height) return

      const {
        nodes: curNodes,
        edges: curEdges,
        centerId: curCenterId,
        selected: curSelected,
        hoveredNodeId: extHoverId,
        typeColors: colorsMap,
      } = propsRef.current

      ctx.clearRect(0, 0, width, height)
      if (curNodes.length === 0) {
        screenNodesRef.current = []
        screenEdgesRef.current = []
        return
      }

      const fg = token('--sl-fg') || '#1f2328'
      const muted = token('--sl-muted') || '#656d76'
      const bg = token('--sl-bg') || '#ffffff'
      const fallbackColor = token('--kg-entity') || '#9463ce'
      const cam = viewRef.current
      const pos = simRef.current.pos

      const degrees = new Map<string, number>()
      for (const e of curEdges) {
        degrees.set(e.from, (degrees.get(e.from) ?? 0) + 1)
        degrees.set(e.to, (degrees.get(e.to) ?? 0) + 1)
      }

      const hoverTarget = hoverRef.current
      const focusNodeId =
        extHoverId
        ?? (hoverTarget?.kind === 'node' ? hoverTarget.id : null)
        ?? (curSelected?.kind === 'node' ? curSelected.id : null)
      const focusEdgeKey =
        !extHoverId && hoverTarget?.kind === 'edge'
          ? hoverTarget.key
          : !extHoverId && !hoverTarget && curSelected?.kind === 'edge'
            ? curSelected.key
            : null
      const hasFocus = focusNodeId !== null || focusEdgeKey !== null

      const nearNodes = new Set<string>()
      if (focusNodeId) nearNodes.add(focusNodeId)
      const zoomScale = Math.min(1.5, Math.max(0.75, Math.pow(cam.zoom, 0.28)))

      const nodeMap = new Map<string, ScreenNode>()
      const sNodes: ScreenNode[] = []
      for (const node of curNodes) {
        const wp = pos.get(node.id)
        if (!wp) continue
        const deg = degrees.get(node.id) ?? 0
        const isCenter = node.id === curCenterId
        const isFocused = node.id === focusNodeId
        const isAnchor = normalizeType(node.type) === 'ANCHOR'
        const baseR = (isAnchor ? 7.2 : 6.2) + Math.min(4.8, deg * 0.72)
        const r = baseR * zoomScale + (isCenter ? 1.5 : 0) + (isFocused ? 1.8 : 0)
        const sn: ScreenNode = {
          node,
          x: width / 2 + cam.x + wp.x * cam.zoom,
          y: height / 2 + cam.y + wp.y * cam.zoom,
          r,
          color: colorsMap.get(normalizeType(node.type)) ?? fallbackColor,
          degree: deg,
        }
        sNodes.push(sn)
        nodeMap.set(node.id, sn)
      }

      // Compute edge geometry and lit/adjacent sets.
      const slots = edgeSlots(curEdges)
      const sEdges: ScreenEdge[] = []
      for (const edge of curEdges) {
        const a = nodeMap.get(edge.from)
        const b = nodeMap.get(edge.to)
        if (!a || !b) continue
        const key = edgeKey(edge)
        const slot = slots.get(key) ?? { index: 0, count: 1 }
        const lit =
          focusEdgeKey === key
          || (focusNodeId !== null && (edge.from === focusNodeId || edge.to === focusNodeId))
        if (lit) {
          nearNodes.add(edge.from)
          nearNodes.add(edge.to)
        }

        if (edge.from === edge.to) {
          const loopHeight = Math.max(a.r + 22, 28) + slot.index * 16
          const sx = a.x - a.r * 0.72
          const sy = a.y - a.r * 0.72
          const ex = a.x + a.r * 0.72
          const ey = a.y - a.r * 0.72
          sEdges.push({
            edge,
            key,
            ax: sx,
            ay: sy,
            cx: a.x,
            cy: a.y,
            bx: ex,
            by: ey,
            isLoop: true,
            loopHeight,
            labelX: a.x,
            labelY: sy * 0.25 + (a.y - loopHeight * 2) * 0.75 - 6,
            sourceColor: a.color,
          })
          continue
        }

        const dx = b.x - a.x
        const dy = b.y - a.y
        const dist = Math.hypot(dx, dy)
        const direction = edge.from < edge.to ? 1 : -1
        const curveOffset =
          slot.count > 1
            ? (slot.index - (slot.count - 1) / 2) * Math.min(54, Math.max(24, dist * 0.24)) * direction
            : 0
        const cx = (a.x + b.x) / 2 - (dist ? (dy / dist) * curveOffset : 0)
        const cy = (a.y + b.y) / 2 + (dist ? (dx / dist) * curveOffset : 0)

        const trimPoint = (p: ScreenNode, radius: number) => {
          const d = Math.hypot(cx - p.x, cy - p.y)
          const k = d > 0 ? Math.min(radius, dist / 3) / d : 0
          return { x: p.x + (cx - p.x) * k, y: p.y + (cy - p.y) * k }
        }
        const start = trimPoint(a, a.r + 1)
        const end = trimPoint(b, b.r + 1)

        sEdges.push({
          edge,
          key,
          ax: start.x,
          ay: start.y,
          cx,
          cy,
          bx: end.x,
          by: end.y,
          isLoop: false,
          loopHeight: 0,
          labelX: (start.x + 2 * cx + end.x) / 4,
          labelY: (start.y + 2 * cy + end.y) / 4,
          sourceColor: a.color,
        })
      }

      screenNodesRef.current = sNodes
      screenEdgesRef.current = sEdges

      // Draw edges (unfocused first, then focused edges crisp on top).
      const drawEdge = (se: ScreenEdge, lit: boolean) => {
        ctx.globalAlpha = lit ? 0.92 : hasFocus ? 0.1 : 0.58
        ctx.lineWidth = lit ? 1.75 : 1.2
        ctx.strokeStyle = ctx.fillStyle = se.sourceColor

        ctx.beginPath()
        if (se.isLoop) {
          const h = se.loopHeight
          ctx.moveTo(se.ax, se.ay)
          ctx.bezierCurveTo(se.cx - h, se.cy - h * 2, se.cx + h, se.cy - h * 2, se.bx, se.by)
          ctx.stroke()
          // Arrowhead entering node at top-right of self-loop.
          const angle = Math.atan2(se.by - (se.cy - h * 2), se.bx - (se.cx + h))
          ctx.save()
          ctx.translate(se.bx, se.by)
          ctx.rotate(angle)
          ctx.beginPath()
          ctx.moveTo(0, 0)
          ctx.lineTo(-6.5, -2.8)
          ctx.lineTo(-6.5, 2.8)
          ctx.closePath()
          ctx.fill()
          ctx.restore()
          return
        }

        ctx.moveTo(se.ax, se.ay)
        ctx.quadraticCurveTo(se.cx, se.cy, se.bx, se.by)
        ctx.stroke()

        const angle = Math.atan2(se.by - se.cy, se.bx - se.cx)
        ctx.save()
        ctx.translate(se.bx, se.by)
        ctx.rotate(angle)
        ctx.beginPath()
        ctx.moveTo(0, 0)
        ctx.lineTo(-6.5, -2.8)
        ctx.lineTo(-6.5, 2.8)
        ctx.closePath()
        ctx.fill()
        ctx.restore()
      }

      for (const se of sEdges) {
        const lit =
          focusEdgeKey === se.key
          || (focusNodeId !== null && (se.edge.from === focusNodeId || se.edge.to === focusNodeId))
        if (!lit) drawEdge(se, false)
      }
      for (const se of sEdges) {
        const lit =
          focusEdgeKey === se.key
          || (focusNodeId !== null && (se.edge.from === focusNodeId || se.edge.to === focusNodeId))
        if (lit) drawEdge(se, true)
      }

      // Label collision rects (keep top legend and bottom tools/footer completely clean).
      const occupied: Rect[] = [
        { x: 0, y: 0, w: width, h: 44 },
        { x: 0, y: height - 54, w: width, h: 54 },
      ]
      const inView = (x: number, y: number) =>
        x >= -24 && y >= -24 && x < width + 24 && y < height + 24

      // Draw nodes with Memory Nebula's signature soft luminous aura + bg cutout + delicate focus ring.
      for (const sn of sNodes) {
        if (!inView(sn.x, sn.y)) continue
        const { node, color, r, x, y } = sn
        const isCurrent = node.id === focusNodeId
        const isCenter = node.id === curCenterId
        const isAnchor = normalizeType(node.type) === 'ANCHOR'
        const dim = hasFocus && !nearNodes.has(node.id)

        if (!dim && r >= 3) {
          ctx.globalAlpha = isCurrent ? 0.22 : isCenter ? 0.15 : 0.105
          ctx.fillStyle = color
          fillCircle(x, y, r * (isCurrent ? 2.25 : isCenter ? 1.9 : 1.65))
        }

        ctx.globalAlpha = dim ? 0.24 : 1
        ctx.fillStyle = bg
        fillCircle(x, y, r + 1.2)
        ctx.fillStyle = color
        fillCircle(x, y, r)

        if (isAnchor && r >= 5) {
          ctx.strokeStyle = bg
          ctx.lineWidth = 1.4
          ctx.beginPath()
          ctx.arc(x, y, r * 0.46, 0, Math.PI * 2)
          ctx.stroke()
        }

        if (isCurrent) {
          ctx.strokeStyle = color
          ctx.lineWidth = 1.7
          ctx.beginPath()
          ctx.arc(x, y, r + 3.2, 0, Math.PI * 2)
          ctx.stroke()
        } else if (isCenter) {
          ctx.globalAlpha = dim ? 0.22 : 0.62
          ctx.strokeStyle = color
          ctx.lineWidth = 1.35
          ctx.beginPath()
          ctx.arc(x, y, r + 4, 0, Math.PI * 2)
          ctx.stroke()
        }

        if (sNodes.length < 400) {
          occupied.push({ x: x - r - 2, y: y - r - 2, w: r * 2 + 4, h: r * 2 + 4 })
        }
      }

      ctx.globalAlpha = 1
      const drawLabel = (text: string, x: number, y: number, color: string, strong = false) => {
        ctx.font = (strong ? '600 12px' : '500 11.5px') + ' system-ui, -apple-system, sans-serif'
        const w = ctx.measureText(text).width + 8
        const h = 18
        const rect: Rect = { x: x - w / 2, y: y - h / 2, w, h }
        if (
          rect.x < 4
          || rect.y < 4
          || rect.x + w > width - 4
          || rect.y + h > height - 4
          || occupied.some(o => intersects(o, rect))
        ) {
          return false
        }
        occupied.push(rect)
        ctx.textAlign = 'center'
        ctx.lineJoin = 'round'
        ctx.lineWidth = 4
        ctx.strokeStyle = bg
        ctx.strokeText(text, x, y + 4)
        ctx.fillStyle = color
        ctx.fillText(text, x, y + 4)
        return true
      }

      // Draw edge predicate labels for lit edges, or all edges when graph is concise.
      const showAllPredicates = !hasFocus && sEdges.length <= 24
      for (const se of sEdges) {
        const lit =
          focusEdgeKey === se.key
          || (focusNodeId !== null && (se.edge.from === focusNodeId || se.edge.to === focusNodeId))
        if (!lit && !showAllPredicates) continue
        if (!inView(se.labelX, se.labelY)) continue
        drawLabel(shortText(se.edge.predicate, 10), se.labelX, se.labelY, lit ? fg : muted, focusEdgeKey === se.key)
      }

      // Draw node labels prioritized by focus > center > adjacent > degree.
      const ranked = [...sNodes].sort((a, b) => {
        const score = (sn: ScreenNode) =>
          (sn.node.id === focusNodeId ? 10000 : 0)
          + (sn.node.id === curCenterId ? 5000 : 0)
          + (nearNodes.has(sn.node.id) ? 1000 : 0)
          + sn.degree
        return score(b) - score(a)
      })
      let labelBudget = Math.min(72, Math.max(8, Math.floor((width * height) / 13500)))
      for (const sn of ranked) {
        if (!labelBudget) break
        if (!inView(sn.x, sn.y)) continue
        if (hasFocus && !nearNodes.has(sn.node.id)) continue
        const primary = sn.node.id === focusNodeId || sn.node.id === curCenterId
        const text = shortText(sn.node.name, primary ? 14 : 10)
        if (
          drawLabel(text, sn.x, sn.y + sn.r + 14, primary ? fg : muted, primary)
          || drawLabel(text, sn.x, sn.y - sn.r - 14, primary ? fg : muted, primary)
        ) {
          labelBudget--
        }
      }
    }

    function schedulePaint() {
      if (!paintRaf) paintRaf = requestAnimationFrame(paint)
    }
    drawRef.current = schedulePaint

    const resize = new ResizeObserver(() => {
      const dpr = Math.min(2, window.devicePixelRatio || 1)
      const w = el.clientWidth
      const h = el.clientHeight
      const hadSize = sizeRef.current.w > 0 && sizeRef.current.h > 0
      sizeRef.current = { w, h }
      el.width = w * dpr
      el.height = h * dpr
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0)
      if (!hadSize && w > 0 && h > 0 && simRef.current.pos.size > 0) {
        fitRef.current()
      } else {
        schedulePaint()
      }
    })
    resize.observe(el)

    const themeObserver = new MutationObserver(schedulePaint)
    themeObserver.observe(document.documentElement, {
      attributes: true,
      attributeFilter: ['data-scheme'],
    })
    document.addEventListener('visibilitychange', schedulePaint)

    // Hit testing helpers (nodes take precedence over edges).
    const hitNode = (x: number, y: number): ScreenNode | undefined => {
      let best: ScreenNode | undefined
      let bestDist = Infinity
      for (const sn of screenNodesRef.current) {
        const d = Math.hypot(x - sn.x, y - sn.y)
        if (d < bestDist && d < Math.max(12, sn.r + 5)) {
          bestDist = d
          best = sn
        }
      }
      return best
    }

    const hitEdge = (x: number, y: number): ScreenEdge | undefined => {
      let best: ScreenEdge | undefined
      let bestDist = 9.5
      for (const se of screenEdgesRef.current) {
        const d = pointToQuadDistance(x, y, se)
        if (d < bestDist) {
          bestDist = d
          best = se
        }
      }
      return best
    }

    const pointers = new Map<number, Pt>()
    let dragMode:
      | { kind: 'node'; id: string; startClient: Pt; originWorld: Pt; moved: boolean }
      | { kind: 'pan'; startClient: Pt; moved: boolean }
      | null = null
    let lastClick: { id: string; at: number; x: number; y: number } | null = null

    const startPhysicsIfEnabled = () => {
      if (!propsRef.current.physics) return
      const s = simRef.current
      s.alpha = Math.max(s.alpha, 0.35)
      if (s.running) return
      s.running = true
      const step = () => {
        const cur = simRef.current
        const fixedId = dragMode?.kind === 'node' ? dragMode.id : null
        const curNodes = propsRef.current.nodes
        const curEdges = propsRef.current.edges
        const moved = physicsTick(
          cur,
          curNodes.map(n => n.id),
          curEdges.map(e => ({ from: e.from, to: e.to })),
          { centerId: propsRef.current.centerId, fixedId },
        )
        cur.alpha *= 0.98
        schedulePaint()
        if (propsRef.current.physics && cur.alpha > PHYS_ALPHA_MIN && moved) {
          cur.raf = requestAnimationFrame(step)
        } else {
          cur.running = false
        }
      }
      s.raf = requestAnimationFrame(step)
    }

    const clearHover = () => {
      if (hoverRef.current !== null) {
        hoverRef.current = null
        setTipState(null)
        schedulePaint()
      }
    }

    const onPointerDown = (e: PointerEvent) => {
      if (e.button !== 0 && e.pointerType === 'mouse') return
      el.setPointerCapture(e.pointerId)
      const pt = { x: e.clientX, y: e.clientY }
      pointers.set(e.pointerId, pt)
      clearHover()

      if (pointers.size > 1) {
        dragMode = { kind: 'pan', startClient: pt, moved: true }
        return
      }

      const sn = hitNode(e.offsetX, e.offsetY)
      if (sn) {
        const originWorld = simRef.current.pos.get(sn.node.id)
        if (originWorld) {
          dragMode = {
            kind: 'node',
            id: sn.node.id,
            startClient: pt,
            originWorld: { ...originWorld },
            moved: false,
          }
          startPhysicsIfEnabled()
          return
        }
      }
      dragMode = { kind: 'pan', startClient: pt, moved: false }
    }

    const onPointerMove = (e: PointerEvent) => {
      const prev = pointers.get(e.pointerId)
      if (!prev) {
        const sn = hitNode(e.offsetX, e.offsetY)
        if (sn) {
          el.style.cursor = 'pointer'
          if (hoverRef.current?.kind !== 'node' || hoverRef.current.id !== sn.node.id) {
            hoverRef.current = { kind: 'node', id: sn.node.id }
            const { w, h } = sizeRef.current
            const isCenter = sn.node.id === propsRef.current.centerId
            setTipState({
              topology: propsRef.current.topology,
              title: sn.node.name,
              meta: [
                normalizeType(sn.node.type),
                `${sn.degree} 条关系`,
                isCenter ? '当前中心' : '',
              ].filter(Boolean).join(' · '),
              x: Math.max(8, Math.min(w - 224, sn.x + 14)),
              y: Math.max(8, Math.min(h - 92, sn.y + 16)),
            })
            schedulePaint()
          }
          return
        }

        const se = hitEdge(e.offsetX, e.offsetY)
        if (se) {
          el.style.cursor = 'pointer'
          if (hoverRef.current?.kind !== 'edge' || hoverRef.current.key !== se.key) {
            hoverRef.current = { kind: 'edge', key: se.key }
            const { w, h } = sizeRef.current
            const fromName = propsRef.current.nodes.find(n => n.id === se.edge.from)?.name ?? se.edge.from
            const toName = propsRef.current.nodes.find(n => n.id === se.edge.to)?.name ?? se.edge.to
            setTipState({
              topology: propsRef.current.topology,
              title: se.edge.predicate,
              meta: `${fromName} → ${toName}`,
              x: Math.max(8, Math.min(w - 224, e.offsetX + 14)),
              y: Math.max(8, Math.min(h - 92, e.offsetY + 16)),
            })
            schedulePaint()
          }
          return
        }

        el.style.cursor = 'grab'
        clearHover()
        return
      }

      const next = { x: e.clientX, y: e.clientY }
      const dx = next.x - prev.x
      const dy = next.y - prev.y
      const other = [...pointers].find(([id]) => id !== e.pointerId)?.[1]

      if (other) {
        const dist = (p: Pt) => Math.max(1, Math.hypot(p.x - other.x, p.y - other.y))
        zoomCamera(viewRef.current, dist(next) / dist(prev))
        viewRef.current.x += dx / 2
        viewRef.current.y += dy / 2
        pointers.set(e.pointerId, next)
        el.style.cursor = 'grabbing'
        schedulePaint()
        return
      }

      if (!dragMode) return
      if (Math.hypot(next.x - dragMode.startClient.x, next.y - dragMode.startClient.y) > 4) {
        dragMode.moved = true
      }
      if (!dragMode.moved) return

      if (dragMode.kind === 'node') {
        const cam = viewRef.current
        const wx = dragMode.originWorld.x + (next.x - dragMode.startClient.x) / cam.zoom
        const wy = dragMode.originWorld.y + (next.y - dragMode.startClient.y) / cam.zoom
        simRef.current.pos.set(dragMode.id, { x: wx, y: wy })
        simRef.current.vel.set(dragMode.id, { x: 0, y: 0 })
        startPhysicsIfEnabled()
      } else {
        viewRef.current.x += dx
        viewRef.current.y += dy
      }

      pointers.set(e.pointerId, next)
      el.style.cursor = 'grabbing'
      schedulePaint()
    }

    const onPointerUp = (e: PointerEvent) => {
      if (!pointers.delete(e.pointerId)) return
      const mode = dragMode
      if (pointers.size === 0) dragMode = null

      if (mode && !mode.moved && e.type === 'pointerup') {
        const sn = hitNode(e.offsetX, e.offsetY)
        if (sn) {
          const now = Date.now()
          if (
            lastClick
            && lastClick.id === sn.node.id
            && now - lastClick.at < 320
            && Math.hypot(e.offsetX - lastClick.x, e.offsetY - lastClick.y) < 10
          ) {
            lastClick = null
            propsRef.current.onExpand(sn.node.id)
          } else {
            lastClick = { id: sn.node.id, at: now, x: e.offsetX, y: e.offsetY }
            propsRef.current.onSelect({ kind: 'node', id: sn.node.id })
          }
        } else {
          lastClick = null
          const se = hitEdge(e.offsetX, e.offsetY)
          if (se) propsRef.current.onSelect({ kind: 'edge', key: se.key })
          else propsRef.current.onSelect(null)
        }
      }

      el.style.cursor = 'grab'
      schedulePaint()
    }

    const onWheel = (e: WheelEvent) => {
      e.preventDefault()
      clearHover()
      const { w, h } = sizeRef.current
      zoomCamera(viewRef.current, Math.exp(-e.deltaY * 0.0015), e.offsetX - w / 2, e.offsetY - h / 2)
      schedulePaint()
    }

    el.addEventListener('pointerdown', onPointerDown)
    el.addEventListener('pointermove', onPointerMove)
    el.addEventListener('pointerup', onPointerUp)
    el.addEventListener('pointercancel', onPointerUp)
    el.addEventListener('pointerleave', clearHover)
    el.addEventListener('wheel', onWheel, { passive: false })

    return () => {
      cancelAnimationFrame(paintRaf)
      cancelAnimationFrame(sim.raf)
      sim.running = false
      resize.disconnect()
      themeObserver.disconnect()
      document.removeEventListener('visibilitychange', schedulePaint)
      el.removeEventListener('pointerdown', onPointerDown)
      el.removeEventListener('pointermove', onPointerMove)
      el.removeEventListener('pointerup', onPointerUp)
      el.removeEventListener('pointercancel', onPointerUp)
      el.removeEventListener('pointerleave', clearHover)
      el.removeEventListener('wheel', onWheel)
    }
  }, [])

  // Topology / center change -> compute deterministic layout (seeding existing positions on expansion).
  useEffect(() => {
    const sim = simRef.current
    const prev = layoutKeyRef.current
    if (prev.topology === topology && prev.centerId === centerId) return
    const reset = prev.centerId !== centerId || fitOnUpdate
    layoutKeyRef.current = { topology, centerId }

    cancelAnimationFrame(sim.raf)
    sim.running = false

    if (nodes.length === 0) {
      sim.pos = new Map()
      sim.vel = new Map()
      sim.alpha = 0
      drawRef.current()
      return
    }

    const seed = !reset && sim.pos.size > 0 ? sim.pos : undefined
    const pts = forceLayout(nodes, edges, {
      seedById: seed,
      preserveSeed: Boolean(seed),
      centerId,
      iters: Math.max(80, Math.min(260, Math.floor(32000 / Math.max(1, nodes.length)))),
    })

    const nextPos = new Map<string, Pt>()
    nodes.forEach((node, i) => nextPos.set(node.id, pts[i]))
    sim.pos = nextPos
    for (const id of nextPos.keys()) {
      if (!sim.vel.has(id)) sim.vel.set(id, { x: 0, y: 0 })
    }
    for (const id of [...sim.vel.keys()]) {
      if (!nextPos.has(id)) sim.vel.delete(id)
    }

    if (reset) fitRef.current()
    else drawRef.current()

    if (physics) {
      sim.alpha = reset ? 0.65 : 0.45
      if (!sim.running) {
        sim.running = true
        const step = () => {
          const cur = simRef.current
          const moved = physicsTick(
            cur,
            propsRef.current.nodes.map(n => n.id),
            propsRef.current.edges.map(e => ({ from: e.from, to: e.to })),
            { centerId: propsRef.current.centerId },
          )
          cur.alpha *= 0.975
          drawRef.current()
          if (propsRef.current.physics && cur.alpha > PHYS_ALPHA_MIN && moved) {
            cur.raf = requestAnimationFrame(step)
          } else {
            cur.running = false
          }
        }
        sim.raf = requestAnimationFrame(step)
      }
    }
  }, [topology, centerId, nodes, edges, fitOnUpdate, physics])

  // Physics toggle effect: pause immediately or gently reheat from current coordinates.
  useEffect(() => {
    const sim = simRef.current
    if (!physics) {
      cancelAnimationFrame(sim.raf)
      sim.running = false
      drawRef.current()
      return
    }
    if (nodes.length <= 1 || sim.pos.size === 0) return
    sim.alpha = Math.max(sim.alpha, 0.5)
    if (sim.running) return
    sim.running = true
    const step = () => {
      const cur = simRef.current
      const moved = physicsTick(
        cur,
        propsRef.current.nodes.map(n => n.id),
        propsRef.current.edges.map(e => ({ from: e.from, to: e.to })),
        { centerId: propsRef.current.centerId },
      )
      cur.alpha *= 0.975
      drawRef.current()
      if (propsRef.current.physics && cur.alpha > PHYS_ALPHA_MIN && moved) {
        cur.raf = requestAnimationFrame(step)
      } else {
        cur.running = false
      }
    }
    sim.raf = requestAnimationFrame(step)
  }, [physics, nodes.length])

  // Redraw immediately when selection, external hover, or theme palette updates.
  useEffect(() => {
    drawRef.current()
  }, [selected, hoveredNodeId, typeColors, centerId])

  const adjustView = (ratio: number) => {
    if (ratio === 0) {
      fitRef.current()
    } else {
      zoomCamera(viewRef.current, ratio)
      drawRef.current()
    }
  }

  return (
    <>
      <canvas
        ref={canvasRef}
        data-nodes={nodes.length}
        data-links={edges.length}
        aria-label="知识图谱，点击节点或关系查看详情，双击节点展开邻域，拖动调整位置或平移，滚轮缩放。"
      />
      {failure && <p className="kg-empty" role="alert">图谱绘制失败，请使用右侧实体索引。</p>}
      {tip && (
        <div className="kg-tip" style={{ left: tip.x, top: tip.y }}>
          <strong>{tip.title}</strong>
          <span>{tip.meta}</span>
        </div>
      )}
      <div className="kg-tools" role="group" aria-label="图谱视图控制">
        <button
          type="button"
          aria-label={physics ? '暂停物理布局' : '开启物理布局'}
          aria-pressed={!physics}
          title={physics ? '暂停物理布局' : '开启物理布局'}
          onClick={onTogglePhysics}
        >
          <AppIcon name={physics ? 'pause' : 'play'} size={15} />
        </button>
        <button type="button" aria-label="缩小图谱" title="缩小" onClick={() => adjustView(0.8)}>
          <AppIcon name="minimize" size={15} />
        </button>
        <button type="button" aria-label="放大图谱" title="放大" onClick={() => adjustView(1.25)}>
          <AppIcon name="plus" size={15} />
        </button>
        <button type="button" aria-label="重置图谱视角" title="重置视角" onClick={() => adjustView(0)}>
          <AppIcon name="center" size={15} />
        </button>
      </div>
    </>
  )
}
