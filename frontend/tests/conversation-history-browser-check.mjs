import assert from 'node:assert/strict'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const dist = path.join(frontend, 'dist')
const { chromium } = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))('playwright')
const browser = await chromium.launch({ channel: 'chrome', headless: true })
const now = Date.now()
const sessions = ['当前计划', '架构讨论', '其他智能体', '临时内容'].map((title, i) => ({
  id: 's' + i, title, updatedAt: new Date(now - i * 1000).toISOString(), memoryOff: i === 3,
  agentId: i === 2 ? 'other' : 'builtin', generating: false,
}))
const hit = { sourceId: 's1', messageId: 23, role: 'user', createdAt: now, title: '架构讨论', content: '计划保持轻量。', offset: 0, totalChars: 7 }
try {
  for (const { width, desktop = false, touch = false } of [
    { width: 1440 }, { width: 390 }, { width: 320 },
    { width: 1280, desktop: true }, { width: 390, desktop: true, touch: true },
  ]) {
    const page = await browser.newPage({
      viewport: { width, height: width > 400 ? 920 : 674 },
      colorScheme: width === 390 ? 'dark' : 'light', hasTouch: touch,
    })
    page.setDefaultTimeout(4800)
    const errors = []
    page.on('pageerror', e => errors.push(e.message))
    const state = { enabled: true, included: true, available: true, visits: [hit], grants: [] }
    await page.addInitScript(isDesktop => {
      if (isDesktop) {
        Object.defineProperty(navigator, 'platform', { value: 'MacIntel' })
        window.__TAURI_INTERNALS__ = {}
      }
      window.__RUKKSH_LOCAL_TOKEN__ = 'fixture'
      localStorage.setItem('rukksh.agent.lastSession', 's0')
    }, desktop)
    await page.route('**/*', async route => {
      const req = route.request(), url = new URL(req.url()), p = url.pathname
      if (url.origin !== 'http://history.test') return route.abort()
      if (!p.startsWith('/api/')) {
        const file = path.resolve(dist, p === '/' ? 'index.html' : '.' + p)
        if (!file.startsWith(dist + path.sep)) return route.abort()
        try { return await route.fulfill({ path: file }) } catch { return route.fulfill({ status: 404 }) }
      }
      const json = value => route.fulfill({ json: value })
      if (p === '/api/auth/me') return json({ id: 'fixture', username: 'fixture', role: 'admin' })
      if (p.endsWith('/events')) return route.fulfill({ contentType: 'text/event-stream', body: '' })
      if (p === '/api/settings') return json({ models: [], defaultModelId: 'env', embedding: { mode: 'llm' }, rerank: { mode: 'off' } })
      if (p === '/api/agents/peers') return json([{ id: 'builtin', name: '小助手', builtin: true, terminals: [] }, { id: 'other', name: '撰稿人', terminals: [] }])
      if (p === '/api/sessions') return json(sessions)
      if (p === '/api/sessions/s0/messages') return json([{ id: 1, role: 'user', content: '之前说过什么？' },
        { id: 2, role: 'assistant', content: '见《架构讨论》', trace: [{ type: 'tool', name: 'search_conversations', args: '{}' }] }])
      if (p === '/api/sessions/s1/messages') return json([{ id: 23, role: 'user', content: hit.content }])
      if (p.endsWith('/live')) return json({ running: false, content: '', trace: [] })
      if (p.startsWith('/api/conversation-history')) {
        if (p.endsWith('/search')) {
          assert.equal(url.searchParams.get('query'), '轻量')
          return json({ messages: [hit] })
        }
        if (p.endsWith('/messages/23')) return json({ messages: [hit, { ...hit, role: 'assistant', content: '我来做比较。', messageId: 24 }] })
        if (p.endsWith('/references/23')) state.visits = req.method() === 'PUT' ? [{ ...hit, pinned: true }] : []
        if (p.endsWith('/enabled')) {
          assert.equal(url.searchParams.get('target'), 's0')
          const enabled = url.searchParams.get('enabled') === 'true'
          if (url.searchParams.get('global') === 'true') state.enabled = enabled
          else state.included = enabled
          state.available = state.included && state.enabled
        }
        if (p.endsWith('/grants')) {
          assert.deepEqual(req.postDataJSON(), { sourceId: 's2', agentId: 'other', projectId: null, targetAgentId: 'builtin', targetProjectId: null })
          state.grants = [sessions[2]]
        }
        if (p.endsWith('/grants/s2')) state.grants = []
        return json(state)
      }
      return json([])
    })
    await page.goto('http://history.test/#/')
    const button = name => page.getByRole('button', { name, exact: true })
    await button('查看本对话的查阅记录与引用').click()
    const dialog = page.getByRole('dialog', { name: '跨会话查阅' })
    await dialog.getByText(hit.content).waitFor()
    assert.equal(await dialog.evaluate(el => el.scrollWidth <= el.clientWidth), true)
    assert.ok(await dialog.evaluate(el => getComputedStyle(el).boxShadow.includes('6px 22px') &&
      getComputedStyle(el, '::backdrop').backgroundColor === 'rgba(0, 0, 0, 0)' &&
      getComputedStyle(el, '::backdrop').backdropFilter === 'none'))
    assert.equal(await dialog.getByRole('checkbox').count(), 0)
    if (process.env.RUKKSH_SCREENSHOTS) await page.screenshot({ path: path.join(process.env.RUKKSH_SCREENSHOTS, 'history-' + width + '.png') })
    await dialog.screenshot({ path: '/private/tmp/rukksh-history-' + width + '.png' })
    await button('引用到当前对话').click()
    await button('移除引用').click()
    await dialog.getByText('0 / 6').waitFor()
    await button('查阅权限').click()
    assert.equal(await dialog.getByRole('checkbox').first().evaluate(el => el.offsetWidth), 38)
    await dialog.getByText(/跨范围授权/).click()
    await dialog.screenshot({ path: '/private/tmp/rukksh-permissions-' + width + '.png' })
    await dialog.getByRole('combobox').click()
    await page.getByRole('option', { name: /其他智能体/ }).click()
    await button('授权查阅').click()
    assert.equal(state.grants.length, 0)
    await button('确认授权').click()
    await button('撤销授权').click()
    await dialog.getByText(/跨范围授权（0）/).waitFor()
    const toggle = dialog.getByRole('checkbox', { name: '允许智能体自主查阅' })
    if (desktop) {
      await toggle.focus()
      await page.keyboard.press('Shift+Tab')
      await page.keyboard.press('Tab')
      assert.ok(await toggle.evaluate(el => el.matches(':focus-visible')))
      assert.equal(await toggle.evaluate(el => getComputedStyle(el.nextElementSibling).outlineStyle), 'none')
    }
    await toggle.click()
    await button('查找').waitFor({ state: 'hidden' })
    await toggle.click()
    await button('查找').waitFor()
    const local = dialog.getByRole('checkbox', { name: '本对话参与查阅' })
    await local.click()
    await button('取消').click()
    assert.equal(state.included, true)
    await local.click()
    await button('排除对话').click()
    await button('查找').waitFor({ state: 'hidden' })
    assert.equal(state.enabled, true)
    await local.click()
    await button('查找').waitFor()
    await page.keyboard.press('Escape')
    const heading = page.locator('.sl-chat__agent-heading')
    if (touch) await heading.tap()
    else await heading.press('Enter')
    const activity = page.getByRole('dialog', { name: 'Agent 动态' })
    await activity.getByText('最近动作').waitFor()
    assert.equal(await activity.getByRole('button').count(), 1)
    const close = activity.getByRole('button', { name: '关闭Agent 动态' })
    const style = await close.evaluate(el => ({
      focused: el === document.activeElement, outline: getComputedStyle(el).outlineStyle,
      shadow: getComputedStyle(el).boxShadow, tap: getComputedStyle(el).webkitTapHighlightColor,
    }))
    assert.ok(style.focused)
    assert.equal(style.outline, desktop ? 'none' : 'solid')
    assert.equal(style.shadow, 'none')
    if (touch) {
      assert.equal(style.tap, 'rgba(0, 0, 0, 0)')
      await close.tap()
    } else {
      if (desktop) {
        await page.emulateMedia({ forcedColors: 'active' })
        assert.notEqual(await close.evaluate(el => getComputedStyle(el).outlineStyle), 'none')
        await page.emulateMedia({ forcedColors: 'none' })
      }
      await page.keyboard.press('Enter')
    }
    await activity.waitFor({ state: 'hidden' })
    assert.ok(await heading.evaluate(el => el === document.activeElement))
    await button('查看本对话的查阅记录与引用').click()
    await button('查找').waitFor()
    await button('关闭跨会话查阅').click()
    await button('历史对话').click()
    await page.getByLabel('搜索历史对话').fill('轻量')
    await button('跨会话查阅与原文引用').click()
    await button('查找').click()
    await button('查看原文').click()
    await dialog.getByText('我来做比较。').waitFor()
    await dialog.screenshot({ path: '/private/tmp/rukksh-preview-' + width + '.png' })
    assert.ok(await dialog.locator('.conversation-hit.is-current').isVisible())
    await button('打开原对话').first().click()
    await page.locator('article.is-history-target').getByText(hit.content).waitFor()
    assert.deepEqual(errors, [])
    await page.close()
    console.log('history pass', width, desktop ? 'desktop' : 'web', touch ? 'touch' : 'keyboard')
  }
} finally { await browser.close() }
