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
const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
const errors = [], posts = []
page.setDefaultTimeout(7500)
page.on('pageerror', e => errors.push(e.message))
let run
const decisions = []
let diffHash = 'initial'
let lostKey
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
  if (p === '/api/projects/workspace-bindings') return json([{ projectId: 'p1', repositoryId: 'repo', workspaceId: 'w1', enabled: true }])
  if (p === '/api/coding/capabilities') return json({ enabled: true, agent: peers[0], maxRunMinutes: 30 })
  if (p === '/api/coding/projects') return json([project])
  if (p.endsWith('/files')) return json({ entries: [], path: '.' })
  if (p.endsWith('/events/stream') || p === '/api/sessions/events') return route.fulfill({ contentType: 'text/event-stream', body: '' })
  if (p.startsWith('/api/coding/') && req.method() === 'POST') {
    const body = req.postDataJSON()
    if (p === '/api/coding/runs' && body.prompt === '在 IDE 完善') {
      const key = req.headers()['idempotency-key']
      if (!lostKey) {
        lostKey = key
        return route.fulfill({ status: 504, json: { message: '模拟响应丢失' } })
      }
    }
    if (p.endsWith('/command-decision')) { decisions.push(body); return json({ ok: true }) }
    posts.push({ p, body, key: req.headers()['idempotency-key'] })
    if (p === '/api/coding/runs') run = { ...body, id: 'r1', taskId: 1, modelId: 'member-model', sessionId: 's1', round: 1,
      status: 'RUNNING', validationStatus: 'NOT_RUN', createdAt: 1, updatedAt: 1, attempt: 1 }
    if (p.endsWith('/messages')) run = { ...run, updatedAt: 2, status: 'REVIEWABLE', artifactHash: 'hash', validationStatus: 'PASSED', answer: '订单金额已修复。' }
    if (p.endsWith('/accept')) run = { ...run, updatedAt: 3, status: 'COMPLETED' }
    return json(run)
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
  if (p.endsWith('/diff')) return json({ artifactHash: diffHash, changes: [{ path: 'order.ts', kind: 'modified' }], patch: '-old\n+fixed' })
  return json([])
})

