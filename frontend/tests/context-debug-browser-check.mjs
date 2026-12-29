import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'
import { build } from 'vite'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const require = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))
const { chromium } = require('playwright')
const output = path.resolve(frontend, '../backend/target/context-debug-browser-check')
await fs.mkdir(output, { recursive: true })

const fullBody = {
  model: 'gemini-4-neon',
  messages: [
    {
      role: 'system',
      content: '你是 Rukksh 的智能助手。\n\n---\n\n【当前任务角色】协助排查上下文装配结构。',
    },
    {
      role: 'user',
      content: '<context-reminder source="context_continuation" trust="data">\n【历史压缩交接】已完成前 3 轮背景梳理。\n</context-reminder>',
    },
    { role: 'user', content: '帮我检查今天的记忆同步状态' },
    { role: 'assistant', content: '已完成检查，记忆同步正常。' },
    { role: 'user', content: '再看下调试页的装配视图有没有遗漏字段' },
    {
      role: 'assistant',
      content: null,
      tool_calls: [{ id: 'call_1', type: 'function', function: { name: 'read_context_source', arguments: '{"ref":"message:1"}' } }],
    },
    { role: 'tool', tool_call_id: 'call_1', content: '原文回读结果：一切正常。' },
    { role: 'assistant', content: '已核对，分段信息完整。' },
    {
      role: 'user',
      content: '<context-reminder source="memory_directives" trust="authoritative_state">\n【用户全局规则】保持简洁。\n</context-reminder>\n\n'
        + '<context-reminder source="memory" trust="data">\n<rukksh-memory>\n用户正在排查上下文调试页。\n</rukksh-memory>\n</context-reminder>\n\n'
        + '<context-reminder source="cognitive_evolution" trust="data">\n【自我演化经验】排查问题先看完整链路。\n</context-reminder>\n\n'
        + '<context-reminder source="todos" trust="data">\n【会话待办】核对调试页分段展示。\n</context-reminder>',
    },
  ],
  tools: [
    {
      type: 'function',
      function: {
        name: 'read_context_source',
        description: '按引用分页读取历史原文',
        parameters: { type: 'object', properties: { ref: { type: 'string' } } },
      },
    },
  ],
  stream: true,
}

const fullRawContext = {
  body: fullBody,
  turns: [
    { from: 2, to: 4, source: 'USER_INPUT', replyMessageId: 101 },
    { from: 4, to: 8, source: 'USER_INPUT', replyMessageId: 102 },
  ],
  segments: [
    { from: 0, to: 1, kind: 'system', sources: ['system_base', 'scene_role'], replyMessageId: null },
    { from: 1, to: 2, kind: 'continuation', sources: ['context_continuation'], replyMessageId: null },
    { from: 2, to: 4, kind: 'turn', sources: ['USER_INPUT'], replyMessageId: 101 },
    { from: 4, to: 8, kind: 'turn', sources: ['USER_INPUT'], replyMessageId: 102 },
    { from: 8, to: 9, kind: 'reminder', sources: ['memory_directives', 'memory', 'cognitive_evolution', 'todos'], replyMessageId: null },
  ],
}

const emptyBody = {
  model: 'gemini-4-neon',
  messages: [
    { role: 'system', content: '你是 Rukksh 的智能助手。' },
    { role: 'user', content: '<context-reminder source="memory" trust="data">\n<rukksh-memory>\n基础画像。\n</rukksh-memory>\n</context-reminder>' },
  ],
  stream: true,
}

const emptyRawContext = {
  body: emptyBody,
  turns: [],
  segments: [
    { from: 0, to: 1, kind: 'system', sources: ['system_base'], replyMessageId: null },
    { from: 1, to: 2, kind: 'reminder', sources: ['memory'], replyMessageId: null },
  ],
}

const sessions = [
  { id: 'sess-full', title: 'Prefix-Stable 调试验证', agentId: null, updatedAt: Date.now() },
  { id: 'sess-empty', title: '新建空会话', agentId: null, updatedAt: Date.now() - 60_000 },
]

