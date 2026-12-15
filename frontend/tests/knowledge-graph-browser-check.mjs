import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const dist = path.resolve(frontend, 'dist')
const out = path.resolve(frontend, '../backend/target/knowledge-graph-ui')
const { chromium } = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))('playwright')

const now = Date.now()
const baseNodes = [
  { id: '1', name: '星河计划', type: 'PROJECT', props: [{ k: '阶段', v: '推进中', t: 'text' }, { k: '主页', v: 'https://example.invalid/galaxy', t: 'url' }], createdAt: now - 86400000 * 3, updatedAt: now - 3600000 },
  { id: '2', name: '研究笔记', type: 'CONCEPT', props: [{ k: '置信度', v: '0.94', t: 'number' }], createdAt: now - 86400000 * 2, updatedAt: now - 1800000 },
  { id: '3', name: '知识索引', type: 'CONCEPT', props: [], createdAt: now - 86400000, updatedAt: now - 900000 },
  { id: '4', name: '工作台', type: 'TOOL', props: [{ k: '启用', v: 'true', t: 'bool' }], createdAt: now - 43200000, updatedAt: now - 600000 },
  { id: '5', name: '用户', type: 'ANCHOR', props: [], createdAt: now - 86400000 * 5, updatedAt: now - 300000 },
  { id: '6', name: '核心助手', type: 'ANCHOR', props: [], createdAt: now - 86400000 * 5, updatedAt: now - 200000 },
]
const extraNode = { id: '7', name: '归档仓库', type: 'TOOL', props: [], createdAt: now - 120000, updatedAt: now - 60000 }

let nodesStore = structuredClone(baseNodes)
let edgesStore = [
  { id: 'e1', from: '1', to: '2', predicate: '包含', props: [{ k: '来源', v: '设计评审', t: 'text' }] },
  { id: 'e2', from: '2', to: '3', predicate: '归档至', props: [] },
  { id: 'e3', from: '3', to: '4', predicate: '引用', props: [] },
  { id: 'e4', from: '5', to: '1', predicate: '主导', props: [] },
  { id: 'e5', from: '6', to: '5', predicate: '协作', props: [] },
  { id: 'e6', from: '2', to: '1', predicate: '支撑', props: [] },
]

let emptyMode = false
let failNeighbors = false
const visited = []
const errors = []

await fs.mkdir(out, { recursive: true })
const browser = await chromium.launch({ channel: 'chrome', headless: true })
const page = await browser.newPage({ viewport: { width: 1460, height: 940 }, reducedMotion: 'reduce' })
page.setDefaultTimeout(7000)
page.on('pageerror', e => {
  errors.push(e.message)
  console.error('Page error:', e.message)
})

await page.addInitScript(() => {
  window.__RUKKSH_LOCAL_TOKEN__ = 'fixture'
  localStorage.setItem('rukksh.theme.v4', JSON.stringify({
    v: 4, themeId: 'old', schemeMode: 'system', override: { seed: {} }, mono: { sidebar: false, hideChrome: false },
  }))
})

