import assert from 'node:assert/strict'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'
import path from 'node:path'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const require = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))
const { chromium } = require('playwright')
const browser = await chromium.launch({ channel: 'chrome', headless: true })
const dist = path.join(frontend, 'landing/dist')
const base = 'https://ginpika.github.io/rukksh/'

try {
  for (const width of [1440, 820, 390, 320]) {
    const lang = [390, 820].includes(width) ? 'zh' : 'en'
    const reduced = width === 320
    const page = await browser.newPage({
      viewport: { width, height: width > 760 ? 900 : 760 },
      reducedMotion: reduced ? 'reduce' : 'no-preference',
    })
    page.setDefaultTimeout(5000)
    const errors = []
    page.on('pageerror', e => errors.push(e.message))
    await page.route('**/*', async route => {
      const url = route.request().url().split('?')[0]
      if (url.startsWith(base)) {
        const file = path.resolve(dist, url.slice(base.length) || 'index.html')
        if (file.startsWith(dist + path.sep)) {
          try { return await route.fulfill({ path: file }) } catch { /* record broken links below */ }
        }
      }
      errors.push(url)
      return route.abort()
    })
    await page.goto(base + '?lang=' + lang)

    await page.locator('h1').waitFor()
    assert.equal(await page.locator('h1').innerText(), 'Rukksh')
    assert.deepEqual(await page.locator('.brand').allTextContents(), ['Rukksh', 'Rukksh'])
    assert.equal(await page.locator('#story, a[href="#story"]').count(), 0)
    const start = await page.locator('#start').boundingBox()
    assert.ok(Math.abs(start.x + start.width / 2 - width / 2) < 1)
    const nav = await page.locator('nav.frame').boundingBox()
    const demo = await page.locator('#demo').boundingBox()
    assert.ok(nav.x > demo.x && nav.x + nav.width < demo.x + demo.width)

    const app = page.frameLocator('iframe[title=Rukksh]')
    const heading = app.locator('.sl-chat__agent-heading')
    const pip = app.getByLabel('给 Pip 发消息', { exact: true })
    const answer = app.locator('.sl-chat__answer').last()
    const sidebar = app.locator('#rukksh-history')
    const openSidebar = async () => {
      const menu = app.getByRole('button', {name: '展开会话列表', exact: true})
      if (await menu.isVisible()) await menu.click()
    }
    await pip.waitFor()
    await heading.locator('.live-avatar svg').waitFor()
    const primary = sidebar.locator('.sl-agents__primary')
    assert.match(await primary.locator('.live-avatar img').getAttribute('src'), /^data:image\/svg\+xml,/)
    assert.equal(await sidebar.locator('.sl-agents__peer-avatar').count(), 4)
    assert.equal(await app.locator('html').getAttribute('data-scheme'), 'dark')
    assert.ok(await sidebar.evaluate(el => el.offsetWidth === Math.min(280, innerWidth - 32)))
    assert.equal(await page.evaluate(() => localStorage.getItem('rukksh.agent.lastSession')), null)
    assert.deepEqual(page.context().serviceWorkers(), [])
    assert.equal(await page.locator('html').getAttribute('lang'), lang === 'zh' ? 'zh-CN' : 'en')
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth), width)
    assert.ok(await page.locator('img').evaluateAll(imgs => imgs.every(img => img.naturalWidth > 0)))
    // Sample the composited page. WebGL discards its drawing buffer after presentation.
    const sampleLight = async () => {
      const png = await page.screenshot()
      return page.evaluate(async data => {
        const image = new Image()
        image.src = 'data:image/png;base64,' + data
        await image.decode()
        const c = new OffscreenCanvas(image.width, image.height).getContext('2d')
        c.drawImage(image, 0, 0)
        const btn = document.querySelector('.download').getBoundingClientRect()
        const rim = document.querySelector('#demo').getBoundingClientRect()
        const axis = btn.left + btn.width / 2
        const brightness = (x, y) => c.getImageData(x, y, 1, 1).data[1]
        const motion = x => c.getImageData(x, rim.top + 32, 8, 108).data
          .reduce((total, v, i) => total + v * (i + 1), 0)
        return {
          source: brightness(axis, 5),
          rim: brightness(rim.left + rim.width / 2, rim.top - 2),
          spill: Math.min(brightness(rim.left - 3, rim.top + 48), brightness(rim.right + 3, rim.top + 48)),
          motion: [motion(rim.left - 9), motion(rim.right + 1)],
        }
      }, png.toString('base64'))
    }
    let before = await sampleLight()
    for (let i = 0; i < 12 && (before.rim < 130 || before.spill < 85); i++) {
      await page.waitForTimeout(200)
      before = await sampleLight()
    }
    assert.ok(before.source > 150 && before.rim > 130 && before.spill > 85, JSON.stringify(before))
    await page.locator('.download').hover()
    await page.waitForTimeout(220)
    const after = await sampleLight()
    assert.ok(after.rim > 130 && after.spill > 85, 'hover should not restart the entrance')
    if (reduced) assert.deepEqual(after.motion, before.motion)
    else after.motion.forEach((value, i) => assert.notEqual(value, before.motion[i]))
    await page.locator('.download').click()
    assert.match(await page.locator('dialog a.platform-card').getAttribute('href'), /rukksh\/releases\/latest$/)
    assert.match(await page.locator('dialog [data-platform="android-pwa"]').innerText(), /PWA|APK/i)
    assert.match(await page.locator('dialog a.pill[href*="/releases/latest"]').getAttribute('href'), /rukksh\/releases\/latest$/)
    assert.match(await page.locator('dialog a.pill[href*="main.zip"]').getAttribute('href'), /rukksh\/archive\/refs\/heads\/main.zip$/)
    assert.match(await page.locator('dialog code').innerText(), /ghcr.io\/ginpika\/rukksh:latest/)
    await page.keyboard.press('Escape')
    await page.locator('dialog').waitFor({ state: 'hidden' })
    if (lang === 'zh') await page.locator('.language').click()

    // Vertical trackpad motion over the chat should scroll the landing page.
    const chat = app.locator('.sl-chat__scroll')
    await page.locator('#demo').evaluate(el => el.scrollIntoView({ behavior: 'instant' }))
    await chat.hover()
    const pageTop = await page.evaluate(() => scrollY)
    const chatTop = await chat.evaluate(el => el.scrollTop)
    await page.mouse.wheel(0, 95)
    await page.waitForFunction(y => scrollY >= y + 94, pageTop)
    await page.mouse.wheel(0, -95)
    await page.waitForFunction(y => Math.abs(scrollY - y) < 1, pageTop)
    assert.equal(await chat.evaluate(el => el.scrollTop), chatTop)

    await page.getByRole('button',{name:'Expand demo'}).click()
    await page.locator('.demo-window.wide').waitFor()
    const wideTop = await page.evaluate(() => scrollY)
    await chat.hover()
    await page.mouse.wheel(0, -95)
    await page.waitForTimeout(100)
    assert.equal(await page.evaluate(() => scrollY), wideTop)
    await pip.press('Escape')
    await page.locator('.demo-window.wide').waitFor({state:'detached'})
    await pip.fill('记住，Orbit 周五发布')
    await app.getByRole('button',{name:'发送消息',exact:true}).click()
    await heading.locator('[data-expression="happy"]').waitFor()
    await app.getByText(/记住了。你可以切换到/).waitFor()
    await app.locator(".sl-chat__stream").waitFor({ state: "detached" })
    await openSidebar()
    await sidebar.getByText('Kai',{exact:true}).click()
    const kai = app.getByLabel('给 Kai 发消息', {exact:true})
    await kai.waitFor()
    await kai.fill('你记住了什么？')
    await app.getByRole('button',{name:'发送消息',exact:true}).click()
    await app.locator('.sl-chat__answer pre').filter({hasText:'Orbit 周五发布'}).waitFor()
    assert.match(await answer.innerText(),/Orbit 周五发布/)
    await openSidebar()
    await sidebar.getByText('Orbit 开发组',{exact:true}).click()
    const group = app.getByPlaceholder(/输入群聊消息/)
    await group.fill('你好')
    await app.getByRole('button',{name:'发送',exact:true}).click()
    await app.getByText(/你好，我是 Pip/).last().waitFor()
    await app.locator(".sl-group__stop-btn").waitFor({ state: "detached" })
    await openSidebar()
    await sidebar.locator('.sl-agents__dashboard').click()
    const dashboard = app.getByRole('region', {name:'Dashboard',exact:true})
    const closeNotice = app.getByRole("button", {name: "关闭通知"}).first()
    if (await closeNotice.isVisible()) await closeNotice.click()
    await dashboard.getByRole('navigation',{name:'工具入口'}).getByRole('link',{name:'记忆',exact:true}).click()
    await app.locator('.mg-map canvas[data-nodes]').waitFor()
    assert.ok(Number(await app.locator('.mg-map canvas').getAttribute('data-nodes')) > 9)
    await dashboard.getByRole('button',{name:'关闭 Dashboard 窗口'}).click()
    await page.getByRole('button',{name:'Reset demo'}).click()
    await pip.waitFor()
    await app.locator('.sl-chat__answer').filter({hasText:'下一步'}).waitFor()
    assert.equal(await app.locator('.sl-chat__turn').count(), 2)
    await openSidebar()
    await primary.click()
    await app.locator('.sl-chat__answer').filter({ hasText: 'Orbit 的离线搜索' }).waitFor()
    await heading.locator('.live-avatar__face:not(.is-badge) svg').waitFor()
    assert.equal(await heading.locator('.live-avatar img').count(), 0)
    assert.deepEqual(errors, [])
    console.log('Pages embedded app passed', width, lang)
    await page.close()
  }
} finally {
  await browser.close()
}
