import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const require = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))
const { chromium } = require('playwright')
const dist = path.resolve(process.env.RUKKSH_FRONTEND_DIST || path.join(frontend, 'dist'))
const output = path.resolve(frontend, '../backend/target/history-clear-browser-check')
await fs.mkdir(output, { recursive: true })

const browser = await chromium.launch({ channel: 'chrome', headless: true })

const variants = [
  { name: 'desktop-light', schemeMode: 'light', viewport: { width: 1360, height: 860 } },
  { name: 'desktop-dark', schemeMode: 'dark', viewport: { width: 1360, height: 860 } },
  { name: 'narrow-light', schemeMode: 'light', viewport: { width: 390, height: 844 } },
]

function normalizeOwner(agentId) {
  return !agentId || agentId === 'builtin' ? 'builtin' : agentId
}

try {
  for (const variant of variants) {
    const context = await browser.newContext({ viewport: variant.viewport, deviceScaleFactor: 2 })
    await context.addInitScript(({ schemeMode }) => {
      window.__RUKKSH_LOCAL_TOKEN__ = 'fixture-token'
      localStorage.setItem('rukksh.theme.v4', JSON.stringify({
        v: 4,
        themeId: 'astrolabe',
        schemeMode,
        override: { seed: {} },
        mono: { sidebar: false, hideChrome: true },
        astrolabe: { hideChrome: false, material: 'paper' },
      }))
    }, variant)

    const errors = []
    const clearRequests = []
    const now = Date.now()
    let sessions = [
      { id: 'main-s1', title: '方案讨论', agentId: null, generating: false, unread: false, updatedAt: new Date(now - 60_000).toISOString() },
      { id: 'main-s2', title: '架构复盘', agentId: 'builtin', generating: false, unread: false, updatedAt: new Date(now - 3_600_000).toISOString() },
      { id: 'peer-s1', title: '代码审查', agentId: 'peer-alpha', generating: false, unread: false, updatedAt: new Date(now - 120_000).toISOString() },
      { id: 'peer-s2', title: '正在生成的任务', agentId: 'peer-alpha', generating: true, unread: false, updatedAt: new Date(now - 30_000).toISOString() },
    ]
    const messagesBySession = {
      'main-s1': [
        { id: 1, role: 'user', content: '帮我整理这次改动方案' },
        { id: 2, role: 'assistant', content: '好的，以下是核心步骤。' },
      ],
      'main-s2': [
        { id: 3, role: 'user', content: '复盘上一轮发布' },
        { id: 4, role: 'assistant', content: '已整理发布复盘要点。' },
      ],
      'peer-s1': [
        { id: 5, role: 'user', content: '检查接口一致性' },
        { id: 6, role: 'assistant', content: '接口签名和状态码一致。' },
      ],
      'peer-s2': [
        { id: 7, role: 'user', content: '持续分析日志' },
      ],
    }

    const page = await context.newPage()
    page.setDefaultTimeout(10000)
    page.on('pageerror', err => errors.push(err.message))

    await context.route('**/*', async route => {
      const req = route.request()
      const url = new URL(req.url())
      const p = url.pathname
      if (url.origin !== 'http://history-clear.test') return route.abort()
      if (!p.startsWith('/api/')) {
        const file = path.resolve(dist, p === '/' ? 'index.html' : '.' + p)
        if (!file.startsWith(dist + path.sep)) return route.abort()
        try { return await route.fulfill({ path: file }) } catch { return route.fulfill({ status: 404, body: '' }) }
      }
      const json = data => route.fulfill({ json: data })
      if (p === '/api/auth/me') return json({ id: 'fixture', username: 'fixture', nickname: '测试用户' })
      if (p === '/api/events/stream') return route.fulfill({ contentType: 'text/event-stream', body: '' })
      if (p === '/api/settings') return json({ models: [], defaultModelId: 'env', embedding: { mode: 'llm' }, rerank: { mode: 'off' } })
      if (p === '/api/agents/peers') {
        return json([
          { id: 'builtin', name: '小R', role: '主智能体', builtin: true, enabled: true },
          { id: 'peer-alpha', name: '架构师', role: '系统评审', builtin: false, enabled: true },
        ])
      }
      if (p === '/api/projects') return json([])
      if (p === '/api/groups') return json([])
      if (p === '/api/web/browser/live') return json({ sessions: [] })
      if (p === '/api/web/browser/stream') return route.fulfill({ contentType: 'text/event-stream', body: '' })
      if (p === '/api/sessions/previews') {
        const previews = {}
        for (const s of sessions) {
          const rows = messagesBySession[s.id] || []
          if (rows.length) previews[s.id] = rows.at(-1).content
        }
        return json(previews)
      }
      if (p === '/api/sessions' && req.method() === 'DELETE') {
        const agentId = url.searchParams.get('agentId')
        clearRequests.push(agentId)
        const target = normalizeOwner(agentId)
        const deletedIds = []
        let removedMessages = 0
        let skippedRunning = 0
        const remaining = []
        for (const s of sessions) {
          if (normalizeOwner(s.agentId) !== target) {
            remaining.push(s)
            continue
          }
          if (s.generating) {
            skippedRunning++
            remaining.push(s)
            continue
          }
          deletedIds.push(s.id)
          removedMessages += (messagesBySession[s.id] || []).length
          delete messagesBySession[s.id]
        }
        sessions = remaining
        return json({ deletedSessions: deletedIds.length, removedMessages, skippedRunning, deletedIds })
      }
      if (p === '/api/sessions') return json(sessions)
      if (p.endsWith('/messages')) {
        const id = p.split('/')[3]
        return json(messagesBySession[id] || [])
      }
      if (p.endsWith('/live')) {
        const id = p.split('/')[3]
        const s = sessions.find(item => item.id === id)
        return json({ running: Boolean(s?.generating), content: '', trace: [] })
      }
      return json([])
    })

    await page.goto('http://history-clear.test/#/')
    const main = page.locator('main.sl-chat__main')
    await main.waitFor({ state: 'visible' })

    const historyToggle = main.getByRole('button', { name: '历史对话', exact: true })
    await historyToggle.click()
    const historyDialog = page.locator('#rukksh-agent-history')
    await historyDialog.waitFor({ state: 'visible' })

    // Open an existing main-agent session first and enter a draft.
    await historyDialog.getByText('方案讨论', { exact: true }).click()
    await main.getByText('好的，以下是核心步骤。', { exact: true }).waitFor({ state: 'visible' })
    const composer = main.locator('.sl-chat__composer textarea')
    await composer.fill('未发送草稿')

    // Reopen history panel and verify trash icon is placed to the left of the close button.
    await historyToggle.click()
    await historyDialog.waitFor({ state: 'visible' })

    const trashBtn = historyDialog.getByRole('button', { name: '清空历史对话', exact: true })
    const closeBtn = historyDialog.getByRole('button', { name: '关闭历史对话', exact: true })
    await trashBtn.waitFor({ state: 'visible' })
    await closeBtn.waitFor({ state: 'visible' })
    assert.equal(await trashBtn.isDisabled(), false)
    assert.equal(await trashBtn.locator('svg').count(), 1)

    const trashBox = await trashBtn.boundingBox()
    const closeBox = await closeBtn.boundingBox()
    assert.ok(trashBox && closeBox, 'both header buttons must have layout boxes')
    assert.ok(
      trashBox.x + trashBox.width <= closeBox.x + 1,
      `trash button (${trashBox.x}+${trashBox.width}) must be to the left of close button (${closeBox.x})`,
    )
    assert.ok(
      Math.abs(trashBox.y - closeBox.y) <= 2,
      `trash and close buttons must be vertically aligned (${trashBox.y} vs ${closeBox.y})`,
    )

    await page.screenshot({ path: path.join(output, `${variant.name}-01-history-panel.png`) })

    // Click trash button -> confirm dialog opens with default focus on Cancel.
    await trashBtn.click()
    const confirmDialog = page.locator('#rukksh-clear-history-confirm')
    await confirmDialog.waitFor({ state: 'visible' })
    await confirmDialog.getByText('清空历史对话', { exact: true }).waitFor()
    await confirmDialog.getByText(/全部 2 条历史对话/).waitFor()
    const cancelBtn = confirmDialog.getByRole('button', { name: '取消', exact: true })
    assert.equal(await cancelBtn.evaluate(el => el === document.activeElement), true, 'Cancel button should be focused by default')

    await page.screenshot({ path: path.join(output, `${variant.name}-02-confirm-dialog.png`) })

    // Escape closes confirm dialog while keeping the history panel open and untouched.
    await page.keyboard.press('Escape')
    await confirmDialog.waitFor({ state: 'hidden' })
    assert.equal(await historyDialog.isVisible(), true, 'history panel must stay open after cancelling confirm with Escape')
    assert.equal(clearRequests.length, 0)

    // Clicking Cancel also keeps history panel open and sends no DELETE request.
    await trashBtn.click()
    await confirmDialog.waitFor({ state: 'visible' })
    await cancelBtn.click()
    await confirmDialog.waitFor({ state: 'hidden' })
    assert.equal(await historyDialog.isVisible(), true, 'history panel must stay open after clicking Cancel')
    assert.equal(clearRequests.length, 0)

    // Confirm clearing main agent history.
    await trashBtn.click()
    await confirmDialog.waitFor({ state: 'visible' })
    await confirmDialog.getByRole('button', { name: '确认清空', exact: true }).click()
    await confirmDialog.waitFor({ state: 'hidden' })
    await historyDialog.waitFor({ state: 'hidden' })

    assert.deepEqual(clearRequests, ['builtin'])
    await main.locator('.sl-chat__welcome').waitFor({ state: 'visible' })
    assert.equal(await composer.inputValue(), '')
    assert.equal(await page.evaluate(() => localStorage.getItem('rukksh.agent.lastSession')), null)
    await main.getByText('已清空与 小R 的 2 条历史对话', { exact: true }).waitFor({ state: 'visible' })

    // Reopen history: empty state shown and trash button is now disabled.
    await historyToggle.click()
    await historyDialog.waitFor({ state: 'visible' })
    await historyDialog.getByText('还没有历史对话，开始聊聊吧。', { exact: true }).waitFor({ state: 'visible' })
    assert.equal(await trashBtn.isDisabled(), true)
    await closeBtn.click()
    await historyDialog.waitFor({ state: 'hidden' })

    // Switch to peer agent that has 1 idle + 1 running session.
    if (variant.viewport.width <= 760) {
      await main.getByRole('button', { name: '展开会话列表', exact: true }).click()
    }
    await page.locator('#rukksh-history').getByRole('button', { name: /架构师/ }).click()
    await historyToggle.click()
    await historyDialog.waitFor({ state: 'visible' })
    await historyDialog.getByText('代码审查', { exact: true }).waitFor({ state: 'visible' })
    await historyDialog.getByText('正在生成的任务', { exact: true }).waitFor({ state: 'visible' })
    assert.equal(await trashBtn.isDisabled(), false)

    await trashBtn.click()
    await confirmDialog.waitFor({ state: 'visible' })
    await confirmDialog.getByText(/全部 1 条历史对话/).waitFor()
    await confirmDialog.getByText(/另有 1 条正在回复中的对话会被保留/).waitFor()
    await confirmDialog.getByRole('button', { name: '确认清空', exact: true }).click()
    await confirmDialog.waitFor({ state: 'hidden' })

    assert.deepEqual(clearRequests, ['builtin', 'peer-alpha'])
    assert.equal(await historyDialog.isVisible(), true, 'history panel stays open to display preserved running session')
    assert.equal(await historyDialog.getByText('代码审查', { exact: true }).count(), 0)
    await historyDialog.getByText('正在生成的任务', { exact: true }).waitFor({ state: 'visible' })
    assert.equal(await trashBtn.isDisabled(), true, 'trash button disables once only running sessions remain')
    await main.getByText('已清空 1 条历史对话，保留 1 条正在回复的对话', { exact: true }).waitFor({ state: 'visible' })

    assert.deepEqual(errors, [])
    await context.close()
    console.log(variant.name, 'history clear flow passed')
  }
} finally {
  await browser.close()
}