await page.context().route('**/*', async route => {
  const req = route.request()
  const url = new URL(req.url())
  const p = url.pathname
  if (url.origin !== 'http://kg-ui.test') return route.abort()
  if (!p.startsWith('/api/')) {
    const file = path.resolve(dist, p === '/' ? 'index.html' : '.' + p)
    if (!file.startsWith(dist + path.sep)) return route.abort()
    try { return await route.fulfill({ path: file }) } catch { return route.fulfill({ status: 404, body: '' }) }
  }
  visited.push(`${req.method()} ${p}${url.search}`)
  const json = value => route.fulfill({ json: value })
  if (p.endsWith('/events') || p === '/api/events/stream') return route.fulfill({ contentType: 'text/event-stream', body: '' })
  if (p === '/api/web/browser/stream') return route.abort()
  if (p === '/api/auth/me') return json({ id: 'fixture', username: 'fixture', role: 'admin' })
  if (p === '/api/settings') return json({ models: [], defaultModelId: 'env', embedding: { mode: 'llm' }, rerank: { mode: 'off' } })
  if (p === '/api/agents/peers') return json([{ id: 'builtin', name: '核心助手', builtin: true, terminals: [] }])
  if (p === '/api/agents/working') return json([])
  if (p === '/api/sessions') return json([])
  if (p === '/api/groups') return json([])

  if (p === '/api/graph/entities' && req.method() === 'GET') {
    if (emptyMode) return json([])
    const q = (url.searchParams.get('q') || '').trim().toLowerCase()
    if (!q) return json(nodesStore)
    const all = [...nodesStore, extraNode]
    return json(all.filter(n => n.name.toLowerCase().includes(q) || n.type.toLowerCase().includes(q)))
  }
  if (p === '/api/graph/entities' && req.method() === 'POST') {
    const body = JSON.parse(req.postData() || '{}')
    const created = {
      id: String(nodesStore.length + 10),
      name: body.name,
      type: body.type || 'CONCEPT',
      props: [],
      createdAt: Date.now(),
      updatedAt: Date.now(),
    }
    nodesStore = [created, ...nodesStore]
    return json(created)
  }
  if (p === '/api/graph/anchors') {
    if (emptyMode) return json({ nodes: [], edges: [] })
    const anchors = nodesStore.filter(n => n.type === 'ANCHOR')
    const ids = new Set(anchors.map(n => n.id))
    return json({ nodes: anchors, edges: edgesStore.filter(e => ids.has(e.from) && ids.has(e.to)) })
  }
  if (p === '/api/graph/neighbors') {
    if (failNeighbors) return route.fulfill({ status: 503, body: '图谱服务暂时不可用' })
    if (emptyMode) return json({ nodes: [], edges: [] })
    const entityId = url.searchParams.get('entityId')
    const depth = Number(url.searchParams.get('depth') || '2')
    if (entityId === '4' && depth === 1) {
      // Simulate incremental 1-hop expansion discovering extraNode.
      if (!nodesStore.some(n => n.id === extraNode.id)) {
        nodesStore = [...nodesStore, extraNode]
      }
      if (!edgesStore.some(e => e.id === 'e7')) {
        edgesStore = [...edgesStore, { id: 'e7', from: '4', to: extraNode.id, predicate: '导出至', props: [] }]
      }
    }
    if (depth === 1) {
      const touching = edgesStore.filter(e => e.from === entityId || e.to === entityId)
      const ids = new Set([entityId])
      for (const e of touching) { ids.add(e.from); ids.add(e.to) }
      return json({
        nodes: nodesStore.filter(n => ids.has(n.id)),
        edges: touching,
      })
    }
    return json({ nodes: nodesStore, edges: edgesStore })
  }
  if (p === '/api/graph/relations' && req.method() === 'POST') {
    const body = JSON.parse(req.postData() || '{}')
    let target = nodesStore.find(n => n.name === body.name)
    if (!target) {
      target = { id: String(nodesStore.length + 20), name: body.name, type: 'CONCEPT', props: [], createdAt: Date.now(), updatedAt: Date.now() }
      nodesStore = [...nodesStore, target]
    }
    const edge = { id: 'e-new-' + edgesStore.length, from: body.subjectId, to: target.id, predicate: body.predicate || 'relates_to', props: [] }
    edgesStore = [...edgesStore, edge]
    return json(edge)
  }
  const entPropMatch = /^\/api\/graph\/entities\/([^/]+)\/props$/.exec(p)
  if (entPropMatch && req.method() === 'PUT') {
    const id = decodeURIComponent(entPropMatch[1])
    const body = JSON.parse(req.postData() || '[]')
    nodesStore = nodesStore.map(n => (n.id === id ? { ...n, props: body } : n))
    return json(body)
  }
  const relPropMatch = /^\/api\/graph\/relations\/([^/]+)\/props$/.exec(p)
  if (relPropMatch && req.method() === 'PUT') {
    const id = decodeURIComponent(relPropMatch[1])
    const body = JSON.parse(req.postData() || '[]')
    edgesStore = edgesStore.map(e => (e.id === id ? { ...e, props: body } : e))
    return json(body)
  }

  // Memory Nebula endpoints for cross-link navigation test
  if (p === '/api/memory/items') return json([])
  if (p === '/api/memory/observation/working') return json([])
  if (p === '/api/memory/graph/topology') {
    return json({
      nodes: nodesStore.map(n => ({ id: n.id, name: n.name, type: n.type, namespace: 'knowledge', createdAt: n.createdAt })),
      edges: edgesStore.map((e, i) => ({ id: e.id, from: e.from, to: e.to, predicate: e.predicate, claimId: i + 1, sourceClaim: null })),
    })
  }
  return json([])
})

