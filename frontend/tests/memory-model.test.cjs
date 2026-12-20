// 由 npm run test:memory 编译并提供隔离输出目录。
const { test } = require('node:test')
const assert = require('node:assert/strict')
const { scopeKind, status, evidence } = require(process.env.MEMORY_MODEL_BUILD)
const item = (overrides = {}) => ({ id: 1, owner: 'AGENT', domain: 'AGENT', layer: 'L2', active: true, status: 'active', validUntil: null, expiresSoft: null, supersededBy: null, ...overrides })
test('项目 L1 是项目共享，用户画像 L1 才是全局', () => {
  assert.equal(scopeKind(item({ owner: 'PROJECT', domain: 'PROJECT', layer: 'L1' }), []), 'project')
  assert.equal(scopeKind(item({ owner: 'USER', domain: 'USER_PROFILE', layer: 'L1' }), []), 'global')
})
test('L2 默认独享，但显式发布可扩展共享范围，撤销授权不再算已发布', () => {
  assert.equal(scopeKind(item(), []), 'private')
  assert.equal(scopeKind(item(), [{ itemId: 1, status: 'published' }]), 'published')
  assert.equal(scopeKind(item(), [{ itemId: 1, status: 'revoked' }]), 'private')
})
test('L4 未授权不公开，L3 明示绑定且不冒充私有长期经验', () => {
  assert.equal(scopeKind(item({ layer: 'L4' }), []), 'unpublished')
  assert.equal(scopeKind(item({ layer: 'L3' }), []), 'bound')
})
test('有效性服从期限与软过期，撤销和取代不会被 active 布尔值掩盖', () => {
  assert.equal(status(item({ validUntil: 10 }), 10), '已过期')
  assert.equal(status(item({ expiresSoft: 9 }), 10), '已过期')
  assert.equal(status(item({ status: 'revoked' }), 10), '已撤销')
  assert.equal(status(item({ supersededBy: 2 }), 10), '已取代')
  assert.equal(status(item({ validUntil: 11 }), 10), '有效')
})
test('证据保留原文，旧引用和坏 JSON 不能编造证据文字', () => {
  assert.deepEqual(evidence('[{"ref":"chat_message:1","text":"用户原话"}]'), [{ ref: 'chat_message:1', text: '用户原话' }])
  assert.deepEqual(evidence('[1,2]'), [{ ref: '1', text: null }, { ref: '2', text: null }])
  assert.deepEqual(evidence('坏 JSON'), [{ ref: '坏 JSON', text: null }])
  assert.deepEqual(evidence(null), [])
})

test('提升候选仅接受有效私有条目或有非推断证据的项目发布条目', () => {
  const { promotionTarget } = require(process.env.MEMORY_MODEL_BUILD)
  assert.equal(promotionTarget(item()), 'L4')
  assert.equal(promotionTarget(item({ status: 'revoked' })), null)
  assert.equal(promotionTarget(item({ layer: 'L3' })), null)
  const project = { layer: 'L4', owner: 'PROJECT', sourceRefs: '[{"ref":"task:1"}]' }
  assert.equal(promotionTarget(item(project)), 'L1')
  for (const change of [{ owner: 'AGENT' }, { evidenceLevel: 'inferred' }, { sourceRefs: '[]' }, { sourceRefs: null }]) {
    assert.equal(promotionTarget(item({ ...project, ...change })), null)
  }
})

