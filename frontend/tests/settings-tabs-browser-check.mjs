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
      localStorage.setItem('rukksh.theme.v4', JSON.stringify({ v: 4, themeId: 'old', schemeMode, override: { seed: {} } }))
    }, scheme)
    const errors = [], writes = []
    let settings = [
      option('RUKKSH_DB_PATH', 'server', 'SQLite 数据库', 'text', '/data/rukksh.db', { editable: false, source: 'launcher' }),
      ...Array.from({ length: 12 }, (_, i) => option(`BROWSER_${i}`, 'browser', `浏览器参数 ${i}`, 'integer', '8')),
      option('CONTEXT_EPHEMERAL_CHAT', 'context', '动态单聊上下文', 'boolean', 'false'),
      option('MEMORY_TOP_K', 'memory', '自动注入的普通条目上限', 'integer', '6', { min: 0, max: 50 }),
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
    await page.goto('http://settings-tabs.test/#/settings')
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
    const positions = () => page.locator('.sl-settings__tabs button:visible, .sl-settings__mobile-select:visible')
      .evaluateAll(items => items.map(item => {
        const { x, y, width, height } = item.getBoundingClientRect()
        return [x, y, width, height]
      }))
    const initialPositions = await positions()
    const initialContentWidth = await contentArea.evaluate(el => el.clientWidth)
    const pageColor = await page.locator('.sl-settings').evaluate(el => getComputedStyle(el).backgroundColor)
    assert.equal(await page.locator('.dash-tab.is-active').evaluate(el =>
      getComputedStyle(el, '::before').backgroundColor), pageColor, 'active tab flows into the settings page')
    assert.ok(await page.locator('.sl-settings__navigation').evaluate((nav, bg) => {
      const style = getComputedStyle(nav)
      return style.borderInlineEndWidth === '0px' && [bg, 'rgba(0, 0, 0, 0)'].includes(style.backgroundColor)
    }, pageColor), 'no colored sidebar or vertical divider')
    assert.equal(initialPositions.length, desktop ? 12 : 1)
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
    assert.deepEqual(await positions(), initialPositions, 'switching back to a short category leaves the menu in place')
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
    assert.equal(await page.getByRole('tabpanel').count(), 1)
    await selectPanel('设备信息')
    const sharing = name => page.getByRole('checkbox', { name, exact: true })
    await page.waitForFunction(() => document.querySelector('[aria-label="基本信息"]')?.checked)
    await page.getByText(/网页端 · Chrome/).waitFor()
    assert.deepEqual(await positions(), initialPositions, 'async device preview does not move the menu')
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
    await sharing('连接 IP').check()
    await sharing('基本信息').uncheck()
    await page.getByText('连接 IP 由服务器补充', { exact: true }).waitFor()
    assert.equal(await basicOffset(), initialTop)
    assert.deepEqual(await positions(), initialPositions, 'device setting changes keep navigation fixed')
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
      assert.deepEqual(await positions(), initialPositions)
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
      const atBreakpoint = await positions()
      assert.equal(atBreakpoint.length, 12)
      await tab('记忆').click()
      assert.deepEqual(await positions(), atBreakpoint)
      assert.equal(await cap.inputValue(), '8')
    }
    assert.deepEqual(errors, [])
    await page.close()
    console.log(`${width}px: ${desktop ? 'left sidebar and keyboard tabs' : 'compact category select'}, one panel, drafts and saving passed`)
  }
} finally { await browser.close() }
