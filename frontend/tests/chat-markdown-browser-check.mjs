import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'
import { build } from 'vite'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const require = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))
const { chromium } = require('playwright')
const output = path.resolve(frontend, '../backend/target/chat-markdown-browser-check')
await fs.mkdir(output, { recursive: true })
const content = [
  '正文保持 16px。<small>补充 **重点** <small>嵌套说明</small></small> 后续正文。',
  '<small>独立补充说明</small>',
  '换行前<br>换行后，H<sub>2</sub>O，x<sup>2</sup>。',
  '`<small>行内代码</small>`',
  '```html\n<small>代码块示例</small>\n```',
  '| 名称 | 说明 |\n| --- | --- |\n| small | <small>表格说明</small> |',
  '- [x] 已完成\n- [ ] 待办',
  '[网页链接](https://example.com) 与 <a href="javascript:alert(1)">危险链接</a>',
  '<small style="font-size:1px;color:transparent" class="hidden" onclick="window.pwned=1">清洗后的说明</small>',
  '<script>window.pwned=1</script><iframe src="https://evil.test"></iframe><svg onload="window.pwned=1"></svg>',
  '<img src="javascript:alert(1)" onerror="window.pwned=1" alt="危险图片">',
  '![生成图片](/api/comfyui/images/12345678-1234-1234-1234-123456789abc)',
  '<small>未闭合但保留正文',
].join('\n\n')
const userText = '<small>用户原文</small>'
const xmlReply = [
  '## 时间：上午 ／ 地点：正门',
  '',
  '<details>',
  '<summary>角色设定</summary>',
  '**示例角色**',
  '- 性格：温和而冷静',
  '- 特点：条理清晰',
  '</details>',
  '',
  '<jp>',
  '朝の光が正門の前に差し込んでいた。',
  '「おはようございます。準備はできていますか？」',
  '「それでは、案内しますね」',
  '</jp>',
  '',
  '<zh>',
  '清晨的阳光洒在正门之前。',
  '「早上好。已经准备好了吗？」',
  '「那么，由我来带路吧。」',
  '</zh>',
  '',
  '<xml>紧邻块一</xml><xml>紧邻块二</xml>',
  '',
  '<scene>',
  '    <narration>微风吹过广场。</narration>',
  '    <dialogue>「请这边走。」</dialogue>',
  '</scene>',
  '',
  '<jp onclick="window.pwned=1" style="color:red"><script>window.pwned=2</script>安全文本</jp>',
  '<style>body{display:none}</style>',
  '',
  '```xml',
  '<jp>代码块保持原样</jp><zh>不要拆分</zh>',
  '```',
  '',
  '---',
  '',
  '她转身向前迈步。',
].join('\n')
const xmlUserText = '<jp>用户原文</jp><zh>保持原样</zh>'
const fixture = `import React from 'react'; import {createRoot} from 'react-dom/client';
import ChatMarkdown from '/src/components/ChatMarkdown';
import {initAppearance} from '/src/appearance'; import '/src/index.css';
import '/src/components/rukkshAppearance.css'; import '/src/pages/agent/agent.css';
initAppearance(); createRoot(document.getElementById('root')).render(<main className="p-4 font-sans text-md leading-relaxed text-fg bg-bg">
<section id="answer"><ChatMarkdown content={${JSON.stringify(content)}}/></section>
<section id="user"><ChatMarkdown content={${JSON.stringify(userText)}} onBubble/></section>
<section id="home-surface" className="rukksh-surface mt-6 rounded-xl p-6">
  <div id="xml-answer" className="sl-chat__answer" style={{maxWidth: 'min(720px, 100%)'}}><ChatMarkdown content={${JSON.stringify(xmlReply)}}/></div>
  <div id="xml-user" className="mt-4"><ChatMarkdown content={${JSON.stringify(xmlUserText)}} onBubble/></div>
</section>
</main>);`
const bundle = await build({
  root: frontend,
  build: { write: false, cssCodeSplit: false, rollupOptions: {
    input: path.join(frontend, 'src/__chat_markdown_fixture.tsx'),
    output: { entryFileNames: 'fixture.js' },
  } },
  plugins: [{ name: 'chat-markdown-fixture',
    resolveId(id) { if (id.endsWith('__chat_markdown_fixture.tsx')) return path.join(frontend, 'src/__chat_markdown_fixture.tsx').replaceAll('\\', '/') },
    load(id) { if (id.endsWith('__chat_markdown_fixture.tsx')) return fixture },
  }],
})
let browser
try {
  browser = await chromium.launch({ channel: 'chrome', headless: true })
  const page = await browser.newPage({ viewport: { width: 1280, height: 1000 } })
  const errors = [], external = []
  page.on('pageerror', error => errors.push(error.message))
  await page.route('**/*', async route => {
    const url = new URL(route.request().url())
    if (url.origin !== 'http://chat-markdown.test') { external.push(url.href); return route.abort() }
    const pathname = url.pathname.slice(1)
    if (pathname.startsWith('api/comfyui/images/')) {
      return route.fulfill({ contentType: 'image/png', body: Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a1d8AAAAASUVORK5CYII=', 'base64') })
    }
    if (!pathname) {
      const css = bundle.output.filter(item => item.fileName.endsWith('.css')).map(item => `<link rel="stylesheet" href="/${item.fileName}">`).join('')
      return route.fulfill({ contentType: 'text/html', body: `<html><meta name="viewport" content="width=device-width,initial-scale=1">${css}<div id="root"></div><script type="module" src="/fixture.js"></script></html>` })
    }
    const asset = bundle.output.find(item => item.fileName === pathname)
    if (!asset) return route.fulfill({ status: 404, body: '' })
    return route.fulfill({ contentType: pathname.endsWith('.css') ? 'text/css' : 'text/javascript', body: asset.type === 'chunk' ? asset.code : Buffer.from(asset.source) })
  })
  await page.goto('http://chat-markdown.test')
  const answer = page.locator('#answer')
  await answer.locator('small').first().waitFor()
  assert.equal(await answer.locator('small strong').innerText(), '重点')
  assert.equal(await answer.locator('small small').innerText(), '嵌套说明')
  assert.equal(await answer.locator('sub').innerText(), '2')
  assert.equal(await answer.locator('sup').innerText(), '2')
  assert.equal(await answer.locator('br').count(), 1)
  assert.equal(await answer.locator('code').first().innerText(), '<small>行内代码</small>')
  assert.equal(await answer.locator('pre code').innerText(), '<small>代码块示例</small>\n')
  assert.equal(await answer.locator('td small').innerText(), '表格说明')
  assert.equal(await answer.locator('input[type="checkbox"]:disabled').count(), 2)
  assert.equal(await answer.getByRole('link', { name: '网页链接' }).getAttribute('target'), '_blank')
  assert.equal(await answer.locator('a').filter({ hasText: '危险链接' }).getAttribute('href'), null)
  assert.equal(await answer.locator('script,iframe,svg,style,[onclick],[onerror],[style],.hidden').count(), 0)
  assert.equal(await page.evaluate(() => window.pwned), undefined)
  assert.deepEqual(external, [])
  assert.equal(await page.locator('#user').innerText(), userText)
  assert.equal(await page.locator('#user small').count(), 0)
  await answer.getByRole('button', { name: '预览生成图片' }).waitFor()
  await answer.getByRole('button', { name: '预览生成图片' }).click()
  await page.getByRole('button', { name: '关闭图片预览' }).click()
  await page.getByRole('button', { name: '关闭图片预览' }).waitFor({ state: 'hidden' })
  assert.ok((await answer.innerText()).includes('未闭合但保留正文'))

  // Multi-XML block formatting, line breaks, nested blocks, details markdown, and XSS safety
  const xmlAnswer = page.locator('#xml-answer')
  const jpBlock = xmlAnswer.locator('.chat-md-xml[data-xml-tag="jp"]').first()
  const zhBlock = xmlAnswer.locator('.chat-md-xml[data-xml-tag="zh"]').first()
  await jpBlock.waitFor()
  await zhBlock.waitFor()
  assert.equal(await jpBlock.locator('br').count(), 2)
  assert.equal(await zhBlock.locator('br').count(), 2)
  assert.equal((await jpBlock.innerText()).split('\n').length, 3)
  assert.equal((await zhBlock.innerText()).split('\n').length, 3)

  const jpBox = await jpBlock.boundingBox()
  const zhBox = await zhBlock.boundingBox()
  assert.ok(jpBox && zhBox && jpBox.y + jpBox.height + 6 < zhBox.y, 'Expected <jp> and <zh> blocks to stack vertically with spacing')

  const adjBlocks = xmlAnswer.locator('.chat-md-xml[data-xml-tag="xml"]')
  assert.equal(await adjBlocks.count(), 2)
  const adj0 = await adjBlocks.nth(0).boundingBox()
  const adj1 = await adjBlocks.nth(1).boundingBox()
  assert.ok(adj0 && adj1 && adj0.y + adj0.height + 6 < adj1.y, 'Expected adjacent <xml> blocks to break onto separate vertical blocks')

  const scene = xmlAnswer.locator('.chat-md-xml[data-xml-tag="scene"]')
  assert.equal(await scene.locator('.chat-md-xml[data-xml-tag="narration"]').innerText(), '微风吹过广场。')
  assert.equal(await scene.locator('.chat-md-xml[data-xml-tag="dialogue"]').innerText(), '「请这边走。」')
  const narrBox = await scene.locator('.chat-md-xml[data-xml-tag="narration"]').boundingBox()
  const dialBox = await scene.locator('.chat-md-xml[data-xml-tag="dialogue"]').boundingBox()
  assert.ok(narrBox && dialBox && narrBox.y + narrBox.height < dialBox.y, 'Expected nested XML blocks to stack vertically')

  assert.equal(await xmlAnswer.locator('pre code').innerText(), '<jp>代码块保持原样</jp><zh>不要拆分</zh>\n')
  assert.equal(await xmlAnswer.locator('script,style,[onclick],[style]').count(), 0)
  assert.equal(await page.evaluate(() => window.pwned), undefined)
  assert.equal(await page.locator('#xml-user').innerText(), xmlUserText)
  assert.equal(await page.locator('#xml-user .chat-md-xml').count(), 0)

  // Verify <details> parses markdown without blank line and toggles cleanly
  const details = xmlAnswer.locator('details.chat-md-details')
  await details.locator('summary').click()
  assert.equal(await details.getAttribute('open'), '')
  assert.equal(await details.locator('strong').innerText(), '示例角色')
  assert.equal(await details.locator('li').count(), 2)

  for (const width of [1280, 390]) {
    await page.setViewportSize({ width, height: 1000 })
    assert.equal(await answer.locator('p').first().evaluate(el => getComputedStyle(el).fontSize), '16px')
    const expected = width === 1280 ? '14px' : '16px'
    for (const small of await answer.locator('small').all()) {
      assert.equal(await small.evaluate(el => getComputedStyle(el).fontSize), expected)
    }
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1))
    await page.screenshot({ path: path.join(output, `answer-${width}.png`), fullPage: true })
    await page.locator('#home-surface').screenshot({ path: path.join(output, `xml-light-${width}.png`) })
    await page.evaluate(() => { document.documentElement.dataset.scheme = 'dark' })
    await page.locator('#home-surface').screenshot({ path: path.join(output, `xml-dark-${width}.png`) })
    await page.evaluate(() => { document.documentElement.dataset.scheme = 'light' })
  }
  await page.evaluate(() => { document.documentElement.style.fontSize = '200%' })
  assert.equal(await answer.locator('small').first().evaluate(el => getComputedStyle(el).fontSize), '32px')
  assert.ok((await answer.innerText()).includes('后续正文'))
  assert.deepEqual(errors, [])
  console.log('Chat Markdown: safe HTML, multi-XML blocks, line breaks, details disclosure, nested small, code literals, GFM, links, authenticated image preview, light/dark mobile and 200% text passed.')
} finally {
  await browser?.close()
}