const { buildGalaxy, filterGalaxy, noFilters, workState } = require(require('node:path').join(process.env.MEMORY_BUILD_ROOT, 'pages/memory/galaxyModel.js'))
const sample = () => ({
  now: 100, peers: [{ id: 'a', name: '研究员' }],
  items: [item({ id: 1, agentId: 'a', title: '方案', sessionId: 's', sourceRefs: '[{"ref":"memory_work:1"}]', validUntil: 1000 }),
    item({ id: 2, status: 'revoked' }), item({ id: 3, active: false }), item({ id: 4, agentId: null, title: '用户偏好' })],
  work: [{ id: 1, agentId: 'a', title: '提炼前的结论', sessionId: 's', kind: 'temp_conclusion', status: 'distilled', expiresAt: 1 },
    { id: 2, agentId: 'b', title: '进度', sessionId: 's2', kind: 'progress', status: 'open', expiresAt: 3 }],
  topology: {
    nodes: [{ id: '1', name: '同名实体' }, { id: 'other', name: '同名实体' }, { id: 'isolated', name: '孤立实体' }],
    edges: [{ from: '1', predicate: '引用', to: 'other', claimId: 1, sourceClaim: 4 }],
  },
})
test('星云按存储类型及 ID 区分条目，保留孤立实体及同名不同实体，连通三元组和提炼来源', () => {
  const { graph, counts } = filterGalaxy(buildGalaxy(sample()), noFilters)
  assert.deepEqual(counts, { long: 1, conversation: 1, short: 2, entity: 3 })
  const ids = new Set(graph.nodes.map(n => n.id))
  for (const id of ['m:1', 'w:1', 'e:1', 'e:other', 'e:isolated', 'session:s']) assert.ok(ids.has(id))
  for (const id of ['m:2', 'm:3', 'session:s2']) assert.ok(!ids.has(id))
  const paths = graph.links.map(l => [l.from, l.label, l.to].join(' '))
  for (const path of ['e:1 引用 e:other', 'm:1 主语 e:1', 'm:1 宾语 e:other', 'w:1 提炼来源 m:1', 'm:4 来源条目 m:1']) assert.ok(paths.includes(path))
})
test('智能体筛选只保留归属条目和直接相关实体，搜索与到期状态不留下悬空边', () => {
  const model = buildGalaxy(sample())
  const filter = opts => filterGalaxy(model, { ...noFilters, ...opts })
  assert.deepEqual(filter({ agent: 'a' }).counts, { long: 0, conversation: 1, short: 1, entity: 2 })
  assert.equal(filter({ agent: 'shared' }).visible[0].title, '用户偏好')
  assert.deepEqual(filter({ due: true }).visible.map(n => n.id), ['m:1'])
  assert.deepEqual(filter({ state: '已过期' }).visible.map(n => n.id), ['w:2'])
  assert.equal(filter({ query: '研究员' }).visible.length, 2)
  assert.equal(filter({ query: '孤立' }).graph.links.length, 0)
  assert.deepEqual(filter({ query: '无匹配' }).graph, { nodes: [], links: [] })
})
test('工作项保留已落库的终态，只有仍开放的工作项按到期时间推断过期', () => {
  const states = ['open','distilling','distilled','closed','archived','other']
  assert.deepEqual(states.map(status => workState({ status, expiresAt: 12 }, 12)), ['已过期','蒸馏中','已蒸馏','已关闭','已归档','other'])
  assert.equal(workState({ status: 'open', expiresAt: 13 }, 12), '进行中')
})
test('星云绘制所有有效条目，搜索可以找到同一智能体第 40 条以前的记录', () => {
  const items = Array.from({ length: 250 }, (_, i) => item({ id: i, agentId: 'a', title: '记忆 ' + i, createdAt: i }))
  const model = buildGalaxy({ ...sample(), items })
  assert.equal(filterGalaxy(model, noFilters).graph.nodes.filter(n => n.kind === 'long').length, 250)
  assert.equal(filterGalaxy(model, { ...noFilters, query: '记忆 0' }).visible[0].id, 'm:0')
})

test('星云按使用范围分层，保留会话私有条目与任务，自动摘录过期即退出', () => {
  const items = [
    item({ id: 1, layer: 'L2', sessionId: 's' }),
    item({ id: 2, layer: 'L3', taskId: 3 }),
    item({ id: 3, layer: 'L1', owner: 'USER', domain: 'USER_PROFILE', scope: 'profile', sourceRefs: '[{"ref":"graph_claim:1"}]' }),
    item({ id: 4, layer: 'L2', sourceRefs: '[{"ref":"chat_message:2"}]' }),
    item({ id: 5, layer: 'L2', sessionId: null }),
  ]
  const work = [99, 101].map(id => ({ id, expiresAt: id, sessionId: 's', status: 'open', kind: 'recent_input' }))
  const model = buildGalaxy({ ...sample(), items, work })
  assert.equal(scopeKind(items[0], []), 'bound')
  assert.deepEqual(filterGalaxy(model, noFilters).counts, { short: 1, conversation: 3, long: 2, entity: 3 })
  assert.ok(model.links.some(l => l.from === 'm:1' && l.to === 'm:3' && l.label === '长期沉淀'))
  assert.equal(model.itemCount, 6)
  assert.equal(model.lookup.has('w:99'), false)
  assert.deepEqual(filterGalaxy(model, { ...noFilters, kind: 'conversation' }).visible.map(n => n.id), ['m:1','m:2','m:4'])
})
