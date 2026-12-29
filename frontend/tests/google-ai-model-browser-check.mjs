import { openTab } from './dashboardFixture.mjs'
import assert from 'node:assert/strict'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const dist = path.resolve(process.env.RUKKSH_FRONTEND_DIST || path.join(frontend, 'dist'))
const require = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))
const { chromium } = require('playwright')
const browser = await chromium.launch({ channel: 'chrome', headless: true })
const event = (name, data) => `event: ${name}\ndata: ${JSON.stringify(data)}\n\n`

try {
  for (const { width, scheme } of [
    { width: 1440, scheme: 'light' },
    { width: 1440, scheme: 'dark' },
    { width: 390, scheme: 'light' },
  ]) {
    const context = await browser.newContext({ viewport: { width, height: 960 } })
    await context.addInitScript(mode => {
      localStorage.setItem('rukksh.appearance', mode)
    }, scheme)
    const page = await context.newPage()
    page.setDefaultTimeout(8000)
    const errors = []
    const createdPayloads = []
    const chatSubmissions = []
    let models = []
    let defaultModelId = 'env'

    page.on('pageerror', error => errors.push(error.message))
    await context.route('**/*', async route => {
      const request = route.request(), url = new URL(request.url()), p = url.pathname
      if (url.origin !== 'http://google-ai.test') return route.abort()
      if (!p.startsWith('/api/')) {
        const file = path.resolve(dist, p === '/' ? 'index.html' : '.' + p)
        if (!file.startsWith(dist + path.sep)) return route.abort()
        try { return await route.fulfill({ path: file }) }
        catch { return route.fulfill({ status: 404, body: '' }) }
      }
      const json = value => route.fulfill({ json: value })
      const settingsView = () => ({
        models,
        defaultModelId,
        embedding: { mode: 'llm', llmModelId: defaultModelId, baseUrl: null, apiKey: null, model: '' },
        rerank: { mode: 'off', llmModelId: null, baseUrl: null, apiKey: null, model: null },
      })
      if (p === '/api/auth/me') return json({ id: 'fixture', username: 'fixture', nickname: '验收用户' })
      if (p === '/api/health') return json({ status: 'ok' })
      if (p.includes('/events')) return route.fulfill({ contentType: 'text/event-stream', body: '' })
      if (p === '/api/settings') return json(settingsView())
      if (p === '/api/settings/models' && request.method() === 'POST') {
        const body = request.postDataJSON()
        createdPayloads.push(body)
        const id = 'google-neon-1'
        models = [{
          id,
          ...body,
          builtin: false,
          reasoningEfforts: body.apiFormat === 'google-ai' && body.model === 'gemini-4-neon'
            ? ['low', 'medium', 'high', 'xhigh']
            : [],
        }]
        defaultModelId = id
        return json(settingsView())
      }
      if (p === '/api/settings/models/google-neon-1/test' && request.method() === 'POST') {
        return json({ ok: true, elapsedMs: 620, reply: '正常', error: null })
      }
      if (p === '/api/agents/peers') return json([{ id: 'builtin', name: '助手', builtin: true, modelId: null }])
      if (p === '/api/sessions' && request.method() === 'POST') {
        return json({ id: 'session-google-1', agentId: 'builtin', generating: false })
      }
      if (p.endsWith('/live')) return json({ running: false, content: '', trace: [] })
      if (p === '/api/chat/stream') {
        chatSubmissions.push(request.postDataJSON())
        return route.fulfill({
          contentType: 'text/event-stream',
          body:
            event('meta', { sessionId: 'session-google-1', messageId: 1 }) +
            event('delta', { reasoning: 'Gemini 4 Neon 深度思考中…' }) +
            event('delta', { content: '已通过 Google AI API 回答。' }) +
            event('done', { sessionId: 'session-google-1', messageId: 1, message: '已通过 Google AI API 回答。', success: true }),
        })
      }
      return json([])
    })

    const verifyFloatCloseHover = async (dialogLocator, expectedTitle) => {
      await dialogLocator.getByText(expectedTitle, { exact: true }).waitFor()
      const closeBtn = dialogLocator.locator('button[aria-label="关闭"]')
      const idle = await closeBtn.evaluate(el => {
        const cs = getComputedStyle(el)
        const header = el.closest('.ui-float-window__header')
        const hr = header.getBoundingClientRect()
        const br = el.getBoundingClientRect()
        const dr = el.closest('[role="dialog"]').getBoundingClientRect()
        return {
          w: Math.round(br.width),
          h: Math.round(br.height),
          radius: parseFloat(cs.borderRadius),
          bg: cs.backgroundColor,
          color: cs.color,
          topGap: +(br.top - hr.top).toFixed(1),
          bottomGap: +(hr.bottom - 1 - br.bottom).toFixed(1),
          rightGap: +(dr.right - 1 - br.right).toFixed(1),
        }
      })
      const expectedSize = width <= 760 ? 36 : 32
      assert.equal(idle.w, expectedSize)
      assert.equal(idle.h, expectedSize)
      assert.ok(idle.radius >= 6, `expected rounded close button, got ${idle.radius}px`)
      assert.ok(idle.topGap >= 5 && idle.bottomGap >= 5 && idle.rightGap >= 5,
        `expected balanced header insets around close button, got ${JSON.stringify(idle)}`)
      assert.equal(Math.abs(idle.topGap - idle.bottomGap) <= 1, true)
      assert.equal(idle.bg, 'rgba(0, 0, 0, 0)')

      await closeBtn.hover()
      await closeBtn.evaluate(async el => {
        await Promise.all(el.getAnimations().map(a => a.finished.catch(() => {})))
      })
      const hovered = await closeBtn.evaluate(el => {
        const cs = getComputedStyle(el)
        return { bg: cs.backgroundColor, color: cs.color }
      })
      assert.notEqual(hovered.bg, idle.bg, 'close button hover should show distinct surface tint')
      assert.notEqual(hovered.color, idle.color, 'close button hover should highlight close icon')
      return closeBtn
    }

    await openTab(page, 'http://google-ai.test/#/settings')
    await page.getByRole('tabpanel', { name: '大模型' }).waitFor()
    await page.getByRole('button', { name: '添加模型', exact: true }).click()
    const dialog = page.getByRole('dialog')
    await verifyFloatCloseHover(dialog, '添加模型')
    await dialog.getByRole('button', { name: '使用 Google AI（Gemini 4 Neon）' }).click()

    assert.equal(await dialog.locator('input').nth(0).inputValue(), 'Gemini 4 Neon')
    assert.equal(await dialog.locator('input').nth(1).inputValue(), 'https://generativelanguage.googleapis.com/v1beta')
    assert.equal(await dialog.locator('input').nth(3).inputValue(), 'gemini-4-neon')
    assert.equal(await dialog.locator('input').nth(4).inputValue(), '1048576')
    assert.equal(await dialog.locator('input').nth(5).inputValue(), '65536')

    await dialog.locator('input[type="password"]').fill('AIza-fixture-key')
    await dialog.getByRole('button', { name: '保存', exact: true }).click()
    await dialog.waitFor({ state: 'hidden' })

    assert.equal(createdPayloads.length, 1)
    assert.equal(createdPayloads[0].apiFormat, 'google-ai')
    assert.equal(createdPayloads[0].model, 'gemini-4-neon')
    assert.equal(createdPayloads[0].contextWindow, 1048576)
    assert.equal(createdPayloads[0].maxOutputTokens, 65536)

    const panel = page.locator('#settings-models')
    await panel.getByText('Google AI API', { exact: true }).waitFor()
    await panel.getByText('上下文 1M', { exact: true }).waitFor()
    await panel.getByText('输出 64K', { exact: true }).waitFor()
    await panel.getByRole('button', { name: '测试', exact: true }).click()
    await page.getByText('「Gemini 4 Neon」接口正常', { exact: false }).waitFor()
    await panel.getByRole('button', { name: '编辑', exact: true }).click()
    const editDialog = page.getByRole('dialog')
    const editCloseBtn = await verifyFloatCloseHover(editDialog, '编辑模型')
    await editCloseBtn.click()
    await editDialog.waitFor({ state: 'hidden' })
    assert.equal(await page.evaluate(() => document.body.scrollWidth <= innerWidth), true)

    // Verify Gemini 4 Neon reasoning efforts (low/medium/high/xhigh) in chat composer
    await page.getByRole('button', { name: '关闭 Dashboard 窗口' }).click()
    const trigger = page.getByRole('button', { name: /^选择推理强度/ })
    const slider = page.getByRole('slider', { name: '推理强度', exact: true })
    await trigger.click()
    await slider.waitFor()
    assert.equal(await slider.isEnabled(), true)
    await slider.focus()
    await page.keyboard.press('End')
    assert.equal(await slider.getAttribute('aria-valuetext'), '极高')
    await page.keyboard.press('Escape')

    const composer = page.getByRole('textbox', { name: '给 助手 发消息', exact: true })
    await composer.fill('用 Gemini 4 Neon 回答')
    await page.getByRole('button', { name: '发送消息', exact: true }).click()
    await page.getByText('已通过 Google AI API 回答。', { exact: true }).waitFor()

    assert.equal(chatSubmissions.length, 1)
    assert.equal(chatSubmissions[0].reasoningEffort, 'xhigh')
    assert.deepEqual(errors, [])
    await context.close()
    console.log(`${width}px (${scheme}): Google AI preset, save, badges, connectivity test, and Gemini 4 Neon xhigh chat passed`)
  }
} finally {
  await browser.close()
}
