import test from 'node:test'
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { createRequire } from 'node:module'

const frontend = fileURLToPath(new URL('..', import.meta.url))
const tempDir = mkdtempSync(join(resolve(tmpdir()), 'rukksh-graph-model-'))

let graphModel
try {
  execFileSync(
    process.execPath,
    [
      join(frontend, 'node_modules/typescript/bin/tsc'),
      '--ignoreConfig',
      '--outDir', tempDir,
      '--rootDir', 'src',
      '--module', 'commonjs',
      '--moduleResolution', 'node',
      '--target', 'ES2022',
      '--lib', 'ES2022,DOM',
      '--skipLibCheck',
      '--ignoreDeprecations', '6.0',
      'src/pages/graph/graphModel.ts',
    ],
    { cwd: frontend, stdio: 'inherit' },
  )
  writeFileSync(join(tempDir, 'package.json'), JSON.stringify({ type: 'commonjs' }))
  const require = createRequire(import.meta.url)
  graphModel = require(join(tempDir, 'pages/graph/graphModel.js'))
} finally {
  // Keep compiled module in require cache; clean up temp folder on process exit.
  process.on('exit', () => rmSync(tempDir, { recursive: true, force: true }))
}

const {
  buildTypePalette,
  filterKnowledgeGraph,
  relationsOfNode,
  formatGraphTime,
  NO_GRAPH_FILTERS,
} = graphModel

const sampleNodes = [
  { id: '1', name: '星河计划', type: 'PROJECT', createdAt: 1734150000000 },
  { id: '2', name: '研究笔记', type: 'CONCEPT', createdAt: 1734150060000 },
  { id: '3', name: '知识索引', type: 'CONCEPT', createdAt: 1734150120000 },
  { id: '4', name: '工作台', type: 'TOOL', createdAt: 1734150180000 },
  { id: '5', name: '用户', type: 'ANCHOR', createdAt: 1734150240000 },
]

const sampleEdges = [
  { id: 'e1', from: '1', to: '2', predicate: '包含' },
  { id: 'e2', from: '2', to: '3', predicate: '归档至' },
  { id: 'e3', from: '3', to: '4', predicate: '引用' },
  { id: 'e4', from: '5', to: '1', predicate: '包含' },
]

test('buildTypePalette aligns CONCEPT and ANCHOR with Memory Nebula light and dark palettes', () => {
  const types = ['CONCEPT', 'ANCHOR', 'PROJECT', 'TOOL', 'PERSON', 'ORG', 'EVENT', 'PLACE', 'EXTRA_1', 'EXTRA_2']
  const light = buildTypePalette(types, 'light')
  const dark = buildTypePalette(types, 'dark')

  assert.equal(light.get('CONCEPT'), '#9463ce')
  assert.equal(light.get('ANCHOR'), '#bf7100')
  assert.equal(dark.get('CONCEPT'), '#c1a0fa')
  assert.equal(dark.get('ANCHOR'), '#ffbe60')

  // All generated colors must be valid 6-digit hex codes and distinct.
  for (const map of [light, dark]) {
    const values = [...map.values()]
    assert.equal(values.length, types.length)
    assert.equal(new Set(values).size, types.length)
    for (const color of values) {
      assert.match(color, /^#[0-9a-f]{6}$/i)
    }
  }
})

test('filterKnowledgeGraph keeps center node first, computes degrees and isolates type or predicate', () => {
  const full = filterKnowledgeGraph(sampleNodes, sampleEdges, NO_GRAPH_FILTERS, '2')
  assert.equal(full.visibleNodes.length, 5)
  assert.equal(full.visibleEdges.length, 4)
  assert.equal(full.sortedNodes[0].id, '2')
  assert.equal(full.degreeOf.get('2'), 2)
  assert.equal(full.typeStats[0].type, 'CONCEPT')
  assert.equal(full.typeStats[0].count, 2)
  assert.equal(full.predicateStats[0].predicate, '包含')
  assert.equal(full.predicateStats[0].count, 2)

  const byType = filterKnowledgeGraph(sampleNodes, sampleEdges, { type: 'CONCEPT', predicate: '' }, '2')
  assert.deepEqual(byType.visibleNodes.map(n => n.id), ['2', '3'])
  assert.deepEqual(byType.visibleEdges.map(e => e.id), ['e2'])
  // Type legend counts stay anchored to the loaded subgraph so users can switch types freely.
  assert.equal(byType.typeStats.length, 4)

  const byPred = filterKnowledgeGraph(sampleNodes, sampleEdges, { type: '', predicate: '包含' }, '2')
  assert.deepEqual(byPred.visibleEdges.map(e => e.id), ['e1', 'e4'])
  assert.deepEqual(new Set(byPred.visibleNodes.map(n => n.id)), new Set(['1', '2', '5']))
})

test('relationsOfNode lists incoming and outgoing edges with direction flags', () => {
  const full = filterKnowledgeGraph(sampleNodes, sampleEdges, NO_GRAPH_FILTERS, '2')
  const rels = relationsOfNode('2', full.visibleEdges, full.byId)
  assert.equal(rels.length, 2)
  assert.equal(rels[0].predicate, '包含')
  assert.equal(rels[0].reverse, true)
  assert.equal(rels[0].node.id, '1')
  assert.equal(rels[1].predicate, '归档至')
  assert.equal(rels[1].reverse, false)
  assert.equal(rels[1].node.id, '3')
})

test('formatGraphTime formats valid epochs and returns empty string for nullish values', () => {
  assert.equal(formatGraphTime(null), '')
  assert.equal(formatGraphTime(undefined), '')
  assert.match(formatGraphTime(1734150000000), /^\d{4}\/\d{2}\/\d{2} \d{2}:\d{2}$/)
})
