import type { GraphEdge, GraphNode } from '../api/client'

export type GraphSel = { kind: 'node'; id: string } | { kind: 'edge'; key: string }

export const edgeKey = (e: GraphEdge) => e.id || JSON.stringify([e.from, e.predicate, e.to])

/** 属性、名称、主题、选中状态不改变拓扑，不能据此重排用户拖好的布局。 */
export function topologyKey(nodes: GraphNode[], edges: GraphEdge[]): string {
  return JSON.stringify([nodes.map(n => n.id).sort(), edges.map(e =>
    [edgeKey(e), e.from, e.to]).sort((a, b) => JSON.stringify(a).localeCompare(JSON.stringify(b)))])
}

/** 无向实体对共享槽位；预计算索引，避免每帧对每条边线性查找。 */
export function edgeSlots(edges: GraphEdge[]): Map<string, { index: number; count: number }> {
  const pairs = new Map<string, GraphEdge[]>()
  for (const e of edges) {
    const pair = JSON.stringify([e.from, e.to].sort())
    const group = pairs.get(pair) ?? []
    group.push(e)
    pairs.set(pair, group)
  }
  const slots = new Map<string, { index: number; count: number }>()
  for (const group of pairs.values()) {
    group.sort((a, b) => edgeKey(a).localeCompare(edgeKey(b)))
    group.forEach((e, index) => slots.set(edgeKey(e), { index, count: group.length }))
  }
  return slots
}
