import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const dist = path.resolve(frontend, 'dist')
const out = path.resolve(frontend, '../backend/target/memory-galaxy')
const { chromium } = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))('playwright')
const now = Date.now()
const peers = ['主智能体', '研究员', '设计师'].map((name, i) => ({ id: ['builtin', 'research', 'design'][i], name, builtin: !i, terminals: [] }))
const nodes = ['星河计划', '研究笔记', '知识索引', '工作台', '用户'].map((name, i) =>
  ({ id: String(i + 1), name, namespace: 'knowledge', type: i === 4 ? 'ANCHOR' : 'CONCEPT', createdAt: now - i * 3000 }))
const edges = ['包含', '归档至', '引用'].map((predicate, i) => ({
  id: String(i), from: String(i + 1), to: String(i + 2), predicate, claimId: i + 1, sourceClaim: null,
}))
const items = ['每周整理研究笔记', '索引按日期归档', '工作台文档链接', '中文回复偏好', '发布流程', '日程摘要',
  '图谱布局说明', '自动保存草稿', '项目结构', '常用配色', '权限划分', '正文排版', '摘要长度', '会议纪要'].map((title, i) => ({
  id: i + 1, title, body: '记录项目中的决策、证据和具体执行步骤。', active: true, status: 'active', layer: 'L' + (i % 4 + 1),
  agentId: i === 3 ? null : peers[i % 3].id, scope: 'fact', scopeLabel: '事实', owner: i === 3 ? 'USER' : 'AGENT',
  domain: i === 3 ? 'USER_PROFILE' : 'AGENT', confidence: .8, identity: 'REAL', version: 1, pinned: i === 0,
  createdAt: now - i * 25000, updatedAt: now, sourceRefs: i === 0 ? '[{"ref":"memory_work:1"}]' : null,
  validUntil: i === 1 ? now + 3600000 : null, sessionId: i === 0 ? 'session-a' : null,
}))
const work = ['确认接口格式', '预览配色', '保存执行结果', '检查输入', '等待回放'].map((title, i) => ({
  id: i + 1, title, body: '已检查图谱字段。', sessionId: 'session-a', taskId: 71, agentId: peers[i % 3].id,
  kind: ['temp_conclusion', 'progress', 'tool_result', 'decision_in_flight', 'progress'][i],
  status: ['distilled', 'open', 'closed', 'archived', 'open'][i], expiresAt: i === 4 ? now - 1000 : null,
  createdAt: now - i * 6000, updatedAt: now,
}))
const snapshots = ['15','14','13','12'].map((turnId, i) => ({ turnId, agentId: peers[i % 3].id, itemIds: [1, 3],
  itemCount: 2, workCount: 3, watermark: 15, budgetTokens: 313, builtAt: now - i * 50000, complete: true }))
