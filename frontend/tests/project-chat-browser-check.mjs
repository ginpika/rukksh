import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const root = fileURLToPath(new URL('../', import.meta.url))
const dist = path.resolve(root, 'dist')
const output = path.resolve(root, '../backend/target/project-chat-browser-check')
await fs.mkdir(output, { recursive: true })
const { chromium } = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || root, 'package.json'))('playwright')
const browser = await chromium.launch({ channel: 'chrome', headless: true })
const errors = []
try {
  for (const width of [1440, 390]) {
    const page = await browser.newPage({ viewport: { width, height: 980 } })
    page.setDefaultTimeout(6500)
    page.on('pageerror', e => errors.push(e.message))
    await page.addInitScript(dark => {
      localStorage.setItem('rukksh.agent.lastSession', 's')
      localStorage.setItem('rukksh.theme.v4', JSON.stringify({ v: 4, themeId: 'old', schemeMode: dark ? 'dark' : 'light', override: { seed: {} }, mono: {} }))
    }, width < 400)
    const session = { id: 's', projectId: 'p', title: '项目进展', agentId: 'builtin', updatedAt: new Date().toISOString() }
    const marker = { id: 41, role: 'assistant', content: '项目需要你决定', kind: 'project_work' }
    const card = {
      messageId: 41, version: 3, goalId: 'g', projectId: 'p', project: '日程助手', objective: '提高提醒可靠性',
      active: true, coding: true, decision: { id: 4, kind: 'apply', question: '要应用这个版本吗？', recommendation: '测试和审查都已通过。' },
      report: { title: '恢复离线提醒', summary: '已补齐重启后的提醒流程。', plan: '核对持久化', criteria: '重启不重复提醒',
        review: '回归测试已通过', evidence: 'PASSED · 2 个文件', delivered: false, repositoryId: 'repo', runId: 'run1' },
    }
    const actions = []
    let transcript = [marker]
    let event
    await page.route('**/*', async route => {
      const req = route.request(), url = new URL(req.url()), p = url.pathname
      if (url.origin !== 'http://work.test') return route.abort()
      if (!p.startsWith('/api/')) {
        const file = path.resolve(dist, p === '/' ? 'index.html' : '.' + p)
        if (!file.startsWith(dist + path.sep)) return route.abort()
        return route.fulfill({ path: file })
      }
      const json = data => route.fulfill({ json: data })
      if (p === '/api/auth/me') return json({ id: 'me', role: 'admin' })
      if (p === '/api/settings') return json({ models: [], embedding: { mode: 'llm' }, rerank: { mode: 'off' } })
      if (p === '/api/events/stream') { event = route; return }
      if (p === '/api/agents/peers') return json([{ id: 'builtin', builtin: true, name: 'Atlas', terminals: [], sort: 0 }])
      if (p === '/api/sessions') return json([session])
      if (p === '/api/sessions/s/messages') return json(transcript)
      if (p === '/api/sessions/s/config') return json(session)
      if (p === '/api/project-work/messages') {
        assert.equal(url.searchParams.get('sessionId'), 's')
        return json([card])
      }
      if (p === '/api/project-work/g') {
        const reply = req.postDataJSON()
        actions.push(reply)
        card.active = false
        card.decision.answer = reply.action
        card.decision.note = reply.note
        return json({ id: 'g', phase: 'execute', busy: true })
      }
      if (req.method() === 'POST' && p.includes('chat')) errors.push('project decision started a chat turn')
      return json([])
    })
    await page.goto('http://work.test/#/')
    const notice = page.getByRole('article', { name: '项目进展' })
    await notice.getByText('恢复离线提醒', { exact: true }).waitFor()
    assert.match(await notice.getByRole('link', { name: /IDE/ }).getAttribute('href'), /run=run1/)
    assert.ok(await notice.evaluate(el => el.scrollWidth <= el.clientWidth + 1))
    await notice.screenshot({ path: path.join(output, width + '.png') })
    const custom = width < 400
    if (custom) await notice.getByLabel('自定义回复内容').fill('批准应用此版本')
    else await notice.getByText('批准应用此版本', { exact: true }).click()
    await notice.getByRole('button', { name: '确认决定' }).click()
    await notice.getByText(custom ? '已调整方向' : '已同意', { exact: true }).waitFor()
    assert.deepEqual(actions, [{ version: 3, decisionId: 4, sessionId: 's', messageId: 41, advance: true,
      ...(custom ? { action: 'redirect', note: '批准应用此版本' } : { action: 'approve' }) }])
    assert.equal(await notice.getByRole('button', { name: '确认决定' }).count(), 0)
    transcript = [marker, { ...marker, id: 42, content: '已交付' }]
    Object.assign(card, { messageId: 42, decision: null, report: { ...card.report, delivered: true } })
    await event.fulfill({ contentType: 'text/event-stream', body: 'id: 1\ndata: {"kind":"delivered","sessionId":"s","unread":true}\n\n' })
    await page.getByText('已交付 · 恢复离线提醒').waitFor()
    await page.close()
  }
  assert.deepEqual(errors, [])
  console.log('Project chat cards, explicit approval, free-text redirect and SSE delivery passed (1440px, 390px)')
} finally { await browser.close() }
