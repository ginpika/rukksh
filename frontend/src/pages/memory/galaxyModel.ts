import type { MaPeer, MemoryItem, WorkingItem } from '../../api/client'
import type { KnowledgeVertex, MemoryTopology } from '../../api/memoryObservation'
import { evidence, expiring, ownerNames, sessionBound, status } from './model'

export const types = { short: '短期记忆', conversation: '会话记忆', long: '长期记忆', entity: '知识实体' }
export type Kind = keyof typeof types
export const workKinds: Record<string, string> = {
  recent_input: '近期输入', progress: '任务进度', temp_conclusion: '临时结论', tool_result: '工具结果',
  decision_in_flight: '在途决策', todo: '待办', todo_snapshot: '待办快照',
}
export const workStates: Record<string, string> = {
  open: '进行中', distilling: '蒸馏中', distilled: '已蒸馏', closed: '已关闭', archived: '已归档', expired: '已过期',
}
export function workState(w: WorkingItem, now: number) {
  if (w.status === 'open' && w.expiresAt != null && w.expiresAt <= now) return '已过期'
  return workStates[w.status] ?? w.status
}

type Base = { id: string; title: string; subtitle: string; state: string; date: number; due: boolean }
export type Entry = Base & (
  | { kind: 'long' | 'conversation'; item: MemoryItem }
  | { kind: 'short'; work: WorkingItem }
  | { kind: 'entity'; entity: KnowledgeVertex }
)
export type Hub = { id: string; kind: 'agent' | 'session' | 'task'; title: string; ref: string; avatar?: string | null }
export type GalaxyNode = Entry | Hub
export type GalaxyLink = { from: string; to: string; label: string; kind: 'knowledge' | 'evidence' | 'context' }
export type GalaxyGraph = { nodes: GalaxyNode[]; links: GalaxyLink[] }
export type GalaxyData = { items: MemoryItem[]; work: WorkingItem[]; topology: MemoryTopology; peers: MaPeer[]; now: number }
export type Filters = { agent: string; query: string; kind: Kind | ''; state: string; due: boolean }
export const noFilters: Filters = { agent: '', query: '', kind: '', state: '', due: false }
const week = 7 * 86400000
const material = (n: Entry) => 'item' in n ? n.item : n.kind === 'short' ? n.work : null