const manifestsBySession = {
  'sess-full': [{
    turnId: 2,
    executionId: 'exec-debug-01',
    round: 0,
    retry: 0,
    submission: 1,
    submittedAt: Date.now(),
    model: 'gemini-4-neon',
    bodyBytes: 4096,
    messageRoles: fullBody.messages.map(m => m.role),
    toolNames: ['read_context_source'],
    estimatedInputTokens: 2480,
    selection: {
      strategy: 'personal-chat-p3/v1',
      contextWindow: 131072,
      reservedOutputTokens: 8192,
      safetyTokens: 6554,
      estimatedInputTokens: 2480,
      historyWatermark: 102,
      sceneId: 7,
      scopeRevision: 2,
      selected: [
        { source: 'system_base', layer: 'INSTRUCTION', trust: 'INSTRUCTION', refs: [], reasons: [] },
        { source: 'scene_role', layer: 'TASK', trust: 'INSTRUCTION', refs: [], reasons: [] },
        { source: 'context_continuation', layer: 'TASK', trust: 'DATA', refs: [], reasons: [] },
        { source: 'history/USER_INPUT', layer: 'WORK', trust: 'TRANSCRIPT', refs: [{ kind: 'reply', value: 'message:102' }], reasons: [] },
        { source: 'memory_directives', layer: 'TASK', trust: 'AUTHORITATIVE_STATE', refs: [], reasons: [] },
        { source: 'memory', layer: 'EVIDENCE', trust: 'DATA', refs: [], reasons: [] },
        { source: 'cognitive_evolution', layer: 'EVIDENCE', trust: 'DATA', refs: [], reasons: [] },
        { source: 'todos', layer: 'TASK', trust: 'DATA', refs: [], reasons: [] },
      ],
      omitted: [],
      omittedCount: 0,
      epoch: { id: 2, stageTurnId: 1, cutoff: 90, reason: 'persisted' },
    },
  }],
  'sess-empty': [],
}

const fixture = `import React from 'react';
import { createRoot } from 'react-dom/client';
import ContextDebug from '/src/pages/ContextDebug.tsx';
import { initAppearance } from '/src/appearance';
import '/src/index.css';
import '/src/foundation.css';
initAppearance();
window.copied = null;
Object.defineProperty(navigator, 'clipboard', {
  value: { writeText: async text => { window.copied = text } },
});
createRoot(document.getElementById('root')).render(
  <main className="rukksh-surface" style={{ containerType: 'inline-size', minHeight: '100dvh', background: 'var(--sl-bg)', color: 'var(--sl-fg)' }}>
    <ContextDebug />
  </main>,
);`

const bundle = await build({
  root: frontend,
  build: {
    write: false,
    cssCodeSplit: false,
    rollupOptions: {
      input: path.join(frontend, 'src/__context_debug_fixture.tsx'),
      output: { entryFileNames: 'fixture.js' },
    },
  },
  plugins: [{
    name: 'context-debug-fixture',
    resolveId(id) {
      if (id.endsWith('__context_debug_fixture.tsx')) {
        return path.join(frontend, 'src/__context_debug_fixture.tsx').replaceAll('\\', '/')
      }
    },
    load(id) {
      if (id.endsWith('__context_debug_fixture.tsx')) return fixture
    },
  }],
})

