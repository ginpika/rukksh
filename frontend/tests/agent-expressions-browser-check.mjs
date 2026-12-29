import assert from 'node:assert/strict'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const dist = path.join(frontend, 'dist')
const { chromium } = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))('playwright')
const browser = await chromium.launch({ channel: 'chrome', headless: true })
const sessions = ['正在工作', '另一个对话'].map((title, i) => ({
  id: 's' + i, title, updatedAt: new Date(Date.now() - i * 1000).toISOString(), agentId: 'writer', generating: i === 0,
}))
const run = { sessionId: 's0', running: true, userMessageId: 1, userText: '开始', trace: [], content: '', activeTools: [], round: 0 }
try {
  const page = await browser.newPage({ reducedMotion: 'reduce' })
  page.setDefaultTimeout(5000)
  const errors = []
  page.on('pageerror', e => errors.push(e.message))
  await page.addInitScript(snapshot => {
    window.__RUKKSH_LOCAL_TOKEN__ = 'fixture'
    localStorage.setItem('rukksh.agent.lastSession', 's0')
    const original = window.fetch
    window.fetch = (url, init) => {
      if (!String(url).endsWith('/api/sessions/s0/live/stream')) return original(url, init)
      const body = new ReadableStream({ start(controller) {
        const emit = (name, data) => controller.enqueue(new TextEncoder().encode('event: ' + name + '\ndata: ' + JSON.stringify(data) + '\n\n'))
        emit('snapshot', snapshot)
        window.emitChat = emit
        window.reactFace = (expression, agentId = 'writer') => emit('expression', { agentId, expression })
      } })
      return Promise.resolve(new Response(body, { headers: { 'Content-Type': 'text/event-stream' } }))
    }
  }, run)
  await page.route('**/*', async route => {
    const url = new URL(route.request().url()), p = url.pathname
    if (url.origin !== 'http://expression.test') return route.abort()
    if (!p.startsWith('/api/')) {
      const file = path.resolve(dist, p === '/' ? 'index.html' : '.' + p)
      if (!file.startsWith(dist + path.sep)) return route.abort()
      try { return await route.fulfill({ path: file }) } catch { return route.fulfill({ status: 404 }) }
    }
    const json = value => route.fulfill({ json: value })
    if (p === '/api/auth/me') return json({ id: 'fixture', username: 'fixture', role: 'admin' })
    if (p.endsWith('/events')) return route.fulfill({ contentType: 'text/event-stream', body: '' })
    if (p === '/api/settings') return json({ models: [], defaultModelId: 'env', embedding: { mode: 'llm' }, rerank: { mode: 'off' } })
    if (p === '/api/agents/peers') return json([{ id: 'builtin', name: '小助手', builtin: true, terminals: [] },
      { id: 'writer', name: '撰稿人', builtin: false, terminals: [], executionKind: 'CHAT' },
      { id: 'editor', name: '编辑', builtin: false, terminals: [], executionKind: 'CHAT' }])
    if (p === '/api/sessions') return json(sessions)
    if (p === '/api/sessions/s0/live') return json(run)
    if (p === '/api/sessions/s1/live') return json({ running: false, content: '', trace: [] })
    if (p === '/api/sessions/s1/messages') return json([{ id: 2, role: 'user', content: '另一段历史' }])
    return json([])
  })
  await page.goto('http://expression.test/#/')
  await page.waitForFunction(() => !!window.reactFace)
  const heading = page.locator('.sl-chat__agent-heading')
  const avatar = heading.locator('.live-avatar')
  await heading.locator('[data-state="thinking"] svg').waitFor()
  assert.equal(await avatar.getAttribute('data-expression'), null)
  await heading.click()
  const activity = page.getByRole('dialog', { name: 'Agent 动态' })
  await activity.getByText('暂无最近动作').waitFor()
  await page.evaluate(() => {
    window.emitChat('tool', { name: 'speak', callId: 'talk', args: JSON.stringify({ text: '我先对照两份资料。', purpose: '核对资料来源' }) })
    window.emitChat('interim', { messageId: 3, kind: 'progress', content: '我先对照两份资料。' })
    window.emitChat('tool', { callId: 'a', name: 'search_web', args: 'hidden' })
    window.emitChat('activity', { callId: 'a', name: 'search_web', running: true })
  })
  await activity.getByText('正在核对资料来源').waitFor()
  assert.equal(await activity.locator('ol li').count(), 1)
  await page.evaluate(() => window.emitChat('activity', { callId: 'a', name: 'search_web', running: false }))
  await page.evaluate(() => {
    window.emitChat('tool_result', { callId: 'a', outcome: 'done', result: 'hidden' })
    window.emitChat('round', { round: 1 })
    window.emitChat('tool', { callId: 'b', name: 'read_document', args: '{"doc_id":23}' })
    window.emitChat('tool_result', { callId: 'b', outcome: 'done', result: 'hidden' })
    window.emitChat('delta', { content: '核对完成' })
  })
  await activity.getByText('已完成 · 核对资料来源', { exact: true }).waitFor()
  assert.equal(await activity.locator('ol li').count(), 1)
  assert.doesNotMatch(await activity.innerText(), /搜索网页|阅读文档|hidden/)
  await page.keyboard.press('Escape')
  const identity = () => avatar.evaluate(el => [el.dataset.shape, el.dataset.color])
  const initial = await identity()
  const paths = () => avatar.locator('svg').evaluate(svg => [...svg.querySelectorAll('path')].map(p => [p.getAttribute('d'), p.getAttribute('transform')]).join('|'))
  const faces = new Set()
  for (const face of ['neutral', 'attentive', 'surprised', 'excited', 'happy', 'laughing', 'angry', 'sad',
    'scared', 'wary', 'confused', 'curious', 'proud', 'shy', 'unimpressed', 'sleepy']) {
    await page.evaluate(value => window.reactFace(value), face)
    await heading.locator('[data-expression="' + face + '"] svg').waitFor()
    assert.deepEqual(await identity(), initial)
    faces.add(await paths())
  }
  assert.equal(faces.size, 16)
  const still = await paths()
  await page.evaluate(() => { window.reactFace('unknown'); window.reactFace('angry', 'other') })
  await page.waitForTimeout(200)
  assert.equal(await paths(), still)
  assert.equal(await avatar.getAttribute('data-expression'), 'sleepy')
  await page.emulateMedia({ reducedMotion: 'no-preference' })
  const moving = await paths()
  await page.waitForTimeout(250)
  assert.notEqual(await paths(), moving)
  await page.getByRole('button', { name: '历史对话', exact: true }).click()
  await page.getByText('另一个对话', { exact: true }).first().click()
  await page.getByText('另一段历史', { exact: true }).waitFor()
  assert.deepEqual(await identity(), initial)
  assert.equal(await avatar.getAttribute('data-expression'), null)

  // Measure the two projected eye centers in SVG units, including the cached sidebar image.
  const sidebar = page.locator('.sl-agents__peer.is-active .sl-agents__peer-avatar')
  const inactive = page.locator('.sl-agents__peer:not(.is-active) .sl-agents__peer-avatar')
  const eyeX = locator => locator.evaluate(el => {
    const svg = el.querySelector('svg') || new DOMParser().parseFromString(
      decodeURIComponent(el.querySelector('img').src.split(',')[1]), 'image/svg+xml')
    const eyes = [...svg.querySelectorAll('path[transform^="matrix"]')]
    if (eyes.length !== 2) throw new Error('Missing avatar eyes')
    return eyes.reduce((sum, eye) => sum + eye.transform.baseVal.getItem(0).matrix.e, 0) / 2
  })
  const checkRest = async () => {
    assert.ok(Math.abs(await eyeX(avatar)) < 5, 'heading faces forward')
    assert.ok(await eyeX(sidebar) > 18, 'selected sidebar avatar looks right')
    assert.ok(await eyeX(inactive) > 18, 'inactive sidebar avatar looks right')
  }
  await page.evaluate(() => document.dispatchEvent(new PointerEvent('pointerleave')))
  await page.waitForTimeout(500)
  await checkRest()
  await page.mouse.move(8, 60)
  await page.waitForTimeout(400)
  assert.ok(await eyeX(avatar) < -12, 'heading tracks pointer to the left')
  assert.ok(await eyeX(sidebar) < 0, 'sidebar tracks pointer to the left')
  await page.mouse.move(1100, 60)
  await page.waitForTimeout(400)
  assert.ok(await eyeX(avatar) > 18, 'heading tracks pointer to the right')
  assert.ok(await eyeX(sidebar) > 18, 'sidebar tracks pointer to the right')
  await page.waitForTimeout(2100)
  await checkRest()
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await page.mouse.move(8, 60)
  await page.waitForTimeout(250)
  await checkRest()
  const primary = page.locator('.sl-agents__primary .live-avatar')
  assert.ok(await eyeX(primary) > 18, 'default core agent uses a static Bloub looking right')
  await page.locator('.sl-agents__primary').click()
  await primary.locator('.live-avatar__face:not(.is-badge) svg').waitFor()
  await avatar.locator('.live-avatar__face:not(.is-badge) svg').waitFor()
  assert.deepEqual(await identity(), await primary.evaluate(el => [el.dataset.shape, el.dataset.color]))
  assert.ok(Math.abs(await eyeX(avatar)) < 5, 'core agent faces forward in the heading')
  assert.deepEqual(errors, [])
  console.log('Live resume, all 16 faces, session isolation, gaze, pointer tracking and reduced motion passed.')
} finally { await browser.close() }