/** Preserve storage identities. A statement connects its subject and object as a node of its own. */
export function buildGalaxy({ items, work, topology, peers, now }: GalaxyData) {
  const names = new Map(peers.map(p => [p.id, p.name]))
  const avatars = new Map(peers.map(p => [p.id, p.avatar]))
  const entries: Entry[] = []
  const links: GalaxyLink[] = []
  const agents = new Set(peers.map(p => p.id))
  let recent = 0
  for (const item of items) {
    if (status(item, now) !== '有效') continue
    if (item.createdAt >= now - week) recent++
    // 分类按默认使用范围划分。显式分享不改变来源条目的归属。
    const local = sessionBound(item)
    entries.push({ kind: local ? 'conversation' : 'long', id: 'm:' + item.id, item, title: item.title || item.body || '未命名记忆',
      subtitle: item.scopeLabel || ownerNames[item.owner ?? ''] || '记忆', state: '有效', date: item.createdAt, due: expiring(item, now) })
    for (const { ref } of evidence(item.sourceRefs)) {
      const match = /^memory_work:(\d+)$/.exec(ref)
      if (match) links.push({ from: 'w:' + match[1], to: 'm:' + item.id, label: '提炼来源', kind: 'evidence' })
      const claim = /^graph_claim:(\d+)$/.exec(ref)
      if (claim) links.push({ from: 'm:' + claim[1], to: 'm:' + item.id, label: item.scope === 'profile' ? '长期沉淀' : '来源条目', kind: 'evidence' })
    }
  }
  let itemCount = entries.length
  for (const w of work) {
    const state = workState(w, now)
    if (w.kind === 'recent_input' && state !== '进行中') continue
    if (state === '进行中' || state === '蒸馏中') {
      itemCount++
      if (w.createdAt >= now - week) recent++
    }
    entries.push({ kind: 'short', id: 'w:' + w.id, work: w, title: w.title || w.body || '工作项',
      subtitle: workKinds[w.kind] ?? w.kind, state, date: w.createdAt,
      due: state === '进行中' && w.expiresAt != null && w.expiresAt <= now + week })
  }
  for (const entity of topology.nodes) {
    entries.push({ kind: 'entity', id: 'e:' + entity.id, entity, title: entity.name, subtitle: entity.type, state: '', date: entity.createdAt, due: false })
    if (entity.metadataClaimId != null) links.push({ from: 'm:' + entity.metadataClaimId, to: 'e:' + entity.id, label: '实体属性', kind: 'evidence' })
  }
  for (const edge of topology.edges) {
    const from = 'e:' + edge.from, to = 'e:' + edge.to, claim = 'm:' + edge.claimId
    links.push({ from, to, label: edge.predicate, kind: 'knowledge' })
    links.push({ from: claim, to: from, label: '主语', kind: 'evidence' })
    links.push({ from: claim, to, label: '宾语', kind: 'evidence' })
    if (edge.sourceClaim != null) links.push({ from: 'm:' + edge.sourceClaim, to: claim, label: '来源条目', kind: 'evidence' })
  }
  const lookup = new Map(entries.map(n => [n.id, n]))
  const hubs = new Map<string, Hub>()
  function bind(n: Entry, kind: Hub['kind'], ref: string, title: string, label: string) {
    const id = kind + ':' + ref
    hubs.set(id, { id, kind, title, ref, avatar: kind === 'agent' ? avatars.get(ref) : null })
    links.push({ from: n.id, to: id, label, kind: 'context' })
  }
  for (const n of entries) {
    const record = material(n)
    if (!record) continue
    const agent = record.agentId || 'shared'
    agents.add(agent)
    if (!names.has(agent)) names.set(agent, agent === 'shared' ? '未绑定 Agent' : agent === 'builtin' ? '内置 Agent' : '未登记 Agent · ' + agent)
    bind(n, 'agent', agent, names.get(agent)!, '归属')
    if (record.sessionId) bind(n, 'session', record.sessionId, '会话 ' + record.sessionId, '所属会话')
    if (record.taskId != null) bind(n, 'task', String(record.taskId), '任务 #' + record.taskId, '所属任务')
  }
  entries.sort((a, b) => b.date - a.date || a.id.localeCompare(b.id))
  return { entries, hubs, links, lookup, agents, names, recent, itemCount }
}
export type Galaxy = ReturnType<typeof buildGalaxy>

export function filterGalaxy(galaxy: Galaxy, filters: Filters) {
  const { entries, hubs, links, names } = galaxy
  const query = filters.query.toLowerCase().trim()
  const counts = { long: 0, conversation: 0, short: 0, entity: 0 }
  const scoped = new Set<string>()
  if (filters.agent) {
    for (const n of entries) {
      const record = material(n)
      if (record && (record.agentId || 'shared') === filters.agent) scoped.add(n.id)
    }
    for (const link of links) {
      if (link.kind === 'evidence' && scoped.has(link.from) && link.to.startsWith('e:')) scoped.add(link.to)
    }
  }
  const results = entries.filter(n => {
    if (filters.agent && !scoped.has(n.id)) return false
    if (query) {
      const record = material(n)
      const text = [n.title, n.subtitle, n.state, record?.body, record?.agentId, record?.projectId, record?.sessionId, record?.taskId,
        record && names.get(record.agentId || 'shared'), 'item' in n ? ownerNames[n.item.owner ?? ''] : '',
        n.kind === 'entity' ? n.entity.namespace : ''].join(' ').toLowerCase()
      if (!text.includes(query)) return false
    }
    counts[n.kind]++
    return !filters.kind || filters.kind === n.kind
  })
  const dueCount = results.filter(n => n.due).length
  const visible = results.filter(n => (!filters.due || n.due) && (!filters.state || n.state === filters.state))
  const ids = new Set(visible.map(n => n.id))
  // Context hubs express shared membership, never an inferred factual relation between records.
  const degree = new Map<string, number>()
  for (const l of links) if (l.kind === 'context' && ids.has(l.from)) degree.set(l.to, (degree.get(l.to) ?? 0) + 1)
  const nodes: GalaxyNode[] = [...visible]
  for (const hub of hubs.values()) {
    if ((degree.get(hub.id) ?? 0) < (hub.kind === 'agent' ? 1 : 2)) continue
    nodes.push(hub)
    ids.add(hub.id)
  }
  const graph: GalaxyGraph = { nodes, links: links.filter(l => ids.has(l.from) && ids.has(l.to)) }
  return { graph, visible, counts, dueCount }
}
