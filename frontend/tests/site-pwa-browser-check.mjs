import { openTab } from './dashboardFixture.mjs'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const dist = path.resolve(process.env.RUKKSH_FRONTEND_DIST || path.join(frontend, 'dist'))
const screenshotDir = process.env.RUKKSH_SCREENSHOT_DIR || ''
const require = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))
const { chromium } = require('playwright')
const browser = await chromium.launch({ channel: 'chrome', headless: true })

const sampleIconPath = path.join(dist, 'icon-128x128.png')
const sampleIconBytes = fs.readFileSync(sampleIconPath)

try {
  for (const [label, width, height, scheme, desktop] of [
    ['desktop-light', 1440, 900, 'light', true],
    ['desktop-dark', 1280, 820, 'dark', true],
    ['mobile-dark', 390, 844, 'dark', false],
    ['narrow-light', 320, 568, 'light', false],
  ]) {
    const page = await browser.newPage({ viewport: { width, height } })
    await page.addInitScript(schemeMode => {
      localStorage.setItem('rukksh.appearance', schemeMode)
    }, scheme)

    const errors = []
    let siteState = {
      name: 'Rukksh',
      customName: null,
      defaultName: 'Rukksh',
      customIcon: false,
      iconVersion: null,
      iconUrl: '/icon-192x192.png',
      icon512Url: '/icon-512x512.png',
      updatedAt: null,
    }
    let uploadedBytes = 0
    let nameWrites = []

    page.on('pageerror', error => errors.push(error.message))

    await page.route('**/*', async route => {
      const request = route.request()
      const url = new URL(request.url())
      if (url.origin !== 'http://site-pwa.test') return route.abort()
      if (!url.pathname.startsWith('/api/')) {
        const file = path.resolve(dist, url.pathname === '/' ? 'index.html' : '.' + url.pathname)
        if (!file.startsWith(dist + path.sep)) return route.abort()
        try { return await route.fulfill({ path: file }) }
        catch { return route.fulfill({ status: 404, body: '' }) }
      }
      const json = value => route.fulfill({ json: value })
      if (url.pathname === '/api/auth/me') return json({ id: 'fixture', username: 'owner', nickname: '站点管理员', role: 'admin' })
      if (url.pathname === '/api/health') return json({ status: 'ok' })
      if (url.pathname === '/api/events/stream' || url.pathname === '/api/system/stream') {
        return route.fulfill({ contentType: 'text/event-stream', body: '' })
      }
      if (url.pathname === '/api/settings') {
        return json({ models: [], defaultModelId: 'env', embedding: { mode: 'llm' }, rerank: { mode: 'off' } })
      }
      if (url.pathname === '/api/site') return json(siteState)
      if (url.pathname === '/api/settings/site/instance') {
        return json({ mode: 'service', os: 'Debian', osVersion: '12', label: 'Service · Debian 12' })
      }
      if (url.pathname === '/api/site/manifest.webmanifest') {
        return route.fulfill({
          contentType: 'application/manifest+json;charset=UTF-8',
          body: JSON.stringify({
            id: '/',
            name: siteState.name,
            short_name: siteState.name,
            start_url: '/',
            scope: '/',
            display: 'standalone',
            icons: [
              { src: siteState.iconUrl, sizes: '192x192', type: 'image/png', purpose: 'any' },
              { src: siteState.icon512Url, sizes: '512x512', type: 'image/png', purpose: 'any' },
            ],
          }),
        })
      }
      if (url.pathname.startsWith('/api/site/icon/')) {
        return route.fulfill({ contentType: 'image/png', body: sampleIconBytes })
      }
      if (url.pathname === '/api/settings/site' && request.method() === 'PUT') {
        const body = request.postDataJSON()
        const clean = typeof body?.name === 'string' && body.name.trim() ? body.name.trim() : null
        nameWrites.push(clean)
        siteState = {
          ...siteState,
          customName: clean,
          name: clean ?? siteState.defaultName,
          updatedAt: Date.now(),
        }
        return json(siteState)
      }
      if (url.pathname === '/api/settings/site/icon' && request.method() === 'POST') {
        const raw = request.postDataBuffer()
        uploadedBytes = raw ? raw.length : 0
        siteState = {
          ...siteState,
          customIcon: true,
          iconVersion: 'abc123def456',
          iconUrl: '/api/site/icon/192?v=abc123def456',
          icon512Url: '/api/site/icon/512?v=abc123def456',
          updatedAt: Date.now(),
        }
        return json(siteState)
      }
      if (url.pathname === '/api/settings/site/icon' && request.method() === 'DELETE') {
        siteState = {
          ...siteState,
          customIcon: false,
          iconVersion: null,
          iconUrl: '/icon-192x192.png',
          icon512Url: '/icon-512x512.png',
          updatedAt: Date.now(),
        }
        return json(siteState)
      }
      return json([])
    })

    await openTab(page, 'http://site-pwa.test/#/settings')
    await page.getByRole('tabpanel', { name: '大模型' }).waitFor()

    if (desktop) {
      await page.getByRole('tab', { name: '实例', exact: true }).click()
    } else {
      await page.getByRole('combobox', { name: '设置分类', exact: true }).click()
      await page.getByRole('listbox', { name: '设置分类', exact: true }).getByRole('option', { name: '实例', exact: true }).click()
    }

    const panel = page.getByRole('tabpanel', { name: '实例' })
    await panel.waitFor()
    await panel.getByText('Service · Debian 12', { exact: true }).waitFor()

    // 1. Update instance name
    const nameInput = panel.getByRole('textbox', { name: '实例名称', exact: true })
    await nameInput.fill('星港 AI 工作台')
    await panel.getByRole('button', { name: '保存名称', exact: true }).click()
    await page.waitForFunction(() => document.title === '星港 AI 工作台')
    assert.deepEqual(nameWrites, ['星港 AI 工作台'])
    assert.equal(await page.locator('meta[name="application-name"]').getAttribute('content'), '星港 AI 工作台')
    assert.equal(await page.locator('meta[name="apple-mobile-web-app-title"]').getAttribute('content'), '星港 AI 工作台')
    assert.equal(await page.locator('link[rel="manifest"]').getAttribute('href'), '/api/site/manifest.webmanifest')

    // 2. Upload custom site icon
    await panel.locator('input[type="file"]').setInputFiles(sampleIconPath)
    await page.waitForFunction(() => {
      const icon = document.querySelector('link[rel="icon"]')
      return icon && icon.getAttribute('href') === '/api/site/icon/192?v=abc123def456'
    })
    assert.ok(uploadedBytes > 100, 'uploaded normalized PNG bytes should be non-empty')
    assert.equal(
      await page.locator('link[rel="apple-touch-icon"]').getAttribute('href'),
      '/api/site/icon/180?v=abc123def456',
    )

    // 3. Simulate browser beforeinstallprompt event and test one-click install button
    await page.evaluate(() => {
      window.__installPromptCalled = 0
      const event = new Event('beforeinstallprompt', { cancelable: true })
      event.prompt = async () => { window.__installPromptCalled++ }
      event.userChoice = Promise.resolve({ outcome: 'accepted', platform: 'web' })
      window.dispatchEvent(event)
    })

    const installBtn = panel.getByRole('button', { name: '安装「星港 AI 工作台」', exact: true })
    await installBtn.waitFor()
    if (screenshotDir && ['desktop-light', 'desktop-dark', 'mobile-dark'].includes(label)) {
      await page.screenshot({ path: path.join(screenshotDir, `site-settings-${label}.png`) })
    }

    await installBtn.click()
    await panel.getByText('已安装').waitFor()
    assert.equal(await page.evaluate(() => window.__installPromptCalled), 1)
    assert.equal(await installBtn.count(), 0)

    // 4. Reset icon and name back to defaults
    await panel.getByRole('button', { name: '恢复默认图标', exact: true }).click()
    await page.waitForFunction(() => {
      const icon = document.querySelector('link[rel="icon"][sizes="192x192"]')
      return icon && icon.getAttribute('href') === '/icon-192x192.png'
    })
    await panel.getByRole('button', { name: '恢复默认名称', exact: true }).click()
    await page.waitForFunction(() => document.title === 'Rukksh')

    assert.equal(await page.evaluate(() => document.body.scrollWidth <= innerWidth), true, `${label} must not overflow horizontally`)
    assert.deepEqual(errors, [])
    await page.close()
    console.log(`${label}: instance site naming, icon upload/reset, manifest/favicon sync, and PWA install prompt passed`)
  }
} finally {
  await browser.close()
}