let failGraph = false, empty = false, large = false
const errors = [], visited = []
await fs.mkdir(out, { recursive: true })
const browser = await chromium.launch({ channel: 'chrome', headless: true })
const page = await browser.newPage({ viewport: { width: 1460, height: 940 }, reducedMotion: 'reduce' })
page.setDefaultTimeout(6500)
page.on('pageerror', e => { errors.push(e.message); console.log('Page error', e.message) })
await page.addInitScript(() => {
  window.__RUKKSH_LOCAL_TOKEN__ = 'fixture'
  localStorage.setItem('rukksh.theme.v4', JSON.stringify({ v: 4, themeId: 'old', schemeMode: 'system', override: { seed: {} }, mono: { sidebar: false, hideChrome: false } }))
})
await page.context().route('**/*', async route => {
  const req = route.request(), url = new URL(req.url()), p = url.pathname
  if (url.origin !== 'http://memory.test') return route.abort()
  if (!p.startsWith('/api/')) {
    const file = path.resolve(dist, p === '/' ? 'index.html' : '.' + p)
    if (!file.startsWith(dist + path.sep)) return route.abort()
    try { return await route.fulfill({ path: file }) } catch { return route.fulfill({ status: 404, body: '' }) }
  }
  visited.push(p + url.search)
  const json = value => route.fulfill({ json: value })
  if (p.endsWith('/events')) return route.fulfill({ contentType: 'text/event-stream', body: '' })
  if (p === '/api/auth/me') return json({ id: 'fixture', username: 'fixture', role: 'admin' })
  if (p === '/api/settings') return json({ models: [], defaultModelId: 'env', embedding: { mode: 'llm' }, rerank: { mode: 'off' } })
  if (p === '/api/agents/peers') return json(peers)
  if (p === '/api/sessions') return json([{ id: 'session-a', title: '记忆项目', agentId: 'builtin', generating: false }])
  if (p === '/api/memory/items') return json(empty ? [] : items)
  if (p === '/api/memory/graph/topology') return failGraph ? route.fulfill({ status: 503, body: '图谱维护' }) : json(empty ? { nodes: [], edges: [] } : { nodes, edges })
  if (p === '/api/graph/entities') return json(nodes)
  if (p === '/api/graph/neighbors') return json({ nodes, edges })
  if (large && p === '/api/memory/observation/working') {
    const cursor = Number(url.searchParams.get('beforeId')) || 230
    return json(Array.from({ length: Math.min(200, cursor - 1) }, (_, i) => ({ ...work[0], id: cursor - i - 1, title: '状态 #' + (cursor - i - 1) })))
  }
  if (p === '/api/memory/observation/working' || p === '/api/memory/working-set') return json(empty ? [] : work)
  if (p === '/api/memory/observation/snapshots') return json(snapshots)
  if (p.startsWith('/api/memory/observation/snapshots/')) return json({
    summary: snapshots.find(s => s.turnId === p.split('/').pop()), itemIds: [1, 3], content: { items: items.slice(0, 2), work },
    requests: [{ round: 1, requestRecorded: true, memorySectionPresent: true, memoryText: '已送达的记忆片段', responseRecorded: true }],
  })
  if (p === '/api/memory/observation/visibility') return json({ context: Object.fromEntries(url.searchParams), checkedAt: now,
    entries: [{ itemId: 1, reasons: ['已授权'], editableByAgent: false }], work })
  if (p === '/api/memory/health') return json({ grade: 'ok', pollution: { alerts: [] }, crowding: { alerts: [], domains: [] }, drift: { alerts: [], recent: [] } })
  if (p === '/api/memory/metrics') return json({ budgetEvicted: 0, writeConflict: 1, crossDomainBlocked: 0, snapshotCoverage: 1 })
  if (p === '/api/memory/summary') return json({ pendingCandidates: 2, active: 14, total: 14 })
  if (p === '/api/memory/catalog') return json({ counts: { remembered: 14, history: 0, recent: 14, attention: 1 }, attention: [], entries: [{ item: items[0] }], total: 14, checkedAt: now })
  return json([])
})
const button = name => page.getByRole('button', { name, exact: true })
const host = page.locator('.iw-window')
const shot = async name => {
  await host.screenshot({ path: path.join(out, name + '.png'), animations: 'disabled' })
  const overflow = await page.locator('.dash-win__pane').evaluate(el => el.scrollWidth - el.clientWidth)
  assert.ok(overflow <= 1, name + ' overflow ' + overflow)
}
const ready = () => page.waitForFunction(() => {
  const c = document.querySelector('.mg-map canvas')
  return c?.width && c.height && c.getContext('2d').getImageData(0,0,c.width,c.height).data.some(v => v)
})
const home = async () => { if (page.url() === 'http://memory.test/#/memory') await page.reload(); else await page.goto('http://memory.test/#/memory'); await ready() }
try {
  await home()
  const canvas = page.locator('.mg-map canvas')
  assert.equal(await canvas.getAttribute('data-nodes'), '30')
  await shot('light')
  const local = page.locator('.mg-legend button').filter({ hasText: '会话记忆' })
  assert.equal(await local.innerText().then(t => t.replace(/\s/g, '')), '会话记忆3')
  await local.click()
  assert.equal(await page.locator('.mem-galaxy-result[data-kind=conversation]').count(), 3)
  await local.click()
  await page.getByLabel('搜索记忆').fill('知识索引')
  await page.locator('canvas[data-nodes="1"]').waitFor()
  await page.waitForFunction(() => {
    const c = document.querySelector('canvas[data-nodes="1"]')
    return c?.getContext('2d').getImageData(c.width / 2, c.height / 2, 1, 1).data[3] === 255
  })
  await canvas.click()
  await page.locator('.mg-preview h3').getByText('知识索引').waitFor()
  await button('关闭记忆预览').click()
  await button('清除筛选').click()
  await ready()
  await button('查看关联 · 每周整理研究笔记').click()
  await page.locator('.mg-preview section').getByText(/主语/).waitFor()
  await button('关闭记忆预览').click()
  await page.locator('.mg-help summary').click()
  await page.keyboard.press('Escape')
  assert.ok(await canvas.isVisible())
  await page.mouse.move(0, 0)
  await page.emulateMedia({ colorScheme: 'dark' })
  await page.locator('html[data-scheme=dark]').waitFor()
  await shot('dark')
  await page.emulateMedia({ colorScheme: 'light' })
  await button('放大星云').click()
  await button('重置星云视角').click()
  await page.getByRole('combobox', { name: '短期记忆状态', exact: true }).click()
  await page.getByRole('listbox', { name: '短期记忆状态', exact: true }).getByRole('option', { name: '已过期', exact: true }).click()
  assert.equal(await page.locator('.mem-galaxy-result').count(), 1)
  await page.getByText('等待回放', { exact: true }).click()
  await page.locator('.mg-preview').getByText(/已过期/).waitFor()
  await page.keyboard.press('Escape')
  await button('清除筛选').click()
  await page.getByLabel('搜索记忆').fill('确认接口格式')
  await page.locator('.mem-galaxy-result').click()
  await page.locator('.mg-preview section button').filter({ hasText: '提炼来源' }).click()
  await button('查看详情').click()
  await button('关闭详情').click()
  await button('关闭记忆预览').click()
  await page.locator('.mem-galaxy-result').filter({ hasText: '确认接口格式' }).click()
  await shot('short')
  await page.getByRole('link', { name: '管理工作集' }).click()
  await page.locator('.mem-workbench').waitFor()
  assert.ok(visited.some(p => p.includes('/working-set?sessionId=session-a')))
  await Promise.all([
    page.waitForResponse(res => res.url().includes('/working-set?sessionId=session-a')),
    button('刷新观察').click(),
  ])
  await shot('working')
  await page.getByRole('link', { name: '记忆星云' }).click()
  await ready()
  await page.locator('.mem-galaxy-result').filter({ hasText: '研究笔记' }).filter({ hasText: 'CONCEPT' }).click()
  await page.getByRole('link', { name: '在知识图谱中打开' }).click()
  await page.locator('[data-page=graph]').waitFor()
  await page.getByText('复制', { exact: true }).first().waitFor()
  assert.ok(visited.includes('/api/graph/neighbors?entityId=2&depth=1'))
  assert.equal(page.url(), 'http://memory.test/#/memory')
  await shot('knowledge')
  await page.getByRole('link', { name: '在记忆星云中查看' }).click()
  await page.locator('.mg-preview h3').getByText('研究笔记').waitFor()
  await page.locator('.mg-preview section').getByText(/包含/).waitFor()
  assert.equal(page.url(), 'http://memory.test/#/memory')
  await home()
  await page.getByRole('link', { name: '运行时观察' }).click()
  await page.locator('.mem-run').first().waitFor()
  await shot('ops')
  await page.emulateMedia({ colorScheme: 'dark' })
  await page.locator('html[data-scheme=dark]').waitFor()
  await shot('ops-dark')
  await page.emulateMedia({ colorScheme: 'light' })
  await page.locator('.mem-run').nth(1).click()
  await page.getByText('执行 14', { exact: true }).waitFor()
  await page.getByText('已送达的记忆片段').waitFor()
  assert.equal(await page.locator('.dash-win__pane').evaluate(el => el.scrollTop), 0)
  await shot('replay')
  await button('运行概览').click()
  await page.locator('.mem-layer.layer-L2').click()
  await page.locator('.mem-item').first().waitFor()
  assert.equal(await page.locator('.mem-item').count(), 4)
  await shot('catalog')
  await button('保留与到期').click()
  await page.locator('.mem-home-card').waitFor()
  await button('Agent 视角').click()
  await page.getByText(/可读原因/).waitFor()
  await shot('agent')
  await button('添加记忆').click()
  await button('新增').waitFor()
  await shot('add')
  const draft = page.locator('.mem-workbench').getByLabel('标题（可选）', { exact: true })
  await draft.fill('保留未提交的标题')
  await Promise.all([
    page.waitForResponse(res => res.url().endsWith('/api/memory/summary')),
    button('刷新观察').click(),
  ])
  assert.equal(await draft.inputValue(), '保留未提交的标题')
  for (const width of [390, 320]) {
    await page.setViewportSize({ width, height: 785 })
    await home()
    await shot('narrow-' + width)
    await page.getByRole('link', { name: '运行时观察' }).click()
    await page.locator('.mem-run').first().waitFor()
    await shot('ops-' + width)
    await button('记忆目录').click()
    await shot('catalog-' + width)
    await button('添加记忆').click()
    await shot('add-' + width)
  }
  await page.setViewportSize({ width: 1440, height: 890 })
  large = true
  await home()
  assert.ok(visited.some(p => p.endsWith('beforeId=30')))
  await page.getByLabel('搜索记忆').fill('状态 #1')
  await page.locator('.mem-galaxy-result').filter({ has: page.getByText('状态 #1', { exact: true }) }).waitFor()
  large = false
  failGraph = true
  await home()
  await page.getByText(/图谱维护/).waitFor()
  assert.ok(await page.locator('.mem-galaxy-result').count())
  failGraph = false
  empty = true
  await button('刷新星云').click()
  await page.getByText('还没有记忆或知识实体').waitFor()
  assert.deepEqual(errors, [])
  console.log('Galaxy, cross-links, replay, permissions, governance, themes, narrow panes, error and empty states passed.')
} catch (e) {
  await page.screenshot({ path: path.join(out, 'failure.png') })
  throw e
} finally { await browser.close() }
