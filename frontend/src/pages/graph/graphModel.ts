import { ApiError, type GraphEdge, type GraphNode, type Prop } from '../../api/client'
import { edgeKey } from '../../components/graphRendering'
import { hslToHex } from '../../theme/color'

/**
 * Curated light & dark entity-type palettes harmonized with Memory Nebula
 * (--mg-entity, --mg-long, --mg-short, --mg-due).
 * CONCEPT stays amethyst/lavender so jumping from Memory Nebula feels seamless;
 * ANCHOR uses warm amber so system anchors stand out without harsh borders.
 */
const LIGHT_PALETTE = [
  '#9463ce', // amethyst (CONCEPT / --mg-entity)
  '#249466', // emerald  (--mg-long)
  '#497ce1', // cobalt   (--mg-short)
  '#bf7100', // amber    (ANCHOR / --mg-due)
  '#c7527c', // rose
  '#1b8a9b', // teal
  '#636bd6', // indigo
  '#b0623f', // terracotta
] as const

const DARK_PALETTE = [
  '#c1a0fa', // lavender (CONCEPT / --mg-entity dark)
  '#92df93', // mint     (--mg-long dark)
  '#80aeff', // sky      (--mg-short dark)
  '#ffbe60', // honey    (ANCHOR / --mg-due dark)
  '#f497b8', // blush
  '#7cd4e2', // aqua
  '#a6adf8', // periwinkle
  '#e8a885', // apricot
] as const

const PREFERRED_SLOTS: Record<string, number> = {
  CONCEPT: 0,
  ANCHOR: 3,
}

export type ColorScheme = 'light' | 'dark'

export type GraphFilters = {
  type: string
  predicate: string
}

export const NO_GRAPH_FILTERS: GraphFilters = {
  type: '',
  predicate: '',
}

export function normalizeType(type?: string | null): string {
  const cleaned = type?.trim()
  return cleaned || 'CONCEPT'
}

/**
 * Assign stable, Memory-Nebula-aligned hex colors for every entity type.
 * Colors remain identical when filters hide/show types and smoothly adapt to light/dark themes.
 */
export function buildTypePalette(types: Iterable<string>, scheme: ColorScheme): Map<string, string> {
  const palette = scheme === 'dark' ? DARK_PALETTE : LIGHT_PALETTE
  const unique = [...new Set([...types].map(normalizeType))].sort((a, b) => a.localeCompare(b))
  const result = new Map<string, string>()
  const usedSlots = new Set<number>()

  for (const type of unique) {
    const preferred = PREFERRED_SLOTS[type]
    if (preferred !== undefined) {
      result.set(type, palette[preferred])
      usedSlots.add(preferred)
    }
  }

  let nextSlot = 0
  let overflow = 0
  for (const type of unique) {
    if (result.has(type)) continue
    while (nextSlot < palette.length && usedSlots.has(nextSlot)) nextSlot++
    if (nextSlot < palette.length) {
      result.set(type, palette[nextSlot])
      usedSlots.add(nextSlot)
      nextSlot++
    } else {
      const hue = ((overflow + 1) * 137.508 + 24) % 360
      result.set(
        type,
        hslToHex(scheme === 'dark' ? { h: hue, s: 0.72, l: 0.75 } : { h: hue, s: 0.54, l: 0.46 }),
      )
      overflow++
    }
  }

  return result
}

export type TypeStat = {
  type: string
  count: number
}

export type PredicateStat = {
  predicate: string
  count: number
}

export type NeighborRelation = {
  edge: GraphEdge
  edgeKey: string
  node: GraphNode
  predicate: string
  reverse: boolean
}

export type FilteredKnowledgeGraph = {
  visibleNodes: GraphNode[]
  visibleEdges: GraphEdge[]
  typeStats: TypeStat[]
  predicateStats: PredicateStat[]
  degreeOf: Map<string, number>
  totalDegreeOf: Map<string, number>
  byId: Map<string, GraphNode>
  edgeByKey: Map<string, GraphEdge>
  sortedNodes: GraphNode[]
  sortedEdges: GraphEdge[]
}

/**
 * Derive visible subgraph, legend counts, predicate counts, degrees, and sorted index lists.
 * Legend type counts reflect the full loaded subgraph (modulo predicate filter if active? No,
 * keep type counts anchored to loaded nodes like Memory Nebula's legend so users can switch types freely).
 */
