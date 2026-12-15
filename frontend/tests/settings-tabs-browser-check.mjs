import assert from 'node:assert/strict'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const dist = path.resolve(process.env.RUKKSH_FRONTEND_DIST || path.join(frontend, 'dist'))
const require = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))
const { chromium } = require('playwright')
const browser = await chromium.launch({ channel: 'chrome', headless: true })

const option = (key, group, label, type, active, properties = {}) => ({
  key, group, label, type, active, fallback: active, saved: null, hint: '', choices: [],
  min: null, max: null, source: 'default', editable: true, resettable: false, pendingRestart: false,
  ...properties,
})

try {
  for (const width of [1440, 390]) {
    const page = await browser.newPage({ viewport: { width, height: 900 } })
    const errors = [], writes = []
    let settings = [
      option('RUKKSH_DB_PATH', 'server', 'SQLite 数据库', 'text', '/data/rukksh.db', { editable: false, source: 'launcher' }),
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
    const desktop = width >= 768
    const tabs = page.getByRole('tablist')
    const tab = name => tabs.getByRole('tab', { name, exact: true })
    const selector = page.getByRole('combobox', { name: '设置分类', exact: true })
    const selectPanel = async name => {
      if (desktop) { await tab(name).click(); return }
      await selector.click()
      await page.getByRole('listbox', { name: '设置分类', exact: true }).getByRole('option', { name, exact: true }).click()
    }
    await page.getByRole('tabpanel', { name: '大模型' }).waitFor()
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
    assert.equal(await page.getByRole('tabpanel').getByRole('textbox', { name: 'SQLite 数据库' }).count(), 0)
    await selectPanel('上下文')
    const dynamic = page.getByRole('checkbox', { name: /动态单聊上下文/ })
    await dynamic.check()
    await selectPanel('记忆')
    const cap = page.getByRole('spinbutton', { name: '自动注入的普通条目上限' })
    await cap.fill('8')
    await selectPanel('上下文')
    assert.equal(await dynamic.isChecked(), true, 'switching tabs retains an unsaved context draft')
    await page.getByRole('button', { name: '保存设置' }).click()
    await page.getByText('已保存。重启 rukksh 后应用变更。').waitFor()
    assert.deepEqual(writes, [{ CONTEXT_EPHEMERAL_CHAT: 'true' }])
    await selectPanel('记忆')
    assert.equal(await cap.inputValue(), '8', 'saving another tab leaves the memory draft intact')
    assert.equal(await page.getByRole('tabpanel').count(), 1)
    await selectPanel('设备信息')
    const sharing = name => page.getByRole('checkbox', { name, exact: true })
    await page.waitForFunction(() => document.querySelector('[aria-label="基本信息"]')?.checked)
    await page.getByText(/网页端 · Chrome/).waitFor()
    if (process.env.RUKKSH_SCREENSHOT_DIR) {
      await page.screenshot({ path: path.join(process.env.RUKKSH_SCREENSHOT_DIR, `client-info-${width}.png`) })
    }
    assert.equal(await sharing('详细硬件').isChecked(), false)
    assert.equal(await sharing('代理线索').isDisabled(), true)
    assert.equal(await sharing('连接 IP').isChecked(), false)
    const initialTop = (await sharing('基本信息').boundingBox()).y
    await sharing('连接 IP').check()
    await sharing('基本信息').uncheck()
    await page.getByText('连接 IP 由服务器补充', { exact: true }).waitFor()
    assert.equal((await sharing('基本信息').boundingBox()).y, initialTop)
    await selectPanel('记忆')
    await selectPanel('设备信息')
    await page.waitForFunction(() => document.querySelector('[aria-label="连接 IP"]')?.checked)
    assert.equal(await sharing('基本信息').isChecked(), false)
    await page.getByText('连接 IP 由服务器补充', { exact: true }).waitFor()
    assert.equal(await page.evaluate(() => document.body.scrollWidth <= innerWidth), true)
    assert.deepEqual(errors, [])
    await page.close()
    console.log(`${width}px: ${desktop ? 'left sidebar and keyboard tabs' : 'compact category select'}, one panel, drafts and saving passed`)
  }
} finally { await browser.close() }
