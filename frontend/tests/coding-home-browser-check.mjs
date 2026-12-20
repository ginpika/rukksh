import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const dist = path.join(frontend, 'dist')
const out = path.resolve(frontend, '../backend/target/coding-home-check')
await fs.mkdir(out, { recursive: true })
const { chromium } = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))('playwright')
const browser = await chromium.launch({ channel: 'chrome', headless: true })
const project = { id: 'repo', name: '订单服务', workspaceId: 'w1', workspaceName: '开发容器', directory: 'app', kind: 'docker', enabled: true }
const peers = ['builtin', 'member'].map((id, sort) => ({ id, sort, name: sort ? '小林' : '主助手', builtin: !sort, modelId: sort ? 'member-model' : 'm1', terminals: [] }))
peers[1].avatar = 'data:image/svg+xml,' + encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><rect width="24" height="24" fill="#458970"/><path d="M12 4 4 17h16Z" fill="white"/></svg>')
const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
const errors = [], posts = []
page.setDefaultTimeout(7500)
page.on('pageerror', e => errors.push(e.message))
let run
const decisions = []
let diffHash = 'initial'
const messages = []
const files = [
  { path: 'frontend/src/pages/agent/ComposerModelPicker.tsx', kind: 'modified', additions: 1, deletions: 1 },
  { path: 'frontend/tests/composer-model-picker-browser-check.mjs', kind: 'modified', additions: 1, deletions: 0 },
]
const card = { id: 'chat-run', messageId: 2, status: 'REVIEWABLE', canUndo: true, files, artifactHash: 'hash', validationStatus: 'PASSED' }
const event = (name, payload) => 'event: ' + name + '\ndata: ' + JSON.stringify(payload) + '\n\n'
let ready = false
await page.route('**/*', async route => {
  const req = route.request(), { origin, pathname: p } = new URL(req.url())
  if (origin !== 'http://fixture.test') return route.abort()
  if (!p.startsWith('/api/')) {
    const file = path.resolve(dist, p === '/' ? 'index.html' : '.' + p)
    if (!file.startsWith(dist + path.sep)) return route.abort()
    return route.fulfill({ path: file })
  }
  const json = value => route.fulfill({ json: value })
  if (p === '/api/auth/me') return json({ id: 'user', username: 'user', nickname: '用户', role: 'user' })
  if (p === '/api/agents/peers') return json(peers)
  if (p === '/api/settings') return json({ models: [], embedding: { mode: 'llm' }, rerank: { mode: 'off' } })
  if (p === '/api/sessions') return json([{ id: 'chat', agentId: 'member', projectId: 'p1', title: '修复订单', updatedAt: '2026-12-15T12:00:00Z' }])
  if (p === '/api/sessions/chat/messages') return json(messages)
  if (p === '/api/chat/stream') {
    messages.push({ id: 1, role: 'user', content: '调整模型选择器并补齐测试' }, { id: 2, role: 'assistant', content: '已修改模型选择器并补充回归测试。' })
    return route.fulfill({ contentType: 'text/event-stream', body: event('meta', { sessionId: 'chat', messageId: 1 }) +
      event('done', { sessionId: 'chat', messageId: 1, message: messages[1].content, success: true }) })
  }
  if (p.endsWith('/live')) return json({ running: false, content: '', trace: [] })
  if (p.endsWith('/chats/chat/progress')) return json(messages.length ? [{ ...card, mode: 'EDIT', status: ready ? card.status : 'RUNNING' }] : [])
  if (p.endsWith('/chats/chat/changes')) return json(ready && messages.length ? [card] : [])
  if (p === '/api/projects/workspace-bindings') return json([{ projectId: 'p1', repositoryId: 'repo', workspaceId: 'w1', enabled: true }])
  if (p === '/api/coding/capabilities') return json({ enabled: true, agent: peers[0], maxRunMinutes: 30 })
  if (p === '/api/coding/projects') return json([project])
  if (p.endsWith('/files')) return json({ entries: [], path: '.' })
  if (p.endsWith('/events/stream') || p === '/api/sessions/events') return route.fulfill({ contentType: 'text/event-stream', body: '' })
  if (p.startsWith('/api/coding/') && req.method() === 'POST') {
    const body = req.postDataJSON()
    if (p.endsWith('/command-decision')) { decisions.push(body); return json({ ok: true }) }
    posts.push({ p, body, key: req.headers()['idempotency-key'] })
    if (p === '/api/coding/runs') run = { ...body, id: 'r1', taskId: 1, modelId: 'member-model', sessionId: 's1', round: 1,
      status: 'RUNNING', validationStatus: 'NOT_RUN', createdAt: 1, updatedAt: 1, attempt: 1 }
    if (p.endsWith('/messages')) run = { ...run, updatedAt: 2, status: 'REVIEWABLE', artifactHash: 'hash', validationStatus: 'PASSED', answer: '订单金额已修复。' }
    if (p.endsWith('/accept')) card.status = 'COMPLETED'
    if (p.endsWith('/undo')) { card.status = 'REVERTED'; card.canUndo = false }
    return json(run || card)
  }
  const session = { id: 's1', repositoryId: 'repo', lastRunId: 'r1', title: '检查订单', createdAt: 1, updatedAt: 1 }
  if (p.endsWith('/runs') || p.endsWith('/progress')) return json(run ? [run] : [])
  if (p.endsWith('/events') && run?.prompt === '检查订单') {
    const events = [{ id: 1, type: 'command.requested', payload: JSON.stringify({ requestId: 'first', attempt: 1, command: 'npm test' }) }]
    if (decisions.length) events.push({ id: 2, type: 'command.resolved', payload: JSON.stringify({ requestId: 'first', attempt: 1, outcome: 'denied' }) },
      { id: 3, type: 'command.requested', payload: JSON.stringify({ requestId: 'second', attempt: 1, command: 'npm run build' }) })
    if (decisions.length > 1) events.push({ id: 4, type: 'command.resolved', payload: JSON.stringify({ requestId: 'second', attempt: 1, outcome: 'allowed' }) })
    return json(events.filter(event => event.id > Number(new URL(req.url()).searchParams.get('after') || 0)))
  }
  if (p.endsWith('/runs/r1')) return json(run)
  if (p.endsWith('/session')) return json(session)
  if (p.endsWith('/sessions')) return json(run ? [session] : [])
  if (p.endsWith('/permissions')) return json({ autoReview: true })
  if (p.endsWith('/diff')) return json({ artifactHash: diffHash, changes: files, patch: '-old\n+fixed' })
  return json([])
})