export function filterKnowledgeGraph(
  nodes: GraphNode[],
  edges: GraphEdge[],
  filters: GraphFilters,
  centerId: string | null,
): FilteredKnowledgeGraph {
  const byId = new Map<string, GraphNode>()
  const typeCounts = new Map<string, number>()
  for (const node of nodes) {
    byId.set(node.id, node)
    const tp = normalizeType(node.type)
    typeCounts.set(tp, (typeCounts.get(tp) ?? 0) + 1)
  }

  const totalDegreeOf = new Map<string, number>()
  const edgeByKey = new Map<string, GraphEdge>()
  const predicateCounts = new Map<string, number>()
  for (const edge of edges) {
    edgeByKey.set(edgeKey(edge), edge)
    totalDegreeOf.set(edge.from, (totalDegreeOf.get(edge.from) ?? 0) + 1)
    totalDegreeOf.set(edge.to, (totalDegreeOf.get(edge.to) ?? 0) + 1)
    predicateCounts.set(edge.predicate, (predicateCounts.get(edge.predicate) ?? 0) + 1)
  }

  // Type filter isolates matching nodes; predicate filter isolates edges matching the predicate
  // and keeps only endpoints participating in those edges when a predicate filter is active.
  let visibleNodes = filters.type
    ? nodes.filter(node => normalizeType(node.type) === filters.type)
    : nodes
  const typeVisibleIds = new Set(visibleNodes.map(node => node.id))

  let visibleEdges = edges.filter(
    edge =>
      typeVisibleIds.has(edge.from)
      && typeVisibleIds.has(edge.to)
      && (!filters.predicate || edge.predicate === filters.predicate),
  )

  if (filters.predicate) {
    const connected = new Set<string>()
    for (const edge of visibleEdges) {
      connected.add(edge.from)
      connected.add(edge.to)
    }
    visibleNodes = visibleNodes.filter(node => connected.has(node.id))
  }

  const degreeOf = new Map<string, number>()
  for (const edge of visibleEdges) {
    degreeOf.set(edge.from, (degreeOf.get(edge.from) ?? 0) + 1)
    degreeOf.set(edge.to, (degreeOf.get(edge.to) ?? 0) + 1)
  }

  const typeStats: TypeStat[] = [...typeCounts.entries()]
    .map(([type, count]) => ({ type, count }))
    .sort((a, b) => b.count - a.count || a.type.localeCompare(b.type))

  const predicateStats: PredicateStat[] = [...predicateCounts.entries()]
    .map(([predicate, count]) => ({ predicate, count }))
    .sort((a, b) => b.count - a.count || a.predicate.localeCompare(b.predicate))

  const sortedNodes = [...visibleNodes].sort((a, b) => {
    if (a.id === centerId && b.id !== centerId) return -1
    if (b.id === centerId && a.id !== centerId) return 1
    const degDiff = (degreeOf.get(b.id) ?? 0) - (degreeOf.get(a.id) ?? 0)
    if (degDiff !== 0) return degDiff
    return a.name.localeCompare(b.name, 'zh-CN')
  })

  const sortedEdges = [...visibleEdges].sort((a, b) => {
    const aCenter = a.from === centerId || a.to === centerId ? 1 : 0
    const bCenter = b.from === centerId || b.to === centerId ? 1 : 0
    if (aCenter !== bCenter) return bCenter - aCenter
    return a.predicate.localeCompare(b.predicate, 'zh-CN')
      || (byId.get(a.from)?.name ?? a.from).localeCompare(byId.get(b.from)?.name ?? b.from, 'zh-CN')
  })

  return {
    visibleNodes,
    visibleEdges,
    typeStats,
    predicateStats,
    degreeOf,
    totalDegreeOf,
    byId,
    edgeByKey,
    sortedNodes,
    sortedEdges,
  }
}

export function relationsOfNode(
  nodeId: string,
  edges: GraphEdge[],
  byId: ReadonlyMap<string, GraphNode>,
): NeighborRelation[] {
  const out: NeighborRelation[] = []
  for (const edge of edges) {
    if (edge.from === nodeId) {
      const target = byId.get(edge.to)
      if (target) {
        out.push({ edge, edgeKey: edgeKey(edge), node: target, predicate: edge.predicate, reverse: false })
      }
    } else if (edge.to === nodeId) {
      const source = byId.get(edge.from)
      if (source) {
        out.push({ edge, edgeKey: edgeKey(edge), node: source, predicate: edge.predicate, reverse: true })
      }
    }
  }
  return out
}

export function formatGraphTime(ts?: number | null): string {
  if (ts == null || !Number.isFinite(ts)) return ''
  const d = new Date(ts)
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}/${pad(d.getMonth() + 1)}/${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

export function cleanPropsList(props?: Prop[] | null): Prop[] {
  return Array.isArray(props) ? props : []
}

export function graphErrorText(err: unknown): string {
  if (err instanceof ApiError) {
    const body = err.body.trim().slice(0, 220)
    return body ? `接口 ${err.status}：${body}` : `接口 ${err.status}：请求失败`
  }
  return err instanceof Error ? err.message : String(err)
}
