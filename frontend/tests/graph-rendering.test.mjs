import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import ts from 'typescript'

async function source(name) {
  const code = ts.transpileModule(readFileSync(new URL(`../src/components/${name}.ts`, import.meta.url), 'utf8'), {
    compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ES2022 },
  }).outputText
  return import('data:text/javascript;base64,' + Buffer.from(code).toString('base64'))
}
const { forceLayout, physicsTick, FORCE_CONFIG } = await source('graphLayout')
const { edgeKey, topologyKey, edgeSlots } = await source('graphRendering')
const nodes = ['a', 'b', 'c'].map(id => ({ id, name: id, type: 'CONCEPT' }))
const edge = (id, from = 'a', to = 'b') => ({ id, from, to, predicate: id })

test('static expansion and filtering preserve dragged seed positions exactly', () => {
  const seeds = new Map([['a', { x: 412, y: -132 }], ['b', { x: -58, y: 47 }]])
  const positions = forceLayout(nodes, [edge('ab'), edge('bc', 'b', 'c')], { seedById: seeds, preserveSeed: true })
  assert.deepEqual(positions.slice(0, 2), [...seeds.values()])
  assert.ok(positions.every(p => Number.isFinite(p.x) && Number.isFinite(p.y)))
  assert.deepEqual(forceLayout(nodes.slice(0, 2), [], { seedById: seeds, preserveSeed: true }), [...seeds.values()])
  assert.deepEqual(seeds.get('a'), { x: 412, y: -132 }, 'layout must not mutate caller seeds')
})

test('layout is deterministic, finite for coincident nodes and ignores invalid seeds', () => {
  assert.deepEqual(forceLayout(nodes, [edge('ab')]), forceLayout(nodes, [edge('ab')]))
  const bad = new Map([['a', { x: NaN, y: Infinity }]])
  assert.ok(forceLayout(nodes, [edge('bad', 'missing')], { seedById: bad }).every(p => Number.isFinite(p.x) && Number.isFinite(p.y)))
  const state = { pos: new Map(nodes.map(n => [n.id, { x: 0, y: 0 }])), vel: new Map(), alpha: 1 }
  physicsTick(state, nodes.map(n => n.id), [edge('loop', 'a', 'a')], { fixedId: 'a' })
  assert.deepEqual(state.pos.get('a'), { x: 0, y: 0 })
  assert.ok([...state.pos.values()].every(p => Number.isFinite(p.x) && Number.isFinite(p.y)))
})

test('single-node preview is centered and topology excludes editable metadata', () => {
  assert.deepEqual(forceLayout(nodes.slice(0, 1), [], { outW: 360, outH: 250 }), [{ x: 180, y: 125 }])
  const edges = [edge('ab')]
  assert.equal(topologyKey(nodes, edges), topologyKey(nodes.map(n => ({ ...n, props: [{ k: 'changed' }], name: 'new' })).reverse(), edges))
  assert.notEqual(topologyKey(nodes, edges), topologyKey(nodes, [edge('ab', 'b', 'c')]))
  assert.notEqual(edgeKey({ ...edge(''), from: 'a|b', predicate: 'c' }), edgeKey({ ...edge(''), from: 'a', predicate: 'b|c' }))
})

test('self-loops and reciprocal parallel edges get separate, stable drawing slots', () => {
  const edges = [edge('ab'), edge('ba', 'b', 'a'), edge('self1', 'a', 'a'), edge('self2', 'a', 'a')]
  const slots = edgeSlots(edges)
  assert.deepEqual(slots, edgeSlots([...edges].reverse()))
  for (const [first, second] of [['ab', 'ba'], ['self1', 'self2']]) {
    assert.deepEqual(slots.get(first), { index: 0, count: 2 })
    assert.deepEqual(slots.get(second), { index: 1, count: 2 })
  }
})

test('large-graph approximate repulsion stays close to exact forces', () => {
  const ids = Array.from({ length: 256 }, (_, i) => String(i))
  const points = ids.map((_, i) => ({ x: Math.cos(i * 2.39996) * Math.sqrt(i + 1) * 60, y: Math.sin(i * 2.39996) * Math.sqrt(i + 1) * 60 }))
  const state = { pos: new Map(ids.map((id, i) => [id, points[i]])), vel: new Map(), alpha: 1 }
  physicsTick(state, ids, [])
  let totalError = 0, totalForce = 0
  for (let i = 0; i < ids.length; i++) {
    let fx = 0, fy = 0
    for (let j = 0; j < ids.length; j++) {
      if (i === j) continue
      const dx = points[j].x - points[i].x, dy = points[j].y - points[i].y
      const d = Math.hypot(dx, dy)
      const f = FORCE_CONFIG.spacing ** 2 * FORCE_CONFIG.repulsion / (d * d)
      fx -= dx * f; fy -= dy * f
    }
    const velocity = state.vel.get(ids[i])
    let vx = (fx - points[i].x * FORCE_CONFIG.center) * FORCE_CONFIG.decay
    let vy = (fy - points[i].y * FORCE_CONFIG.center) * FORCE_CONFIG.decay
    const speed = Math.hypot(vx, vy), max = FORCE_CONFIG.spacing * FORCE_CONFIG.maxSpeed
    if (speed > max) { vx *= max / speed; vy *= max / speed }
    totalError += Math.hypot(velocity.x - vx, velocity.y - vy)
    totalForce += Math.hypot(vx, vy)
  }
  assert.ok(totalError / totalForce < 0.03, `aggregate velocity error: ${totalError / totalForce}`)
  const same = { pos: new Map(ids.map(id => [id, { x: 0, y: 0 }])), vel: new Map(), alpha: 1 }
  physicsTick(same, ids, [])
  assert.ok([...same.pos.values()].every(p => Number.isFinite(p.x) && Number.isFinite(p.y)))
})