const host = page.locator('.iw-window')
const ready = () => page.waitForFunction(() => {
  const c = document.querySelector('.kg-map canvas')
  return c?.width && c.height && c.getContext('2d').getImageData(0, 0, c.width, c.height).data.some(v => v)
})
const shot = async name => {
  await host.screenshot({ path: path.join(out, name + '.png'), animations: 'disabled' })
  const overflow = await page.locator('.dash-win__pane').evaluate(el => el.scrollWidth - el.clientWidth)
  assert.ok(overflow <= 1, `${name} horizontal overflow: ${overflow}`)
}
const openGraph = async () => {
  if (page.url() === 'http://kg-ui.test/#/graph') await page.reload()
  else await page.goto('http://kg-ui.test/#/graph')
}

try {
  // 1. Landing state (light mode): canvas + Entity Index (mirrors Memory Nebula landing)
  await page.goto('http://kg-ui.test/#/graph')
  await ready()
  const canvas = page.locator('.kg-map canvas')
  assert.equal(await canvas.getAttribute('data-nodes'), '6')
  assert.equal(await canvas.getAttribute('data-links'), '6')
  await page.locator('.kg-index-tabs').getByText('实体索引').waitFor()
  await shot('01-light-index')

  // 2. Dark mode landing screenshot
  await page.emulateMedia({ colorScheme: 'dark' })
  await page.locator('html[data-scheme=dark]').waitFor()
  await shot('02-dark-index')
  await page.emulateMedia({ colorScheme: 'light' })
  await page.locator('html[data-scheme=light]').waitFor()

  // 3. Select entity from index -> Entity Inspector (mirrors Memory Nebula preview!)
  await page.locator('.kg-result').filter({ hasText: '星河计划' }).click()
  await page.locator('.kg-preview h3').getByText('星河计划').waitFor()
  await page.locator('.kg-preview').getByText('推进中').waitFor()
  await shot('03-light-entity-inspector')

  // Edit and save entity props
  await page.locator('.kg-preview').getByRole('button', { name: '编辑' }).click()
  await page.locator('.kg-preview').getByRole('button', { name: '+ 添加' }).click()
  await page.getByLabel('属性 3 键名').fill('负责人')
  await page.getByLabel('属性 负责人 值').fill('核心助手')
  await page.locator('.kg-preview').getByRole('button', { name: '保存' }).click()
  await page.locator('.kg-props-dl').getByText('核心助手').waitFor()

  // Add a new relation inline
  await page.locator('.kg-preview-actions').getByRole('button', { name: '新增关系' }).click()
  await page.getByLabel('目标实体名称').fill('知识库规范')
  await page.getByLabel('关系谓词', { exact: true }).fill('遵循')
  await page.locator('.kg-rel-form').getByRole('button', { name: '添加' }).click()
  await page.locator('.kg-neighbor-btn').filter({ hasText: '知识库规范' }).waitFor()

  // Dark mode with Entity Inspector open
  await page.emulateMedia({ colorScheme: 'dark' })
  await page.locator('html[data-scheme=dark]').waitFor()
  await shot('04-dark-entity-inspector')
  await page.emulateMedia({ colorScheme: 'light' })
  await page.locator('html[data-scheme=light]').waitFor()

  // Close inspector via Escape (Dashboard window MUST stay open!)
  await page.keyboard.press('Escape')
  await page.locator('.kg-index-tabs').waitFor()
  assert.ok(await host.isVisible(), 'Escape should close inspector before closing Dashboard window')

  // 4. Switch to Relations tab in index & inspect a relation
  await page.locator('.kg-index-tabs button').filter({ hasText: '关系' }).click()
  await page.locator('.kg-result').filter({ hasText: '包含' }).click()
  await page.locator('.kg-preview h3').getByText('包含').waitFor()
  await page.locator('.kg-endpoints').getByText('星河计划').waitFor()
  await shot('05-light-relation-inspector')

  // Click endpoint to jump to entity inspector
  await page.locator('.kg-endpoints button').filter({ hasText: '研究笔记' }).click()
  await page.locator('.kg-preview h3').getByText('研究笔记').waitFor()
  await page.getByRole('button', { name: '关闭图谱详情' }).click()

  // 5. Type legend filter + predicate filter + clear filter
  await page.locator('.kg-legend button').filter({ hasText: 'ANCHOR' }).click()
  assert.equal(await canvas.getAttribute('data-nodes'), '2')
  await page.locator('.kg-index').getByRole('button', { name: '清除筛选' }).click()
  await page.getByRole('combobox', { name: '筛选关系谓词', exact: true }).click()
  await page.getByRole('listbox', { name: '筛选关系谓词', exact: true }).getByRole('option', { name: /^包含/ }).click()
  assert.equal(await canvas.getAttribute('data-links'), '1')
  await page.locator('.kg-index').getByRole('button', { name: '清除筛选' }).click()

  // 6. All Anchors mode + Hop depth selector
  await page.getByRole('button', { name: '全部锚点' }).click()
  assert.equal(await page.getByRole('button', { name: '全部锚点' }).getAttribute('aria-pressed'), 'true')
  await page.locator('.kg-map canvas[data-nodes="2"]').waitFor()

  // 7. Search entity autocomplete & recenter
  const searchInput = page.getByLabel('搜索实体')
  await searchInput.fill('工作台')
  await page.locator('.kg-search-pop').getByRole('option', { name: /工作台/ }).click()
  await page.locator('.kg-preview h3').getByText('工作台').waitFor()

  // 1-hop expand from 工作台 discovers 归档仓库
  await page.locator('.kg-preview-actions').getByRole('button', { name: '展开一层' }).click()
  await page.locator('.kg-neighbor-btn').filter({ hasText: '归档仓库' }).waitFor()

  // 8. Create Entity modal (open, quick chip, submit)
  await page.getByRole('button', { name: '新增实体' }).click()
  const dialog = page.getByRole('dialog', { name: '新增实体' })
  await dialog.waitFor()
  await shot('06-create-entity-modal')
  await dialog.locator('#new-entity-name').fill('新星系节点')
  await dialog.locator('.kg-type-chips button', { hasText: 'PROJECT' }).click()
  await dialog.getByRole('button', { name: '创建实体' }).click()
  await dialog.waitFor({ state: 'detached' })
  await page.locator('.kg-preview h3').getByText('新星系节点').waitFor()

  // 9. Wide (expand canvas) mode & viewport tool buttons & help popover
  await page.getByRole('button', { name: '展开图谱' }).click()
  assert.equal(await page.locator('.kg-index').count(), 0)
  await page.getByRole('button', { name: '放大图谱' }).click()
  await page.getByRole('button', { name: '重置图谱视角' }).click()
  await page.locator('.kg-help summary').click()
  await page.keyboard.press('Escape') // closes help first
  assert.equal(await page.locator('.kg-index').count(), 0)
  await page.keyboard.press('Escape') // exits wide mode
  await page.locator('.kg-index').waitFor()

  // 10. Narrow responsive layouts (390px and 320px)
  nodesStore = structuredClone(baseNodes)
  edgesStore = edgesStore.slice(0, 6)
  for (const width of [390, 320]) {
    await page.setViewportSize({ width, height: 785 })
    await openGraph()
    await ready()
    await shot(`07-narrow-${width}`)
  }

  // 11. Error banner & Empty state
  await page.setViewportSize({ width: 1460, height: 940 })
  failNeighbors = true
  await openGraph()
  await page.locator('.kg-error').getByText(/图谱服务暂时不可用/).waitFor()
  failNeighbors = false
  emptyMode = true
  await page.getByRole('button', { name: '重试' }).click()
  await page.getByText('知识库还没有实体').waitFor()
  await shot('08-empty-state')

  assert.deepEqual(errors, [])
  console.log('Knowledge Graph UI redesign browser checks passed:', {
    requests: visited.length,
    output: out,
  })
} catch (e) {
  await page.screenshot({ path: path.join(out, 'failure.png') })
  throw e
} finally {
  await browser.close()
}