let browser
try {
  browser = await chromium.launch({ channel: 'chrome', headless: true })
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
  const errors = []
  page.on('pageerror', error => errors.push(error.message))

  await page.route('**/*', async route => {
    const url = new URL(route.request().url())
    const pathname = url.pathname.slice(1)
    if (pathname === 'api/sessions') return route.fulfill({ json: sessions })
    if (pathname === 'api/sessions/sess-full/raw-context') return route.fulfill({ json: fullRawContext })
    if (pathname === 'api/sessions/sess-empty/raw-context') return route.fulfill({ json: emptyRawContext })
    if (pathname === 'api/sessions/sess-full/context-manifests') return route.fulfill({ json: manifestsBySession['sess-full'] })
    if (pathname === 'api/sessions/sess-empty/context-manifests') return route.fulfill({ json: manifestsBySession['sess-empty'] })
    if (pathname.endsWith('/scenes')) return route.fulfill({ json: { active: null, resumable: [] } })
    if (pathname === 'api/sessions/sess-full/turns/102/llm-calls') {
      return route.fulfill({
        json: {
          replyMessageId: 102,
          calls: [{
            round: 0,
            request: JSON.stringify({ model: 'gemini-4-neon', messages: [{ role: 'user', content: 'trace' }] }),
            response: JSON.stringify({ choices: [{ message: { content: 'ok' } }] }),
            withTools: true,
          }],
        },
      })
    }
    if (!pathname) {
      const css = bundle.output.filter(item => item.fileName.endsWith('.css')).map(item => `<link rel="stylesheet" href="/${item.fileName}">`).join('')
      return route.fulfill({
        contentType: 'text/html',
        body: `<!doctype html><html><head><meta charset="utf-8">${css}</head><body><div id="root"></div><script type="module" src="/fixture.js"></script></body></html>`,
      })
    }
    const asset = bundle.output.find(item => item.fileName === pathname)
    if (!asset) return route.fulfill({ status: 404, body: '' })
    await route.fulfill({
      contentType: pathname.endsWith('.css') ? 'text/css' : 'text/javascript',
      body: asset.type === 'chunk' ? asset.code : Buffer.from(asset.source),
    })
  })

  await page.goto('http://context-debug.test/')
  await page.getByRole('heading', { name: '动态上下文提醒' }).waitFor()

  const root = page.locator('.ctx-debug')
  const fullText = await root.innerText()
  assert.doesNotMatch(fullText, /未分组消息/, 'Prefix-Stable debug assembly must never show 未分组消息')
  assert.match(fullText, /9 条消息 · 2 个 Turn · 1 轮工具往返/)

  const indexButtons = await root.locator('.debug-assembly-index button strong').allInnerTexts()
  assert.deepEqual(indexButtons, ['动态上下文提醒', 'Turn 2', 'Turn 1', '压缩交接', '系统提示词'])
  assert.match(await root.locator('.debug-assembly-reader__head').innerText(), /尾部动态注入 · 全局规则、相关记忆、演化经验、待办与步骤 · 1 条消息/)
  assert.match(await root.locator('.debug-assembly-messages .raw-message-summary').first().innerText(), /全局规则、相关记忆、演化经验、待办与步骤/)

  // 复制 JSON 仍只复制 body，不包含 turns/segments 预览元数据
  await page.getByRole('button', { name: '复制预览 JSON' }).click()
  assert.deepEqual(JSON.parse(await page.evaluate(() => window.copied)), fullBody)

  await page.screenshot({ path: path.join(output, 'debug-1440-light.png'), fullPage: true })

  // 逐个切换分组：Turn 2（含实际请求/响应）、压缩交接、系统提示词
  await root.locator('.debug-assembly-index button', { hasText: 'Turn 2' }).click()
  await page.getByRole('heading', { name: 'Turn 2' }).waitFor()
  await page.getByRole('button', { name: '实际请求 / 响应' }).click()
  await page.getByText('共 1 轮 LLM 调用').waitFor()

  await root.locator('.debug-assembly-index button', { hasText: '压缩交接' }).click()
  assert.match(await root.locator('.debug-assembly-reader__head').innerText(), /历史压缩交接 · 1 条消息/)

  await root.locator('.debug-assembly-index button', { hasText: '系统提示词' }).click()
  assert.match(await root.locator('.debug-assembly-reader__head').innerText(), /静态系统前缀 · 基础提示词、任务段约束 · 1 条消息/)

  // 切换到空会话：应显示 0 个 Turn、系统提示词与动态上下文提醒，且绝不把 reminder 错判成 Turn 1
  await page.getByRole('combobox', { name: '调试会话' }).click()
  await page.getByRole('option', { name: /新建空会话/ }).click()
  await page.getByText('2 条消息 · 0 个 Turn').waitFor()
  const emptyTitles = await root.locator('.debug-assembly-index button strong').allInnerTexts()
  assert.deepEqual(emptyTitles, ['动态上下文提醒', '系统提示词'])
  assert.doesNotMatch(await root.innerText(), /未分组消息|Turn 1/)

  // 暗色 1280 与窄屏 390 布局验收
  await page.evaluate(() => localStorage.setItem('rukksh.appearance', 'dark'))
  await page.setViewportSize({ width: 1280, height: 800 })
  await page.reload()
  await page.getByRole('heading', { name: '动态上下文提醒' }).waitFor()
  assert.ok(await root.evaluate(el => el.scrollWidth <= el.clientWidth + 1), 'no horizontal overflow at 1280 dark')
  await page.screenshot({ path: path.join(output, 'debug-1280-dark.png'), fullPage: true })

  await page.setViewportSize({ width: 390, height: 844 })
  await page.getByRole('combobox', { name: '上下文分段' }).waitFor()
  assert.ok(await root.evaluate(el => el.scrollWidth <= el.clientWidth + 1), 'no horizontal overflow at 390 dark')
  await page.screenshot({ path: path.join(output, 'debug-390-dark.png'), fullPage: true })

  assert.deepEqual(errors, [])
  console.log('ContextDebug assembly check passed (1440 light, 1280 dark, 390 narrow, full + empty sessions).')
} finally {
  await browser?.close()
}
