import { openTab } from './dashboardFixture.mjs'
import assert from 'node:assert/strict'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const dist = path.resolve(process.env.RUKKSH_FRONTEND_DIST || path.join(frontend, 'dist'))
const require = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))
const { chromium } = require('playwright')
const browser = await chromium.launch({ channel: 'chrome', headless: true, ignoreDefaultArgs: ['--hide-scrollbars'] })

const option = (key, group, label, type, active, properties = {}) => ({
  key, group, label, type, active, fallback: active, saved: null, hint: '', choices: [],
  min: null, max: null, source: 'default', editable: true, resettable: false, pendingRestart: false,
  ...properties,
})

try {
  for (const [width, height, scheme, desktop] of [
    [1440, 900, 'light', true], [1280, 650, 'dark', true],
    [390, 844, 'dark', false], [320, 540, 'light', false],
  ]) {
    const page = await browser.newPage({ viewport: { width, height } })
    await page.addInitScript(schemeMode => {
      localStorage.setItem('rukksh.appearance', schemeMode)
    }, scheme)
    const errors = [], writes = [], systemRequests = []
    let settings = [
      option('RUKKSH_DB_PATH', 'server', 'SQLite 数据库', 'text', '/data/rukksh.db', { editable: false, source: 'launcher', hint: '由启动参数和数据卷决定。设置也保存于此数据库。' }),
      option('LLM_API_FORMAT', 'server', '内置模型接口协议', 'choice', 'openai-chat-completions', { choices: ['openai-chat-completions', 'anthropic-messages', 'google-ai'], hint: '仅用于内置或环境变量模型。' }),
      ...Array.from({ length: 12 }, (_, i) => option(`BROWSER_${i}`, 'browser', `浏览器参数 ${i}`, 'integer', '8', i === 0 ? { hint: '控制单个浏览器实例并发上限。' } : {})),
      option('RUKKSH_CODING_ENABLED', 'coding', '启用编程 Agent', 'boolean', 'true', { hint: '控制编程工作台和相关执行能力。' }),
      option('RUKKSH_CODING_MAX_MINUTES', 'coding', '单次运行时限（分钟）', 'integer', '30', { min: 1 }),
      option('CONTEXT_EPHEMERAL_CHAT', 'context', '动态单聊上下文', 'boolean', 'false', { hint: '按当前任务动态装配上下文窗口。' }),
      option('CONTEXT_MAX_TOOL_ROUNDS', 'context', '单轮最大工具往返次数', 'integer', '16', { min: 1, max: 100 }),
      option('MEMORY_ENABLED', 'memory', '启用记忆', 'boolean', 'true', { hint: '控制记忆提炼、巩固和条目召回。' }),
      option('MEMORY_TOP_K', 'memory', '自动注入的普通条目上限', 'integer', '6', { min: 0, max: 50, hint: '受保护条目另计，全部仍受 token 预算约束。' }),
    ]
    page.on('pageerror', error => errors.push(error.message))
    await page.route('**/*', async route => {
      const request = route.request(), url = new URL(request.url())
      if (url.origin !== 'http://settings-tabs.test') return route.abort()
      if (!url.pathname.startsWith('/api/')) {
        const file = path.resolve(dist, url.pathname === '/' ? 'index.html' : '.' + url.pathname)
        if (!file.startsWith(dist + path.sep)) return route.abort()
        try { return await route.fulfill({ path: file }) }
        catch { return route.fulfill({ status: 404, body: '' }) }
      }
      const json = value => route.fulfill({ json: value })
      if (url.pathname === '/api/auth/me') return json({ id: 'fixture', username: 'fixture', nickname: '验收用户' })
      if (url.pathname === '/api/health') return json({ status: 'ok' })
      if (url.pathname === '/api/settings') return json({
        models: [], defaultModelId: 'env', embedding: { mode: 'llm' }, rerank: { mode: 'off' },
      })
      if (url.pathname.startsWith('/api/system/')) {
        systemRequests.push(url.pathname)
        return json([])
      }
      if (url.pathname === '/api/settings/deployment') {
        if (request.method() === 'PUT') {
          const changes = request.postDataJSON()
          writes.push(changes)
          settings = settings.map(field => Object.hasOwn(changes, field.key)
            ? { ...field, saved: changes[field.key], pendingRestart: true, resettable: changes[field.key] !== null } : field)
        }
        return json(settings)
      }
      return json([])
    })
    await openTab(page, 'http://settings-tabs.test/#/settings')
    const tabs = page.getByRole('tablist')
    const tab = name => tabs.getByRole('tab', { name, exact: true })
    const selector = page.getByRole('combobox', { name: '设置分类', exact: true })
    const selectPanel = async name => {
      if (desktop) { await tab(name).click(); return }
      await selector.click()
      await page.getByRole('listbox', { name: '设置分类', exact: true }).getByRole('option', { name, exact: true }).click()
    }
    await page.getByRole('tabpanel', { name: '大模型' }).waitFor()
    if (width === 1280) {
      // Exercise a non-overlay scrollbar even on systems that hide scrollbars by default.
      await page.addStyleTag({ content: `
        .sl-settings__content { scrollbar-width: auto !important; scrollbar-color: auto !important; }
        .sl-settings__content::-webkit-scrollbar { width: 16px !important; }
      ` })
    }
    await page.evaluate(async () => {
      await document.fonts.ready
      // Wait for the dashboard's opening transform before measuring screen coordinates.
      await Promise.all(document.getAnimations().filter(a => a.effect.getTiming().iterations !== Infinity)
        .map(a => a.finished.catch(() => {})))
    })
    const contentArea = page.locator('.sl-settings__content')
    const navArea = page.locator('.sl-settings__navigation')
    const positions = () => page.locator('.sl-settings__tabs button:visible, .sl-settings__mobile-select:visible')
      .evaluateAll(items => items.map(item => {
        const { x, y, width, height } = item.getBoundingClientRect()
        return [x, y, width, height]
      }))
    const navLayout = () => page.locator('.sl-settings__tabs button:visible, .sl-settings__mobile-select:visible')
      .evaluateAll(items => {
        const nav = document.querySelector('.sl-settings__navigation')
        const scrollTop = nav ? nav.scrollTop : 0
        return items.map(item => {
          const { x, y, width, height } = item.getBoundingClientRect()
          return [x, Math.round((y + scrollTop) * 10) / 10, width, height]
        })
      })
    const initialPositions = await positions()
    const initialNavLayout = await navLayout()
    const initialContentWidth = await contentArea.evaluate(el => el.clientWidth)
    const pageColor = await page.locator('.sl-settings').evaluate(el => getComputedStyle(el).backgroundColor)
    assert.equal(await page.locator('.dash-tab.is-active').evaluate(el =>
      getComputedStyle(el, '::before').backgroundColor), pageColor, 'active tab flows into the settings page')
    assert.ok(await navArea.evaluate((nav, bg) => {
      const style = getComputedStyle(nav)
      return style.borderInlineEndWidth === '0px' && [bg, 'rgba(0, 0, 0, 0)'].includes(style.backgroundColor)
    }, pageColor), 'no colored sidebar or vertical divider')
    assert.equal(initialPositions.length, desktop ? 16 : 1)
    if (desktop) {
      assert.ok(initialPositions.every(([, , , h]) => h >= 37.5), `sidebar tabs must keep natural height (38px), got ${JSON.stringify(initialPositions.map(p => p[3]))}`)
      assert.ok(await navArea.evaluate(el => el.scrollHeight > el.clientHeight), 'long sidebar scrolls naturally inside default window')
    }
    assert.equal(await page.getByRole('tabpanel').count(), 1)
    if (desktop) {
      const sidebar = await tabs.boundingBox()
      const content = await page.getByRole('tabpanel').boundingBox()
      assert.ok(sidebar.x + sidebar.width <= content.x, 'the sidebar sits to the left of the panel')
      assert.equal(await tabs.getAttribute('aria-orientation'), 'vertical')
      await tab('大模型').press('ArrowDown')
      assert.equal(await tab('Embedding').getAttribute('aria-selected'), 'true')
    } else {
      assert.equal(await tabs.count(), 0)
      await selectPanel('Embedding')
    }
    assert.equal(await page.getByRole('tabpanel').getAttribute('id'), 'settings-embedding')
    await selectPanel('部署')
    await page.getByText('/data/rukksh.db', { exact: false }).waitFor()
    const fieldBoxes = await page.getByRole('tabpanel').locator('.sl-deploy__field').evaluateAll(els =>
      els.map(el => {
        const { x, y, width: w, height: h } = el.getBoundingClientRect()
        return { x, y, w, h }
      }),
    )
    assert.ok(fieldBoxes.length >= 14)
    for (let i = 1; i < fieldBoxes.length; i += 1) {
      assert.ok(
        fieldBoxes[i].y >= fieldBoxes[i - 1].y + fieldBoxes[i - 1].h - 1,
        `deployment fields must stack in a single vertical list: row ${i - 1}=${JSON.stringify(fieldBoxes[i - 1])} row ${i}=${JSON.stringify(fieldBoxes[i])}`,
      )
    }
    if (process.env.RUKKSH_SCREENSHOT_DIR) {
      await page.screenshot({ path: path.join(process.env.RUKKSH_SCREENSHOT_DIR, `deploy-list-${width}-${scheme}.png`), animations: 'disabled' })
    }
    const saveBar = page.getByRole('tabpanel').locator('.sl-deploy__bar')
    const barColor = () => saveBar.evaluate(el => getComputedStyle(el).backgroundColor)
    const idleColor = await barColor()
    assert.notEqual(idleColor, pageColor, 'idle action bar is distinct from the form')
    const idleBounds = await saveBar.boundingBox()
    const firstField = page.getByRole('spinbutton', { name: '浏览器参数 0', exact: true })
    await firstField.fill('9')
    assert.notEqual(await barColor(), idleColor, 'unsaved changes highlight the action bar')
    assert.deepEqual(await saveBar.boundingBox(), idleBounds, 'editing does not move the action bar')
    await firstField.fill('8')
    assert.equal(await barColor(), idleColor)
    assert.equal(await contentArea.evaluate(el => el.clientWidth), initialContentWidth, 'scrollbar space is stable')
    assert.deepEqual(await positions(), initialPositions, 'loading a long category keeps every menu item in place')
    assert.ok(await contentArea.evaluate(el => {
      el.scrollTop = el.scrollHeight
      return el.scrollTop > 0
    }), 'long forms scroll within the content area')
    const lastField = await page.getByRole('spinbutton', { name: '浏览器参数 11' }).boundingBox()
    const endBounds = await saveBar.boundingBox()
    assert.ok(lastField.y + lastField.height < endBounds.y, 'last input scrolls clear of the action bar')
    assert.ok(Math.abs(endBounds.y - idleBounds.y) < 1, 'save bar stays pinned when scrolling')
    assert.deepEqual(await positions(), initialPositions, 'scrolling the form leaves navigation untouched')
    await selectPanel('部署')
    assert.ok(await contentArea.evaluate(el => el.scrollTop > 0), 'reselecting the current category retains the scroll position')
    assert.equal(await page.getByRole('tabpanel').getByRole('textbox', { name: 'SQLite 数据库' }).count(), 0)
    await selectPanel('上下文')
    assert.equal(await contentArea.evaluate(el => el.scrollTop), 0)
    assert.deepEqual(await navLayout(), initialNavLayout, 'switching back to a short category preserves sidebar geometry')
    const dynamic = page.getByRole('checkbox', { name: /动态单聊上下文/ })
    await dynamic.check()
    await page.getByText('1 项更改未保存').waitFor()
    await selectPanel('记忆')
    const cap = page.getByRole('spinbutton', { name: '自动注入的普通条目上限' })
    await cap.fill('8')
    await selectPanel('上下文')
    assert.equal(await dynamic.isChecked(), true, 'switching tabs retains an unsaved context draft')
    await page.getByRole('button', { name: '保存设置' }).click()
    await page.getByText('已保存。重启 rukksh 后应用变更。').waitFor()
    await saveBar.getByText('已保存，等待重启').waitFor()
    assert.equal(await page.getByRole('tabpanel').getByText('1 项更改未保存').count(), 0)
    assert.deepEqual(writes, [{ CONTEXT_EPHEMERAL_CHAT: 'true' }])
    await selectPanel('记忆')
    assert.equal(await cap.inputValue(), '8', 'saving another tab leaves the memory draft intact')
    if (process.env.RUKKSH_SCREENSHOT_DIR) {
      await page.screenshot({ path: path.join(process.env.RUKKSH_SCREENSHOT_DIR, `memory-list-${width}-${scheme}.png`), animations: 'disabled' })
    }
    assert.equal(await page.getByRole('tabpanel').count(), 1)
    await selectPanel('设备信息')
    const sharing = name => page.getByRole('checkbox', { name, exact: true })
    await page.waitForFunction(() => document.querySelector('[aria-label="基本信息"]')?.checked)
    await page.getByText(/网页端 · Chrome/).waitFor()
    assert.deepEqual(await navLayout(), initialNavLayout, 'async device preview does not move the menu')
    if (process.env.RUKKSH_SCREENSHOT_DIR) {
      await page.screenshot({ path: path.join(process.env.RUKKSH_SCREENSHOT_DIR, `client-info-${width}.png`) })
    }
    assert.equal(await sharing('详细硬件').isChecked(), false)
    assert.equal(await sharing('代理线索').isDisabled(), true)
    assert.equal(await sharing('连接 IP').isChecked(), false)
    // On short screens checking the last switch scrolls the form to bring it into view.
    const basicOffset = () => sharing('基本信息').evaluate(el =>
      el.getBoundingClientRect().top - el.closest('[role="tabpanel"]').getBoundingClientRect().top)
    const initialTop = await basicOffset()
    const beforeTogglePositions = await positions()
    await sharing('连接 IP').check()
    await sharing('基本信息').uncheck()
    await page.getByText('连接 IP 由服务器补充', { exact: true }).waitFor()
    assert.equal(await basicOffset(), initialTop)
    assert.deepEqual(await positions(), beforeTogglePositions, 'device setting changes keep navigation fixed')
    await selectPanel('记忆')
    await selectPanel('设备信息')
    await page.waitForFunction(() => document.querySelector('[aria-label="连接 IP"]')?.checked)
    assert.equal(await sharing('基本信息').isChecked(), false)
    await page.getByText('连接 IP 由服务器补充', { exact: true }).waitFor()
    assert.equal(await page.evaluate(() => document.body.scrollWidth <= innerWidth), true)
    if (width === 1440) {
      await page.getByRole('button', { name: '最大化窗口' }).click()
      const maximized = await positions()
      await selectPanel('部署')
      assert.deepEqual(await positions(), maximized)
      await page.getByRole('button', { name: '还原窗口大小' }).click()
      assert.deepEqual(await navLayout(), initialNavLayout)
      await selectPanel('设备信息')
    }
    if (desktop) {
      await page.setViewportSize({ width, height: 480 })
      await tab('设备信息').press('End')
      assert.equal(await tab('危险操作').getAttribute('aria-selected'), 'true')
      const scrolled = await positions()
      await selectPanel('记忆')
      assert.deepEqual(await positions(), scrolled, 'selecting a visible item preserves the scrolled sidebar')
      await tab('记忆').press('Home')
      assert.equal(await tab('大模型').getAttribute('aria-selected'), 'true')
    }
    if (width === 390) {
      // At the 44rem breakpoint a scrollbar must never toggle the layout on its own.
      await page.setViewportSize({ width: 703, height })
      await selector.waitFor()
      await selectPanel('部署')
      assert.equal((await positions()).length, 1)
      await page.setViewportSize({ width: 704, height })
      await tabs.waitFor()
      const atBreakpoint = await navLayout()
      assert.equal(atBreakpoint.length, 16)
      await tab('记忆').click()
      assert.deepEqual(await navLayout(), atBreakpoint)
      assert.equal(await cap.inputValue(), '8')
    }
    assert.deepEqual(systemRequests, [], 'unused system tabs must stay lazy and not fire system API requests')
    assert.deepEqual(errors, [])
    await page.close()
    console.log(`${width}px: ${desktop ? 'left sidebar and keyboard tabs' : 'compact category select'}, one panel, drafts and saving passed`)
  }
} finally { await browser.close() }