try {
  await page.goto('http://fixture.test/#/')
  await page.locator('.sl-agents__peer').filter({ hasText: '小林' }).click()
  const home = page.locator('.sl-chat__main')
  const ide = page.locator('[data-internal-window] .coding-page')
  const input = scope => scope.getByLabel('编程任务或补充指令')
  await home.getByRole('textbox', { name: '给 小林 发消息' }).fill('尚未发送的日常对话')
  await home.getByRole('button', { name: '编程会话' }).click()
  await input(home).fill('检查订单')
  assert.equal(await home.getByRole('combobox', { name: '任务模式' }).count(), 0)
  await home.getByRole('button', { name: '开始', exact: true }).click()
  await home.locator('.coding-command').getByText('npm test').waitFor()
  assert.equal(await home.locator('.coding-editor,.coding-explorer,.coding-terminal').count(), 0)
  assert.equal(posts[0].body.agentId, 'member')
  assert.equal(posts[0].body.chatSessionId, 'chat')
  assert.equal(posts[0].body.mode, 'INTERACTIVE')
  assert.equal(posts[0].body.repositoryId, 'repo')
  await input(home).fill('从首页起草')
  await home.getByRole('link', { name: 'IDE', exact: true }).click()
  await ide.locator('.coding-command').getByText('npm test').waitFor()
  await ide.getByRole('button', { name: '拒绝', exact: true }).click()
  await ide.locator('.coding-command').getByText('npm run build').waitFor()
  await ide.locator('.coding-command').screenshot({ path: path.join(out, 'command.png') })
  await ide.getByRole('button', { name: '允许一次' }).click()
  await ide.locator('.coding-command').waitFor({ state: 'detached' })
  assert.deepEqual(decisions, [{ requestId: 'first', allow: false }, { requestId: 'second', allow: true }])
  assert.equal(await ide.locator('.coding-agent-name').textContent(), '小林')
  assert.equal(await input(ide).inputValue(), '从首页起草')
  await input(ide).fill('补齐回归测试')
  await ide.getByRole('button', { name: '发送', exact: true }).click()
  await ide.getByText('订单金额已修复。').waitFor()
  await ide.getByRole('link', { name: '在首页继续编程' }).click()
  await home.getByText('订单金额已修复。').waitFor()
  assert.equal(await input(home).inputValue(), '')
  await page.screenshot({ path: path.join(out, 'home.png') })
  for (const width of [390, 320]) {
    await page.setViewportSize({ width, height: 740 })
    await page.emulateMedia({ colorScheme: 'dark' })
    await page.waitForFunction(() => document.querySelector('.sl-chat__side').getBoundingClientRect().right <= 1)
    await page.screenshot({ path: path.join(out, 'home-' + width + '.png') })
    for (const selector of ['.home-code-header', '.coding-composer-controls', '.coding-agent-scroll']) {
      assert.ok(await home.locator(selector).evaluate(el => el.scrollWidth <= el.clientWidth + 1), selector + ' overflow at ' + width)
    }
  }
  await home.getByText('查看变更并应用 →').click()
  await home.getByText('+fixed', { exact: true }).waitFor()
  diffHash = 'hash'
  await home.getByRole('button', { name: '审阅并应用', exact: true }).click()
  await home.getByRole('alert').filter({ hasText: '差异已更新，请重新审阅后再应用' }).waitFor()
  assert.equal(posts.length, 2)
  assert.equal(await home.getByRole('button', { name: '确认应用变更' }).count(), 0)
  await home.getByRole('button', { name: '审阅并应用', exact: true }).click()
  await home.getByRole('button', { name: '确认应用变更' }).click()
  await home.getByText('← 返回编程会话').click()
  await home.getByText('变更已应用', { exact: true }).waitFor()
  await home.getByRole('button', { name: '返回普通对话' }).click()
  await home.locator('.sl-code-progress').filter({ hasText: '变更已应用' }).waitFor()
  assert.equal(await home.getByRole('textbox', { name: '给 小林 发消息' }).inputValue(), '尚未发送的日常对话')
  await home.locator('.sl-code-progress').click()
  await home.getByText('订单金额已修复。').waitFor()
  assert.deepEqual(posts.map(x => x.p), ['/api/coding/runs', '/api/coding/runs/r1/messages', '/api/coding/runs/r1/accept'])
  assert.equal(posts[2].body.artifactHash, 'hash')
  assert.equal(new URL(page.url()).hash, '#/')
  await page.setViewportSize({ width: 1440, height: 900 })
  await home.getByRole('button', { name: '新任务' }).click()
  await input(home).fill('先写在首页')
  assert.equal(await home.getByRole('combobox', { name: '任务模式' }).count(), 0)
  await home.getByRole('link', { name: 'IDE', exact: true }).click()
  await input(ide).waitFor()
  assert.equal(await input(ide).inputValue(), '先写在首页')
  await input(ide).fill('在 IDE 完善')
  await ide.getByRole('button', { name: '开始', exact: true }).click()
  await ide.getByRole('alert').first().waitFor()
  assert.ok(lostKey)
  await page.getByRole('button', { name: '关闭 Dashboard 窗口' }).click()
  assert.equal(await input(home).inputValue(), '在 IDE 完善')
  await home.getByRole('button', { name: '开始', exact: true }).click()
  await home.locator('.coding-user-message').getByText('在 IDE 完善').waitFor()
  assert.equal(posts.at(-1).key, lostKey)
  await home.getByRole('button', { name: '新任务' }).click()
  await input(home).fill('关窗同步')
  assert.equal(await home.getByRole('combobox', { name: '任务模式' }).count(), 0)
  await home.getByRole('link', { name: 'IDE', exact: true }).click()
  await ide.getByRole('button', { name: '开始', exact: true }).click()
  await ide.locator('.coding-user-message').getByText('关窗同步').waitFor()
  await page.getByRole('button', { name: '关闭 Dashboard 窗口' }).click()
  await home.locator('.coding-user-message').getByText('关窗同步').waitFor()
  assert.equal(posts.length, 5)
  assert.equal(posts.at(-1).body.mode, 'INTERACTIVE')
  assert.equal(posts.at(-1).body.chatSessionId, 'chat')
  await page.goto('about:blank')
  run = undefined
  await page.goto('http://fixture.test/#/coding?project=repo')
  await page.getByRole('button', { name: '最大化窗口' }).click()
  await ide.getByRole('combobox', { name: '编程成员' }).click()
  await page.getByRole('option', { name: '小林' }).click()
  await input(ide).fill('从 IDE 发起')
  await ide.getByRole('button', { name: '开始', exact: true }).click()
  await ide.getByRole('link', { name: '在首页继续编程' }).click()
  await home.locator('.coding-user-message').getByText('从 IDE 发起').waitFor()
  assert.equal(await home.locator('.coding-agent-name').textContent(), '小林')
  assert.equal(posts.length, 6)
  assert.equal(posts.at(-1).body.agentId, 'member')
  assert.equal(posts.at(-1).body.chatSessionId, undefined)
  assert.deepEqual(errors, [])
  console.log('Chat ↔ IDE, member choice, steering, stale diff rejection, hash approval, draft and narrow layouts passed.')
} catch (err) {
  console.error(errors, await page.locator('body').innerText())
  await page.screenshot({ path: path.join(out, 'error.png') })
  throw err
} finally { await browser.close() }