try {
  await page.goto('http://fixture.test/#/')
  await page.locator('.sl-agents__peer').filter({ hasText: '小林' }).click()
  const home = page.locator('.sl-chat__main')
  const ide = page.locator('[data-internal-window] .coding-page')
  const input = scope => scope.getByLabel('编程任务或补充指令')
  const composer = home.getByRole('textbox', { name: '给 小林 发消息' })
  await composer.fill('调整模型选择器并补齐测试')
  assert.equal(await home.getByRole('button', { name: '编程会话' }).count(), 0)
  assert.equal(await home.getByRole('link', { name: 'IDE', exact: true }).count(), 0)
  await composer.press('Enter')
  await home.getByText('已修改模型选择器并补充回归测试。').waitFor()
  await home.locator('.sl-code-progress').waitFor()
  ready = true
  const changes = home.getByRole('region', { name: '文件变更' })
  await changes.getByText('已编辑 2 个文件').waitFor()
  await changes.getByText('+2', { exact: true }).waitFor()
  assert.equal(await changes.locator('li').count(), 2)
  assert.equal(await changes.locator('li').first().locator('bdi').textContent(), files[0].path)
  assert.equal(await home.locator('.sl-code-progress,.coding-page').count(), 0)
  await composer.fill('尚未发送的日常对话')
  await page.screenshot({ path: path.join(out, 'chat.png') })
  await changes.screenshot({ path: path.join(out, 'card.png') })
  await changes.getByRole('button', { name: '查看变更' }).click()
  await changes.getByText('变更已更新，请重新查看。').waitFor()
  assert.equal(posts.length, 0)
  diffHash = 'hash'
  await changes.getByRole('button', { name: '查看变更' }).click()
  await changes.getByText('+fixed', { exact: true }).waitFor()
  await changes.screenshot({ path: path.join(out, 'preview.png') })
  await changes.getByRole('button', { name: '应用变更' }).click()
  await page.getByRole('button', { name: '确认应用' }).click()
  await changes.getByText('已应用', { exact: true }).waitFor()
  assert.equal(await composer.inputValue(), '尚未发送的日常对话')
  assert.deepEqual(posts[0].body, { artifactHash: 'hash' })
  messages.push({ id: 3, role: 'user', content: '下一步呢' }, { id: 4, role: 'assistant', content: '下一步可以部署。' })
  await page.reload()
  await changes.getByText('已应用', { exact: true }).waitFor()
  assert.equal(await home.locator('article').filter({ hasText: '下一步可以部署。' }).locator('.sl-changes').count(), 0)
  assert.equal(await home.locator('article').filter({ hasText: messages[1].content }).locator('.sl-changes').count(), 1)
  for (const width of [390, 320]) {
    await page.setViewportSize({ width, height: 740 })
    await page.emulateMedia({ colorScheme: 'dark' })
    await page.waitForFunction(() => document.querySelector('.sl-chat__side').getBoundingClientRect().right <= 1)
    await changes.screenshot({ path: path.join(out, 'card-' + width + '.png') })
    assert.ok(await changes.evaluate(el => [el, ...el.querySelectorAll('li,header')].every(x => x.scrollWidth <= x.clientWidth + 1)))
  }
  await changes.getByRole('button', { name: '撤销' }).click()
  await page.getByRole('button', { name: '取消', exact: true }).click()
  assert.equal(posts.length, 1)
  await changes.getByRole('button', { name: '撤销' }).click()
  await page.getByRole('button', { name: '确认撤销' }).click()
  await changes.getByText('已撤销', { exact: true }).waitFor()
  assert.deepEqual(posts[1].body, { artifactHash: 'hash', status: 'COMPLETED' })
  assert.equal(new URL(page.url()).hash, '#/')
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.evaluate(() => localStorage.setItem('rukksh.theme.v4', JSON.stringify({ v: 4, themeId: 'old', schemeMode: 'system', override: { seed: {} }, mono: { sidebar: false, hideChrome: false } })))
  await page.emulateMedia({ colorScheme: 'light', reducedMotion: 'reduce' })
  await page.goto('about:blank')
  await page.goto('http://fixture.test/#/coding?project=repo')
  await page.getByRole('button', { name: '最大化窗口' }).click()
  const welcome = ide.locator('.coding-agent-empty')
  const heading = welcome.getByRole('heading')
  const first = await heading.innerText()
  assert.equal(await welcome.getByRole('combobox').count(), 0)
  await ide.getByRole('button', { name: '新任务', exact: true }).click()
  const greeting = await heading.innerText()
  assert.ok(greeting && greeting !== first)
  const avatar = ide.locator('.coding-composer').getByRole('combobox', { name: '编程成员' })
  assert.equal(await avatar.locator('img').getAttribute('src'), '/icon-64x64.png')
  await input(ide).fill('检查订单')
  await avatar.click()
  await page.getByRole('option', { name: '主助手', selected: true }).waitFor()
  await page.screenshot({ path: path.join(out, 'ide-agent-picker.png'), animations: 'disabled' })
  await page.getByRole('combobox', { name: '搜索编程成员' }).fill('林')
  assert.equal(await page.getByRole('option').count(), 1)
  await page.getByRole('option', { name: '小林', exact: true }).click()
  await avatar.locator('img[alt="小林"]').waitFor()
  assert.equal(await input(ide).inputValue(), '检查订单')
  assert.equal(await heading.innerText(), greeting)
  assert.equal(await ide.getByRole('combobox', { name: '编程模型' }).innerText(), 'member-model')
  await page.emulateMedia({ colorScheme: 'dark', reducedMotion: 'reduce' })
  await page.setViewportSize({ width: 390, height: 844 })
  await avatar.press('Enter')
  await page.getByRole('option', { name: '小林', selected: true }).waitFor()
  await page.screenshot({ path: path.join(out, 'ide-agent-picker-mobile.png'), animations: 'disabled' })
  await page.keyboard.press('Escape')
  assert.equal(await avatar.getAttribute('aria-expanded'), 'false')
  await page.setViewportSize({ width: 1440, height: 900 })
  await ide.getByRole('button', { name: '开始', exact: true }).click()
  await ide.locator('.coding-command').getByText('npm test').waitFor()
  assert.equal(await avatar.count(), 0)
  await ide.getByRole('button', { name: '拒绝', exact: true }).click()
  await ide.locator('.coding-command').getByText('npm run build').waitFor()
  await ide.getByRole('button', { name: '允许一次' }).click()
  await ide.locator('.coding-command').waitFor({ state: 'detached' })
  assert.deepEqual(decisions, [{ requestId: 'first', allow: false }, { requestId: 'second', allow: true }])
  assert.equal(posts.at(-1).body.mode, 'INTERACTIVE')
  assert.equal(posts.at(-1).body.agentId, 'member')
  await input(ide).fill('补齐回归测试')
  await ide.getByRole('button', { name: '发送', exact: true }).click()
  await ide.getByText('订单金额已修复。').waitFor()
  await ide.getByRole('link', { name: '在首页继续编程' }).click()
  await home.getByText('订单金额已修复。').waitFor()
  assert.equal(await home.getByRole('link', { name: 'IDE', exact: true }).count(), 0)
  assert.deepEqual(errors, [])
  console.log('Inline chat changes, late completion, history, review, undo, narrow layouts and IDE commands passed.')
} catch (err) {
  console.error(errors, await page.locator('body').innerText())
  await page.screenshot({ path: path.join(out, 'error.png') })
  throw err
} finally { await browser.close() }
