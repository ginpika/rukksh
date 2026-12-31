import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const dist = path.resolve(process.env.RUKKSH_FRONTEND_DIST || path.join(frontend, 'dist'))
const output = path.resolve(frontend, '../backend/target/dashboard-window-browser-check')
await fs.mkdir(output, { recursive: true })
const require = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))
const { chromium } = require('playwright')

const browser = await chromium.launch({ channel: 'chrome', headless: true })
const errors = []
let working = ['analyst']

const peers = [
  { id: 'builtin', sort: 0, name: '核心助手', builtin: true, terminals: [], modelId: 'm1', avatar: null, note: '主助手', role: '主控', roleColor: '#1f883d', executionKind: 'CHAT' },
  { id: 'analyst', sort: 1, name: '研究员', builtin: false, terminals: [], modelId: 'm1', avatar: null, note: '负责调研', role: '研究', roleColor: '#0969da', executionKind: 'CHAT' },
]
const settingsPayload = {
  models: [{ id: 'm1', name: 'GPT-5', baseUrl: 'https://api.example.invalid/v1', apiKey: 'sk-test-1234', model: 'gpt-5', builtin: false }],
  defaultModelId: 'm1',
  embedding: { mode: 'llm', llmModelId: 'm1', model: 'text-embedding-3-small' },
  rerank: { mode: 'off', llmModelId: 'm1', model: '' },
}

async function renderMockPageJpeg(title, subtitle, accent, ctaLabel, width = 1280, height = 800) {
  const ctx = await browser.newContext({ viewport: { width, height } })
  const p = await ctx.newPage()
  const compact = width < 640
  await p.setContent(`
    <!doctype html><html lang="zh"><body style="margin:0;min-height:100vh;font-family:-apple-system,BlinkMacSystemFont,sans-serif;background:#f8fafc;color:#0f172a;">
      <header style="display:flex;align-items:center;justify-content:space-between;padding:${compact ? '16px 18px' : '22px 44px'};background:#fff;border-bottom:1px solid #e2e8f0;">
        <div style="font-size:${compact ? '16px' : '19px'};font-weight:700;color:${accent};">${title}</div>
        <nav style="display:flex;gap:${compact ? '14px' : '24px'};color:#475569;font-size:${compact ? '13px' : '14px'};"><span>文档</span><span>架构</span><span>发布说明</span></nav>
      </header>
      <main style="max-width:920px;margin:${compact ? '24px auto' : '44px auto'};padding:0 ${compact ? '18px' : '32px'};">
        <span style="display:inline-block;padding:5px 12px;border-radius:999px;background:${accent}18;color:${accent};font-size:12px;font-weight:600;">Live Playwright Viewport · ${width}×${height}</span>
        <h1 style="font-size:${compact ? '28px' : '40px'};line-height:1.18;margin:14px 0 12px;">${title}</h1>
        <p style="font-size:${compact ? '15px' : '18px'};line-height:1.6;color:#475569;max-width:680px;">${subtitle}</p>
        <div style="margin-top:24px;display:flex;flex-wrap:wrap;gap:12px;">
          <button style="padding:12px 24px;border:0;border-radius:10px;background:${accent};color:#fff;font-size:15px;font-weight:600;">${ctaLabel}</button>
          <button style="padding:12px 20px;border:1px solid #cbd5e1;border-radius:10px;background:#fff;color:#0f172a;font-size:15px;">阅读摘要</button>
        </div>
        <div style="margin-top:34px;display:grid;grid-template-columns:${compact ? '1fr' : 'repeat(3,1fr)'};gap:16px;">
          <div style="background:#fff;border:1px solid #e2e8f0;border-radius:14px;padding:18px;"><h3 style="margin:0 0 6px;font-size:16px;">实时画面共享</h3><p style="margin:0;color:#64748b;font-size:13.5px;line-height:1.5;">用户与 Agent 在同一 Playwright 会话中实时协作。</p></div>
          <div style="background:#fff;border:1px solid #e2e8f0;border-radius:14px;padding:18px;"><h3 style="margin:0 0 6px;font-size:16px;">双向动作可视</h3><p style="margin:0;color:#64748b;font-size:13.5px;line-height:1.5;">点击、滚动、输入与页面跳转实时推送到内置标签页。</p></div>
          <div style="background:#fff;border:1px solid #e2e8f0;border-radius:14px;padding:18px;"><h3 style="margin:0 0 6px;font-size:16px;">安全只读隔离</h3><p style="margin:0;color:#64748b;font-size:13.5px;line-height:1.5;">默认只允许公开 GET 浏览，隐私切换即时生效。</p></div>
        </div>
      </main>
    </body></html>
  `)
  const buf = await p.screenshot({ type: 'jpeg', quality: 78 })
  await ctx.close()
  return buf.toString('base64')
}

const mockJpegCache = new Map()
async function cachedMockJpeg(kind, width, height) {
  const key = `${kind}:${width}x${height}`
  if (mockJpegCache.has(key)) return mockJpegCache.get(key)
  const jpeg = kind === 'agent'
    ? await renderMockPageJpeg(
        'Rukksh Architecture Guide',
        'Agent 正在自动检索并定位关键段落，用户可以实时观看操作光标并随时接管。',
        '#0d9488',
        '查看架构文档',
        width,
        height,
      )
    : await renderMockPageJpeg(
        'Example Docs · AI 随行网页',
        '用户直接点击 + 号在内置窗口中打开此页面，并开启 AI 随行让 Agent 随时阅读与操作。',
        '#2563eb',
        '查看核心章节',
        width,
        height,
      )
  mockJpegCache.set(key, jpeg)
  return jpeg
}

try {
  const agentPageJpeg = await cachedMockJpeg('agent', 1280, 800)

  const project = { id: 'proj1', name: 'Rukksh 重构', status: 'active', kind: 'software', note: '', createdAt: Date.now(), updatedAt: Date.now() }
  const todo = { id: 't1', title: '确认内部窗口导航', note: '', projectId: project.id, projectName: project.name,
    projectStatus: 'active', state: 'idea', plannedOn: null, dueAt: null, version: 0, spentMillis: 0 }
  const liveStore = new Map()
  const recorded = {
    opens: [],
    interacts: [],
    sharings: [],
    viewports: [],
  }
  let sseDeliverMode = 'idle'

  const context = await browser.newContext({ viewport: { width: 1440, height: 920 } })
  await context.addInitScript(() => {
    localStorage.setItem('rukksh.appearance', 'light')
  })
  const page = await context.newPage()
  page.setDefaultTimeout(10000)
  page.on('pageerror', error => errors.push(error.message))

  await context.route('**/*', async route => {
    const req = route.request(), url = new URL(req.url()), p = url.pathname
    if (url.origin !== 'http://dashboard-window.test') return route.abort()
    if (!p.startsWith('/api/')) {
      // Simulate a host which rewrites unknown paths to the SPA document.
      const file = path.resolve(dist, p === '/' || p === '/dashboard' ? 'index.html' : '.' + p)
      if (!file.startsWith(dist + path.sep)) return route.abort()
      try { return await route.fulfill({ path: file }) } catch { return route.fulfill({ status: 404, body: '' }) }
    }
    const json = data => route.fulfill({ json: data })
    if (p === '/api/auth/me') return json({ id: 'fixture', username: 'fixture', nickname: '测试用户', role: 'admin' })
    if (p === '/api/health') return json({ status: 'ok' })
    if (p === '/api/events/stream' || p === '/api/system/stream') return route.fulfill({ contentType: 'text/event-stream', body: '' })

    // Live Playwright co-browsing APIs
    if (p === '/api/web/browser/live') return json(Array.from(liveStore.values()))
    if (p === '/api/web/browser/stream') {
      if (sseDeliverMode === 'agent-live') {
        sseDeliverMode = 'done'
        const openEv = {
          seq: 11, kind: 'opened', browserId: 'agent-tab-9', chatSessionId: 's1',
          ownerKind: 'agent', actor: 'agent', agentId: 'builtin', action: 'open',
          detail: '打开 https://docs.rukksh.test/arch', x: null, y: null,
          url: 'https://docs.rukksh.test/arch', title: 'Rukksh Architecture Guide',
          shared: false, blocked: false, screenshot: agentPageJpeg, at: Date.now(),
        }
        const clickEv = {
          seq: 12, kind: 'action', browserId: 'agent-tab-9', chatSessionId: 's1',
          ownerKind: 'agent', actor: 'agent', agentId: 'builtin', action: 'click',
          detail: '点击「查看架构文档」', x: 315, y: 378,
          url: 'https://docs.rukksh.test/arch', title: 'Rukksh Architecture Guide',
          shared: false, blocked: false, screenshot: agentPageJpeg, at: Date.now() + 50,
        }
        liveStore.set('agent-tab-9', {
          browserId: 'agent-tab-9', chatSessionId: 's1', ownerKind: 'agent', agentId: 'builtin',
          shared: false, url: clickEv.url, title: clickEv.title, elements: [], blocked: false,
          screenshot: agentPageJpeg, lastAction: 'click', lastDetail: clickEv.detail,
          lastActor: 'agent', lastX: clickEv.x, lastY: clickEv.y, updatedAt: clickEv.at,
        })
        const metadata = { ...clickEv, seq: 13, kind: 'metadata', action: 'metadata', actor: 'system',
          detail: '', url: 'https://docs.rukksh.test/watch?v=public', at: clickEv.at + 1000, screenshot: null }
        const sseBody = `id: 11\nevent: browser\ndata: ${JSON.stringify(openEv)}\n\n`
          + `id: 12\nevent: browser\ndata: ${JSON.stringify(clickEv)}\n\n`
          + `id: 13\nevent: browser\ndata: ${JSON.stringify(metadata)}\n\n`
        return route.fulfill({ contentType: 'text/event-stream', body: sseBody })
      }
      return route.fulfill({ contentType: 'text/event-stream', body: ': keepalive\n\n' })
    }
    if (p === '/api/web/browser/open' && req.method() === 'POST') {
      const body = JSON.parse(req.postData() || '{}')
      recorded.opens.push(body)
      const id = body.browserId || 'user-tab-1'
      const viewportWidth = body.viewportWidth || 1280
      const viewportHeight = body.viewportHeight || 800
      const screenshot = await cachedMockJpeg('user', viewportWidth, viewportHeight)
      const view = {
        browserId: id, chatSessionId: body.chatSessionId ?? 's1', ownerKind: 'user', agentId: null,
        shared: body.shared ?? true, url: body.url, title: 'Example Docs', elements: [],
        blocked: false, screenshot, lastAction: 'open',
        lastDetail: `打开 ${body.url}`, lastActor: 'user', lastX: null, lastY: null, updatedAt: Date.now(),
        viewportWidth, viewportHeight,
      }
      liveStore.set(id, view)
      return json(view)
    }
    const viewportMatch = /^\/api\/web\/browser\/([^/]+)\/viewport$/.exec(p)
    if (viewportMatch && req.method() === 'PATCH') {
      const id = decodeURIComponent(viewportMatch[1])
      const body = JSON.parse(req.postData() || '{}')
      const width = Math.max(320, Math.min(2560, Math.round(body.width || 1280)))
      const height = Math.max(240, Math.min(1600, Math.round(body.height || 800)))
      recorded.viewports.push({ id, width, height, streaming: url.searchParams.get('streaming') === 'true' })
      const existing = liveStore.get(id)
      if (!existing) return route.fulfill({ status: 400, json: { error: '会话不存在' } })
      if (!browser.isConnected()) return route.abort()
      const screenshot = await cachedMockJpeg(existing.ownerKind === 'agent' ? 'agent' : 'user', width, height)
      const next = {
        ...existing,
        screenshot,
        viewportWidth: width,
        viewportHeight: height,
      }
      liveStore.set(id, next)
      return json(next)
    }
    const interactMatch = /^\/api\/web\/browser\/([^/]+)\/interact$/.exec(p)
    if (interactMatch && req.method() === 'POST') {
      const id = decodeURIComponent(interactMatch[1])
      const cmd = JSON.parse(req.postData() || '{}')
      recorded.interacts.push({ id, ...cmd, streaming: url.searchParams.get('streaming') === 'true' })
      if (cmd.action === 'move') return json(null)
      if (cmd.action === 'close') {
        liveStore.delete(id)
        return json(null)
      }
      const existing = liveStore.get(id)
      const next = {
        ...existing,
        lastAction: cmd.action,
        lastDetail: cmd.action === 'click' ? '点击页面位置' : cmd.action,
        lastActor: 'user',
        lastX: cmd.x ?? null,
        lastY: cmd.y ?? null,
        updatedAt: Date.now(),
      }
      liveStore.set(id, next)
      return json(next)
    }
    const sharingMatch = /^\/api\/web\/browser\/([^/]+)\/sharing$/.exec(p)
    if (sharingMatch && req.method() === 'PATCH') {
      const id = decodeURIComponent(sharingMatch[1])
      const body = JSON.parse(req.postData() || '{}')
      recorded.sharings.push({ id, ...body })
      const existing = liveStore.get(id)
      const next = {
        ...existing,
        shared: Boolean(body.shared),
        lastAction: 'sharing',
        lastDetail: body.shared ? '已开启 AI 随行协作' : '已切换为仅自己可见',
        lastActor: 'user',
        updatedAt: Date.now(),
      }
      liveStore.set(id, next)
      return json(next)
    }
    if (p === '/api/chat/stream' && req.method() === 'POST') {
      const body = JSON.parse(req.postData() || '{}')
      recorded.chatPrompts.push(body)
      const sse = [
        `event: meta\ndata: ${JSON.stringify({ sessionId: body.sessionId || 's1', messageId: 99 })}\n\n`,
        `event: delta\ndata: ${JSON.stringify({ content: '我已阅读当前随行网页「Example Docs」：页面展示了实时画面共享、双向动作可视与安全只读隔离三大特性。' })}\n\n`,
        `event: done\ndata: ${JSON.stringify({ sessionId: body.sessionId || 's1', message: '我已阅读当前随行网页「Example Docs」：页面展示了实时画面共享、双向动作可视与安全只读隔离三大特性。' })}\n\n`,
      ].join('')
      return route.fulfill({ contentType: 'text/event-stream', body: sse })
    }

    if (p === '/api/settings') return json(settingsPayload)
    if (p === '/api/settings/deployment') return json([])
    if (p === '/api/settings/tts') return json({ endpoints: [], profiles: [], defaultProfileId: null })
    if (p === '/api/agents/peers') return json(peers)
    if (p === '/api/agents/working') return json(working)
    if (p === '/api/agents/workflow') errors.push('retired workflow request')
    if (p === '/api/sessions') return json([{ id: 's1', title: '首页活跃对话', generating: false, updatedAt: new Date().toISOString() }])
    if (p === '/api/sessions/previews') return json({ s1: '我们在首页保留这个对话状态' })
    if (p === '/api/sessions/s1/messages') return json([
      { id: 1, role: 'user', content: '你好，准备测试内部窗口' },
      { id: 2, role: 'assistant', content: '首页主界面将持续留在 Dashboard 窗口下方。' },
    ])
    if (p.endsWith('/live')) return json({ running: false, content: '', trace: [] })
    if (p === '/api/groups') return json([])
    if (p === '/api/projects') return json([project])
    if (p === '/api/todos/overview') return json({
      today: '2026-12-14', zone: 'Asia/Shanghai', now: Date.now(), items: [todo], projects: [project],
      todayFocus: [], active: null, dayNote: { day: '2026-12-14', body: '', version: -1 },
    })
    if (p === '/api/todos/t1') return json({ item: todo, focus: [], events: [] })
    if (p === '/api/search') return json({ query: 'notes', graph: { nodes: [], edges: [] }, hits: [
      { kind: 'doc', title: '架构笔记', source: 'doc', sourceRef: 'doc:1', url: 'arch-notes', matched: [] },
    ] })
    if (p === '/api/articles') return json({
      total: 3,
      items: [
        { url: 'arch-notes', title: '架构笔记', summary: '内部窗口设计说明', createdAt: Date.parse('2026-12-20T08:00:00Z'), updatedAt: Date.now() },
        { url: 'context-engine', title: '上下文引擎与窗口准入笔记', summary: '微压缩与缓存锚点记录', createdAt: Date.parse('2026-12-18T10:30:00Z'), updatedAt: Date.now() },
        { url: 'memory-tiers', title: '三类记忆分层设计', summary: '短期、会话与长期沉淀策略', createdAt: Date.parse('2026-12-16T14:20:00Z'), updatedAt: Date.now() },
      ],
    })
    if (p === '/api/web/snapshots') return json([
      {
        id: 'snap-1', docId: 101, url: 'https://docs.example.com/architecture', title: 'Web Co-Browsing Architecture',
        author: '', publishedAt: '', capturedAt: Date.parse('2026-12-19T12:00:00Z'), savedAt: Date.parse('2026-12-19T12:00:00Z'),
        contentHash: 'h1', summary: '', rationale: '', claims: [], model: '', warnings: [], indexStatus: 'ready', enabled: true, sourceHtml: '', html: '',
      },
      {
        id: 'snap-2', docId: 102, url: 'https://sqlite.org/fts5.html', title: 'SQLite FTS5 Full-Text Search',
        author: '', publishedAt: '', capturedAt: Date.parse('2026-12-15T09:00:00Z'), savedAt: Date.parse('2026-12-15T09:00:00Z'),
        contentHash: 'h2', summary: '', rationale: '', claims: [], model: '', warnings: [], indexStatus: 'ready', enabled: true, sourceHtml: '', html: '',
      },
    ])
    if (p === '/api/articles/arch-notes') return json({ url: 'arch-notes', title: '架构笔记', summary: '内部窗口设计说明', markdown: '# 架构笔记\n\n标签页管理测试内容。', updatedAt: Date.now() })
    if (p.endsWith('/prompts')) return json({ categories: [] })
    if (p.endsWith('/tts')) return json({ profileId: null })
    if (p.endsWith('/heartbeat')) return json({ enabled: false, tickMs: 60000, content: '', modelId: null })
    if (p.endsWith('/pulse')) return json({ heartbeats: [], recentRuns: [] })
    if (p.endsWith('/resources')) return json({ planUsage: [] })
    if (p.endsWith('/plans')) return json([])
    if (p.endsWith('/rag-recalls')) return json([])
    if (p.endsWith('/anchor')) return json({ anchor: null, graph: { nodes: [], edges: [] } })
    if (p.startsWith('/api/memory/autonomy/')) return json({ policy: { mode: 'review', dailyLimit: 12, dailyTokens: 100000, dailyCost: 5 }, lessons: [], beats: [], excluded: [], available: true, uncertain: [] })
    if (p === '/api/coding/capabilities') return json({ enabled: true, maxRunMinutes: 30, agent: peers[0] })
    if (p === '/api/coding/projects') return json([])
    if (p === '/api/coding/workspaces') return json([])
    if (p === '/api/coding/runs') return json([])
    if (p === '/api/coding/sessions') return json([])
    if (p === '/api/terminal') return json({ targets: [] })
    return json([])
  })

  // 1. Land on home page and write an unsent draft in the composer.
  const homeUrl = 'http://dashboard-window.test/?entry=chat#/?keep=1'
  await page.goto(homeUrl)
  const homeMain = page.locator('main.sl-chat__main')
  await homeMain.waitFor()
  const composer = homeMain.locator('.sl-chat__composer textarea')
  await composer.fill('切出 Dashboard 后仍须保留首页草稿')

  const homeTitle = await page.title()
  assert.ok(homeTitle.length > 0, 'home page must have a document title')
  await page.evaluate(() => {
    window.__titleChanges = []
    const titleEl = document.querySelector('title')
    if (titleEl) {
      new MutationObserver(() => window.__titleChanges.push(document.title)).observe(titleEl, {
        childList: true, characterData: true, subtree: true,
      })
    }
  })

  const historyLength = await page.evaluate(() => history.length)
  const navigations = []
  page.on('framenavigated', frame => {
    if (frame === page.mainFrame()) navigations.push(frame.url())
  })
  const checkHomeUrl = async () => {
    assert.equal(page.url(), homeUrl)
    assert.equal(await page.evaluate(() => history.length), historyLength)
    assert.deepEqual(navigations, [], 'Dashboard should never navigate the host, even temporarily')
    assert.equal(await page.title(), homeTitle, 'Dashboard must not change document.title')
    assert.deepEqual(await page.evaluate(() => window.__titleChanges), [], 'Dashboard should never mutate document.title, even temporarily')
  }

  // 2. Click Dashboard in sidebar -> opens internal window directly above live AgentHome.
  await page.locator('.sl-agents__dashboard').click()
  const win = page.getByRole('region', { name: 'Dashboard', exact: true })
  await win.waitFor()
  assert.equal(await page.locator('.rukksh-app-host__home').getAttribute('aria-hidden'), 'true')
  assert.equal(await page.locator('.rukksh-app-host__home .sl-chat__composer textarea').inputValue(), '切出 Dashboard 后仍须保留首页草稿')
  await win.getByRole('heading', { name: 'Dashboard', exact: true }).waitFor()
  assert.equal(await win.getByRole('link', { name: '经济', exact: true }).count(), 0)
  assert.equal(await win.getByRole('link', { name: '群聊', exact: true }).count(), 0)
  assert.equal(await win.getByRole('link', { name: '系统', exact: true }).count(), 0)

  // Verify default floating window geometry (~75% width x ~80% height, centered, dark translucent backdrop).
  await win.evaluate(el => Promise.all(el.getAnimations().map(a => a.finished)))
  const box = await win.boundingBox()
  assert.ok(box, 'internal window must have visible bounds')
  assert.ok(Math.abs(box.width - 1440 * 0.75) <= 4, `expected ~75% width, got ${box.width}`)
  assert.ok(Math.abs(box.height - 920 * 0.8) <= 4, `expected ~80% height, got ${box.height}`)
  assert.ok(Math.abs((box.x + box.width / 2) - 720) <= 2, 'window must be horizontally centered')
  assert.ok(Math.abs((box.y + box.height / 2) - 460) <= 2, 'window must be vertically centered')
  const backdropBg = await page.locator('[data-internal-window-backdrop]').evaluate(el => getComputedStyle(el).backgroundColor)
  assert.match(backdropBg, /^rgba\(0,\s*0,\s*0,\s*0\./, `expected dark translucent backdrop, got ${backdropBg}`)
  await page.screenshot({ path: path.join(output, '01-dashboard-overview-light.png'), animations: 'disabled' })
  const launcher = win.getByRole('navigation', { name: '工具入口' })
  const labels = ['智能体', '记忆', '知识库', '项目与待办', 'IDE', '工作空间', '用量与统计', '系统设置', '调试']
  assert.deepEqual(await launcher.getByRole('link').allTextContents(), labels)
  assert.equal(await launcher.locator('a svg').count(), labels.length)
  const checkGrid = async count => {
    const layout = await launcher.locator('ul').evaluate(el => ({
      columns: getComputedStyle(el).gridTemplateColumns.split(' ').length,
      overflow: el.scrollWidth - el.clientWidth,
    }))
    assert.equal(layout.columns, count)
    assert.ok(layout.overflow <= 1)
  }
  await checkGrid(5)

  // 3. Click "+" directly opens built-in Playwright webpage start tab!
  const tabRegion = win.getByRole('region', { name: 'Dashboard 标签页' })
  const dashboardHome = tabRegion.getByRole('button', { name: 'Dashboard 主页', exact: true })
  assert.equal(await dashboardHome.getAttribute('aria-current'), 'page')
  assert.equal(await dashboardHome.textContent(), '')
  assert.equal(await dashboardHome.locator('svg').count(), 1)
  assert.equal(await tabRegion.locator('.dash-tab').count(), 0)
  await tabRegion.getByRole('button', { name: '打开新网页标签' }).click()
  const startUrlInput = win.getByRole('textbox', { name: '输入网页地址' })
  await startUrlInput.waitFor()
  assert.equal(await dashboardHome.getAttribute('aria-current'), null)
  const newTabText = await win.locator('.cb-start').innerText()
  assert.doesNotMatch(
    newTabText,
    /Playwright 实时互联|在内置浏览器中与 AI 一起浏览|在这里打开的网页默认开启|常用站点|Dashboard 模块|中文维基百科|Agent 可阅读与协助操作/,
    'minimalist new tab page should omit promotional badge, hero copy, card subtitles, and redundant module chips',
  )
  assert.deepEqual(
    await win.locator('.cb-start__sites .cb-site-link').allInnerTexts(),
    ['Wikipedia', 'GitHub', 'MDN', 'Hacker News'],
  )
  const draftShare = win.locator('.cb-share-chip')
  assert.equal(await draftShare.getAttribute('aria-pressed'), 'true')
  await draftShare.click()
  assert.equal(await draftShare.getAttribute('aria-pressed'), 'false')
  await draftShare.click()
  assert.equal(await draftShare.getAttribute('aria-pressed'), 'true')
  await page.screenshot({ path: path.join(output, '02-browser-new-tab-light.png'), animations: 'disabled' })
  await page.evaluate(() => { document.documentElement.dataset.scheme = 'dark' })
  await page.screenshot({ path: path.join(output, '02-browser-new-tab-dark.png'), animations: 'disabled' })
  await page.setViewportSize({ width: 390, height: 844 })
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1), true)
  await page.screenshot({ path: path.join(output, '02-browser-new-tab-390-dark.png'), animations: 'disabled' })
  await page.setViewportSize({ width: 1440, height: 920 })
  await page.evaluate(() => { document.documentElement.dataset.scheme = 'light' })

  // 4. Enter URL -> opens live Playwright webpage and replaces draft tab in-place.
  await startUrlInput.fill('example.com/docs')
  await win.getByRole('button', { name: '打开网页' }).click()
  await tabRegion.getByRole('button', { name: 'Example Docs', exact: true }).waitFor()
  assert.equal(recorded.opens.length, 1)
  assert.equal(recorded.opens[0].url, 'https://example.com/docs')
  assert.equal(recorded.opens[0].shared, true)
  const externalLink = win.getByRole('link', { name: '在外部浏览器打开' })
  assert.equal(await externalLink.getAttribute('href'), recorded.opens[0].url)
  assert.equal(await externalLink.getAttribute('target'), '_blank')
  assert.match(await externalLink.getAttribute('rel'), /noreferrer/)

  // Verify bottom copilot dock is removed and webpage renders full-bleed with no inner container.
  assert.equal(await win.locator('.cb-dock, .cb-stage-wrap, .cb-viewport').count(), 0)
  assert.equal(await win.getByRole('button', { name: '总结当前页面' }).count(), 0)
  assert.equal(await win.getByRole('textbox', { name: '让 AI 随行阅读或操作当前网页' }).count(), 0)

  // Click live viewport image -> forwards mapped Playwright coordinates and spans full pane below toolbar.
  const liveImg = win.locator('.cb-viewport__img')
  await liveImg.waitFor()
  const fullBleed = await win.locator('.cb-pane').evaluate(pane => {
    const toolbar = pane.querySelector('.cb-toolbar')?.getBoundingClientRect()
    const stageEl = pane.querySelector('.cb-stage')
    const stage = stageEl?.getBoundingClientRect()
    const img = pane.querySelector('.cb-viewport__img')?.getBoundingClientRect()
    const pr = pane.getBoundingClientRect()
    const stageStyle = stageEl ? getComputedStyle(stageEl) : null
    return {
      pane: { left: pr.left, right: pr.right, bottom: pr.bottom },
      toolbarBottom: toolbar?.bottom ?? 0,
      stage: stage ? { left: stage.left, top: stage.top, right: stage.right, bottom: stage.bottom, width: stage.width, height: stage.height } : null,
      img: img ? { left: img.left, top: img.top, right: img.right, bottom: img.bottom, width: img.width, height: img.height } : null,
      stagePadding: stageStyle ? stageStyle.padding : null,
    }
  })
  assert.ok(fullBleed.stage && fullBleed.img, 'stage and webpage image must be present')
  assert.equal(fullBleed.stagePadding, '0px', 'stage must have zero padding so webpage renders edge-to-edge')
  assert.ok(Math.abs(fullBleed.stage.left - fullBleed.pane.left) <= 1, 'stage left must align flush with pane')
  assert.ok(Math.abs(fullBleed.stage.right - fullBleed.pane.right) <= 1, 'stage right must align flush with pane')
  assert.ok(Math.abs(fullBleed.stage.top - fullBleed.toolbarBottom) <= 1, 'stage top must sit directly below toolbar')
  assert.ok(Math.abs(fullBleed.stage.bottom - fullBleed.pane.bottom) <= 1, 'stage bottom must reach pane bottom')
  assert.ok(Math.abs(fullBleed.img.left - fullBleed.stage.left) <= 1 && Math.abs(fullBleed.img.right - fullBleed.stage.right) <= 1, 'webpage image must span full stage width')
  assert.ok(Math.abs(fullBleed.img.top - fullBleed.stage.top) <= 1 && Math.abs(fullBleed.img.bottom - fullBleed.stage.bottom) <= 1, 'webpage image must span full stage height')

  const imgBox = await liveImg.boundingBox()
  assert.ok(imgBox && imgBox.width > 300, 'live browser viewport image must render')
  await liveImg.click({ position: { x: Math.round(imgBox.width * 0.4), y: Math.round(imgBox.height * 0.5) } })
  assert.equal(recorded.interacts.length, 1)
  assert.equal(recorded.interacts[0].action, 'click')
  assert.equal(recorded.interacts[0].streaming, false)
  const expectedClickX = Math.round((recorded.opens[0].viewportWidth || 1280) * 0.4)
  assert.ok(Math.abs(recorded.interacts[0].x - expectedClickX) <= 12, `expected click x near ${expectedClickX}, got ${recorded.interacts[0].x}`)

  async function checkFloatingError(name) {
    await liveImg.evaluate(img => img.decode())
    const geometry = () => win.locator('.cb-toolbar, .cb-stage, .cb-viewport__img')
      .evaluateAll(nodes => nodes.map(node => node.getBoundingClientRect().toJSON()))
    const before = await geometry()
    await page.route('**/user-tab-1/interact*', route => route.fulfill({
      status: 502, json: { error: '浏览器未能完成操作，请刷新网页后重试' },
    }), { times: 1 })
    await win.getByRole('button', { name: '刷新网页', exact: true }).click()
    const toast = page.locator('.toast-stack [role="alert"]').filter({ hasText: '浏览器未能完成操作' })
    await toast.waitFor()
    await toast.evaluate(node => Promise.all(node.getAnimations().map(animation => animation.finished)))
    assert.deepEqual(await geometry(), before, 'browser error must not resize or displace the viewport')
    const box = await toast.boundingBox()
    assert.ok(box && box.x >= 0 && box.x + box.width <= page.viewportSize().width)
    await page.screenshot({ path: path.join(output, name), animations: 'disabled' })
    await toast.getByRole('button', { name: '关闭通知' }).click()
    await toast.waitFor({ state: 'detached' })
    assert.deepEqual(await geometry(), before)
  }
  await checkFloatingError('browser-error-light.png')

  // Toggle AI co-browsing sharing off and back on.
  const shareToggle = win.getByRole('button', { name: 'AI 随行', exact: true })
  await shareToggle.click()
  await win.getByRole('button', { name: '仅自己可见', exact: true }).waitFor()
  assert.equal(recorded.sharings.at(-1)?.shared, false)
  await win.getByRole('button', { name: '仅自己可见', exact: true }).click()
  await win.getByRole('button', { name: 'AI 随行', exact: true }).waitFor()
  assert.equal(recorded.sharings.at(-1)?.shared, true)
  await page.screenshot({ path: path.join(output, '03-browser-user-copilot-light.png'), animations: 'disabled' })

  // Maximize Dashboard window while viewing webpage -> viewport must resize to full 1440px width and restore cleanly.
  const maxSync = page.waitForResponse(res => res.url().includes('/user-tab-1/viewport') && res.status() === 200)
  await win.getByRole('button', { name: '最大化窗口' }).click()
  await maxSync
  await liveImg.evaluate(img => img.decode())
  const maxBounds = await win.locator('.cb-pane').evaluate(pane => {
    const stage = pane.querySelector('.cb-stage')?.getBoundingClientRect()
    const img = pane.querySelector('.cb-viewport__img')
    const imgRect = img?.getBoundingClientRect()
    return {
      stageWidth: stage?.width ?? 0,
      imgWidth: imgRect?.width ?? 0,
      naturalWidth: img instanceof HTMLImageElement ? img.naturalWidth : 0,
      naturalHeight: img instanceof HTMLImageElement ? img.naturalHeight : 0,
    }
  })
  assert.ok(maxBounds.stageWidth >= 1435, `maximized stage must span full viewport width, got ${maxBounds.stageWidth}`)
  assert.ok(maxBounds.imgWidth >= 1435, `maximized webpage img must span full width, got ${maxBounds.imgWidth}`)
  assert.ok(maxBounds.naturalWidth >= 1435, `maximized Playwright screenshot must re-render at full width, got ${maxBounds.naturalWidth}`)
  await page.screenshot({ path: path.join(output, '03b-browser-maximized-light.png'), animations: 'disabled' })
  const restoreSync = page.waitForResponse(res => res.url().includes('/user-tab-1/viewport') && res.status() === 200)
  await win.getByRole('button', { name: '还原窗口大小' }).click()
  await restoreSync
  await liveImg.evaluate(img => img.decode())
  const restoredWidth = await liveImg.evaluate(img => img instanceof HTMLImageElement ? img.naturalWidth : 0)
  assert.ok(restoredWidth < 900, `restored Playwright screenshot must shrink back to normal window width, got ${restoredWidth}`)

  // 5. Also verify multi-tab Dashboard modules open from the overview launcher; the tab strip has no ellipsis menu.
  assert.equal(await tabRegion.getByRole('button', { name: '更多标签页操作' }).count(), 0)
  const openQuickTool = async label => {
    await dashboardHome.click()
    await win.getByRole('navigation', { name: '工具入口' }).getByRole('link', { name: label, exact: true }).click()
  }
  await openQuickTool('系统设置')
  await win.getByRole('tabpanel', { name: '大模型' }).waitFor()
  await openQuickTool('IDE')
  await win.locator('[data-page="coding"]').waitFor()
  const tabGeometry = () => tabRegion.locator('.dash-tab, .dash-tab__select > svg, .dash-tab__title, .dash-tab__close, .dash-tabs__action')
    .evaluateAll(nodes => nodes.map(node => {
      const { x, y, width, height } = node.getBoundingClientRect()
      return [x, y, width, height]
    }))
  const initialTabs = await tabGeometry()
  const docsTab = tabRegion.getByRole('button', { name: 'Example Docs', exact: true })
  const settingsTab = tabRegion.getByRole('button', { name: '系统设置', exact: true })
  // Reopen with a mixed stream. Split both audio and image packets across HTTP chunks.
  await page.evaluate(jpeg => {
    const original = window.fetch
    const start = AudioBufferSourceNode.prototype.start
    window.audioSamples = []
    AudioBufferSourceNode.prototype.start = function (...args) {
      window.audioOutput = this.context
      window.audioSamples.push([this.buffer.sampleRate, this.buffer.getChannelData(0)[0], this.buffer.getChannelData(1)[0]])
      return start.apply(this, args)
    }
    window.fetch = (input, init) => {
      if (!String(input).endsWith('/user-tab-1/frames?audio=true')) return original(input, init)
      window.fetch = original
      const frame = Uint8Array.from(atob(jpeg), ch => ch.charCodeAt(0))
      const packet = new Uint8Array(8 + frame.length) // heartbeat then image
      new DataView(packet.buffer).setUint32(4, frame.length)
      packet.set(frame, 8)
      return Promise.resolve(new Response(new ReadableStream({
        start(controller) {
          window.sendAudio = () => {
            const pcm = new Uint8Array(12 + 480 * 4)
            const data = new DataView(pcm.buffer)
            data.setUint32(0, 0x80000000 | (pcm.length - 4))
            data.setUint32(4, 48000, true)
            data.setUint32(8, 2, true)
            data.setInt16(12, 16384, true)
            data.setInt16(14, -8192, true)
            controller.enqueue(pcm.slice(0, 2))
            controller.enqueue(pcm.slice(2, 13))
            controller.enqueue(pcm.slice(13))
          }
          controller.enqueue(packet.slice(0, 6))
          controller.enqueue(packet.slice(6, 15))
          controller.enqueue(packet.slice(15))
          init.signal.addEventListener('abort', () => {
            window.framesStopped = true
            controller.close()
          })
        },
      }), { headers: { 'content-type': 'application/octet-stream' } }))
    }
  }, agentPageJpeg)
  await docsTab.click()
  await liveImg.waitFor()
  await win.locator('.cb-viewport__frames').waitFor()
  const hover = page.waitForResponse(response => response.url().endsWith('/interact?streaming=true')
    && response.request().postDataJSON().action === 'move')
  await liveImg.hover()
  await hover
  await win.locator('.cb-stage').focus()
  const enter = page.waitForResponse(response => response.url().endsWith('/interact?streaming=true')
    && response.request().postDataJSON().action === 'press')
  await page.keyboard.type('abc')
  await page.keyboard.press('Enter')
  await enter
  await page.evaluate(() => window.sendAudio())
  await page.waitForFunction(() => window.audioSamples.length === 1)
  assert.deepEqual(await page.evaluate(() => window.audioSamples[0]), [48000, 0.5, -0.25])
  await win.getByRole('button', { name: '静音网页' }).click()
  await page.evaluate(() => window.sendAudio())
  await win.getByRole('button', { name: '开启网页声音' }).click()
  assert.equal(await page.evaluate(() => window.audioSamples.length), 1)
  await page.evaluate(() => window.sendAudio())
  await page.waitForFunction(() => window.audioSamples.length === 2)
  assert.equal(recorded.interacts.filter(i => i.action === 'type' && i.streaming).map(i => i.text).join(''), 'abc')
  assert.equal(recorded.interacts.at(-1).text, 'Enter')
  assert.deepEqual(await tabGeometry(), initialTabs, 'activating the first tab must not move the tab controls')
  await settingsTab.hover()
  assert.deepEqual(await tabGeometry(), initialTabs, 'hover must not change tab geometry')
  await tabRegion.screenshot({ path: path.join(output, 'tabs-hover.png'), animations: 'disabled' })
  await settingsTab.click()
  await win.getByRole('tabpanel', { name: '大模型' }).waitFor()
  assert.equal(await page.evaluate(() => window.framesStopped), true)
  await page.waitForFunction(() => window.audioOutput.state === 'closed')
  assert.deepEqual(await tabGeometry(), initialTabs, 'activating the hovered tab must preserve all positions')
  await tabRegion.getByRole('button', { name: 'IDE', exact: true }).click()
  await win.locator('[data-page="coding"]').waitFor()
  assert.deepEqual(await tabGeometry(), initialTabs)
  await checkHomeUrl()

  // 6. Close entire Dashboard window -> user browser session stays alive (NOT closed!), home draft intact.
  await win.getByRole('button', { name: '关闭 Dashboard 窗口' }).click()
  await win.waitFor({ state: 'detached' })
  await checkHomeUrl()
  assert.equal(await composer.inputValue(), '切出 Dashboard 后仍须保留首页草稿')
  assert.equal(recorded.interacts.some(i => i.action === 'close'), false)

  // 7. Trigger live Agent Playwright SSE activity -> floating pill appears over AgentHome!
  sseDeliverMode = 'agent-live'
  const livePill = page.getByRole('link', { name: '查看 AI 实时浏览器' })
  await livePill.waitFor({ timeout: 8000 })
  await page.screenshot({ path: path.join(output, '04-home-live-ai-pill.png'), animations: 'disabled' })

  // Click live pill -> opens Dashboard window straight onto the Agent's live tab with animated AI cursor!
  const agentViewportSync = page.waitForResponse(res => res.url().includes('/agent-tab-9/viewport') && res.status() === 200)
  await livePill.click()
  await win.waitFor()
  await agentViewportSync
  await win.locator('[data-ai-cursor="true"]').waitFor()
  await win.getByText('AI 动作：点击「查看架构文档」').waitFor()
  assert.equal(await externalLink.getAttribute('href'), 'https://docs.rukksh.test/watch?v=public')
  await page.screenshot({ path: path.join(output, '05-browser-agent-live-light.png'), animations: 'disabled' })

  // Switch to Dark mode and capture live Agent browser tab screenshot.
  assert.equal(await win.locator('.sl-appearance').count(), 0)
  await win.getByRole('button', { name: '关闭 Dashboard 窗口' }).click()
  await homeMain.getByRole('button', { name: /切换为深色/ }).click()
  await livePill.click()
  await win.locator('[data-ai-cursor="true"]').waitFor()
  await page.screenshot({ path: path.join(output, '06-browser-agent-live-dark.png'), animations: 'disabled' })

  // Close the Agent browser tab via tab "×" -> sends close command to Playwright!
  await tabRegion.getByRole('button', { name: '关闭 Rukksh Architecture Guide 标签页' }).click()
  assert.equal(recorded.interacts.some(i => i.id === 'agent-tab-9' && i.action === 'close'), true)

  // 8. Maximize/restore, desktop tab-bar dragging & mobile viewport check.
  const iwControls = win.locator('.iw-chrome__controls')
  assert.equal(await tabRegion.getAttribute('data-tauri-drag-region'), null)
  assert.equal(await iwControls.getAttribute('data-tauri-drag-region'), null)
  await page.evaluate(() => {
    window.__testDragCalls = []
    window.__prevTauriInternals = window.__TAURI_INTERNALS__
    window.__prevTauri = window.__TAURI__
    window.__TAURI_INTERNALS__ = {}
    window.__TAURI__ = {
      core: {
        invoke: async cmd => {
          if (cmd === 'plugin:window|start_dragging') window.__testDragCalls.push(cmd)
        },
      },
    }
  })
  try {
    const activeTabBtn = tabRegion.locator('.dash-tab__select[aria-current="page"]')
    const startTab = (await activeTabBtn.innerText()).trim()
    const inactiveTab = tabRegion.locator('.dash-tab__select:not([aria-current="page"])').first()
    const inactiveName = (await inactiveTab.innerText()).trim()
    const inactiveBox = await inactiveTab.boundingBox()
    assert.ok(inactiveBox)
    // Floating (non-maximized) Dashboard tab drag must not drag the outer OS window.
    await page.mouse.move(inactiveBox.x + inactiveBox.width / 2, inactiveBox.y + inactiveBox.height / 2)
    await page.mouse.down()
    await page.mouse.move(inactiveBox.x + inactiveBox.width / 2 + 16, inactiveBox.y + inactiveBox.height / 2 + 10, { steps: 4 })
    await page.mouse.up()
    assert.deepEqual(await page.evaluate(() => window.__testDragCalls), [])

    await win.getByRole('button', { name: '最大化窗口' }).click()
    assert.equal(await win.evaluate(el => el.classList.contains('is-maximized')), true)
    assert.equal(await tabRegion.getAttribute('data-tauri-drag-region'), 'deep')
    assert.equal(await iwControls.getAttribute('data-tauri-drag-region'), 'true')
    const buttonDragAttrs = await tabRegion.locator('button').evaluateAll(btns => btns.map(btn => btn.getAttribute('data-tauri-drag-region')))
    assert.ok(buttonDragAttrs.every(attr => attr === null), 'tab bar buttons must not carry data-tauri-drag-region')
    const blankDragOk = await tabRegion.evaluate(el => {
      const rect = el.getBoundingClientRect()
      const hit = document.elementFromPoint(rect.right - 20, rect.top + rect.height / 2)
      return hit === el && el.getAttribute('data-tauri-drag-region') === 'deep'
    })
    assert.equal(blankDragOk, true, 'blank tab-bar space must hit the deep drag region when maximized')

    // Re-activate the starting tab before verifying drag suppression on an inactive tab.
    await tabRegion.getByRole('button', { name: startTab, exact: true }).click()
    assert.deepEqual(await page.evaluate(() => window.__testDragCalls), [])
    const maxInactiveBox = await inactiveTab.boundingBox()
    assert.ok(maxInactiveBox)
    await page.mouse.move(maxInactiveBox.x + maxInactiveBox.width / 2, maxInactiveBox.y + maxInactiveBox.height / 2)
    await page.mouse.down()
    await page.mouse.move(maxInactiveBox.x + maxInactiveBox.width / 2 + 16, maxInactiveBox.y + maxInactiveBox.height / 2 + 10, { steps: 4 })
    await page.mouse.up()
    assert.deepEqual(await page.evaluate(() => window.__testDragCalls), ['plugin:window|start_dragging'])
    assert.equal((await activeTabBtn.innerText()).trim(), startTab,
      'dragging an inactive tab must drag the window without activating that tab')

    // Normal click immediately after a window drag must still switch tabs cleanly.
    await tabRegion.getByRole('button', { name: inactiveName, exact: true }).click()
    assert.equal((await activeTabBtn.innerText()).trim(), inactiveName)
    assert.equal(await page.evaluate(() => window.__testDragCalls.length), 1)
  } finally {
    await page.evaluate(() => {
      if (window.__prevTauriInternals === undefined) delete window.__TAURI_INTERNALS__
      else window.__TAURI_INTERNALS__ = window.__prevTauriInternals
      if (window.__prevTauri === undefined) delete window.__TAURI__
      else window.__TAURI__ = window.__prevTauri
      delete window.__prevTauriInternals
      delete window.__prevTauri
      delete window.__testDragCalls
    })
  }
  await win.getByRole('button', { name: '还原窗口大小' }).click()
  assert.equal(await win.evaluate(el => el.classList.contains('is-maximized')), false)
  assert.equal(await tabRegion.getAttribute('data-tauri-drag-region'), null)
  assert.equal(await iwControls.getAttribute('data-tauri-drag-region'), null)

  await page.setViewportSize({ width: 390, height: 844 })
  const mobileViewportSync = page.waitForResponse(res => res.url().includes('/user-tab-1/viewport') && res.status() === 200)
  await tabRegion.getByRole('button', { name: 'Example Docs', exact: true }).click()
  await mobileViewportSync
  assert.ok(recorded.viewports.some(v => v.id === 'user-tab-1' && v.width <= 392 && v.height >= 600), 'mobile viewport must sync to full narrow stage')
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1), true)
  await page.screenshot({ path: path.join(output, '07-browser-mobile-dark.png'), animations: 'disabled' })
  await checkFloatingError('browser-error-mobile-dark.png')
  const tabCount = await tabRegion.locator('.dash-tab').count()
  const mobileTabs = await tabGeometry()
  await dashboardHome.click()
  await launcher.waitFor()
  assert.equal(await dashboardHome.getAttribute('aria-current'), 'page')
  assert.equal(await tabRegion.locator('.dash-tab').count(), tabCount)
  assert.deepEqual(await tabGeometry(), mobileTabs, 'deactivating a mobile tab must preserve its geometry')

  await win.getByRole('button', { name: '关闭 Dashboard 窗口' }).click()
  await win.waitFor({ state: 'detached' })
  assert.equal(await composer.inputValue(), '切出 Dashboard 后仍须保留首页草稿')

  await page.setViewportSize({ width: 1516, height: 982 })
  await page.locator('.sl-agents__dashboard').click()
  await launcher.waitFor()
  await page.screenshot({ path: path.join(output, 'overview-dark.png'), animations: 'disabled' })
  for (const [width, count] of [[390, 3], [320, 2]]) {
    await page.setViewportSize({ width, height: 844 })
    await checkGrid(count)
    await page.screenshot({ path: path.join(output, `overview-${width}.png`), animations: 'disabled' })
  }
  await page.setViewportSize({ width: 1516, height: 982 })
  await launcher.getByRole('link', { name: '智能体' }).click()
  const grid = win.locator('.agent-roster__grid')
  await grid.getByRole('img', { name: '工作中' }).waitFor()
  await grid.getByRole('img', { name: '空闲中' }).waitFor()
  const rosterText = await grid.innerText()
  assert.doesNotMatch(rosterText, /模型\s*·|空闲中|工作中|内置|主控/, 'minimalist roster cards should omit model, status text, builtin badge, and role pills')
  assert.equal(await grid.locator('.agent-roster__meta, .agent-roster__badge, .agent-roster__role').count(), 0)
  assert.deepEqual(
    await grid.locator('.agent-roster__name').allInnerTexts(),
    ['核心助手', '研究员', '新建成员'],
  )
  const cardLayout = await grid.locator('.agent-roster__card').evaluateAll(cards => cards.map((card) => {
    const cr = card.getBoundingClientRect()
    const avatar = card.querySelector('.agent-roster__avatar, .agent-roster__new-icon')?.getBoundingClientRect()
    const name = card.querySelector('.agent-roster__name')?.getBoundingClientRect()
    return {
      hasAvatar: Boolean(avatar),
      hasName: Boolean(name),
      avatarCentered: avatar ? Math.abs((avatar.left + avatar.width / 2) - (cr.left + cr.width / 2)) <= 1.5 : false,
      nameCentered: name ? Math.abs((name.left + name.width / 2) - (cr.left + cr.width / 2)) <= 1.5 : false,
      nameBelowAvatar: Boolean(avatar && name && name.top >= avatar.bottom - 1),
    }
  }))
  assert.equal(cardLayout.length, 3)
  for (const item of cardLayout) {
    assert.deepEqual(item, { hasAvatar: true, hasName: true, avatarCentered: true, nameCentered: true, nameBelowAvatar: true })
  }
  const columns = () => grid.evaluate(el => getComputedStyle(el).gridTemplateColumns.split(' ').length)
  assert.equal(await columns(), 4)
  await page.screenshot({ path: path.join(output, '08-roster-1516.png'), animations: 'disabled' })
  working = []
  await grid.locator('li').filter({ hasText: '研究员' }).getByRole('img', { name: '空闲中' }).waitFor()
  await page.setViewportSize({ width: 390, height: 844 })
  assert.equal(await columns(), 2)
  assert.ok(await grid.evaluate(el => el.scrollWidth <= el.clientWidth + 1))
  await page.screenshot({ path: path.join(output, '08-roster-390-dark.png'), animations: 'disabled' })
  await page.setViewportSize({ width: 320, height: 844 })
  assert.equal(await columns(), 2)
  assert.ok(await grid.evaluate(el => el.scrollWidth <= el.clientWidth + 1))
  await page.setViewportSize({ width: 1440, height: 920 })
  await page.evaluate(() => { document.documentElement.dataset.scheme = 'light' })
  await page.screenshot({ path: path.join(output, '08-roster-1440-light.png'), animations: 'disabled' })
  await page.evaluate(() => { document.documentElement.dataset.scheme = 'dark' })
  await grid.locator('a[href="#/multi-agent/analyst"]').click()
  await win.getByRole('heading', { name: '提示词与上下文' }).waitFor()
  assert.equal(await win.locator('.dash-win__crumbbar').count(), 0)
  await page.screenshot({ path: path.join(output, '09-agent-detail-dark.png'), animations: 'disabled' })
  await page.evaluate(() => { document.documentElement.dataset.scheme = 'light' })
  await page.screenshot({ path: path.join(output, '09-agent-detail-light.png'), animations: 'disabled' })
  await page.evaluate(() => { document.documentElement.dataset.scheme = 'dark' })
  await tabRegion.getByRole('button', { name: '智能体', exact: true }).click()
  await grid.waitFor()
  await dashboardHome.press('Enter')
  await openQuickTool('项目与待办')
  await win.getByRole('link', { name: '项目', exact: true }).click()
  await win.locator('.work-projects__row').click()
  assert.equal(await win.locator('.dash-win__crumbbar').count(), 0)
  const projectLink = win.locator('a[href="#/?groupProject=proj1"]')
  await projectLink.waitFor()
  await dashboardHome.click()
  await openQuickTool('项目与待办')
  await win.getByRole('link', { name: '项目', exact: true }).click()
  await projectLink.waitFor()
  await win.locator('a[href="#/todos/tasks?project=proj1"]').click()
  const quickInput = win.locator('#todo-quick-input')
  await quickInput.fill('草稿保留')
  await win.getByRole('button', { name: todo.title, exact: true }).click()
  const detail = page.getByRole('dialog', { name: '待办详情' })
  await detail.getByRole('button', { name: '保存修改' }).waitFor()
  await detail.getByRole('button', { name: '关闭', exact: true }).click()
  await detail.waitFor({ state: 'detached' })
  assert.equal(await quickInput.inputValue(), '草稿保留')
  await win.getByRole('link', { name: '查看项目' }).click()
  await projectLink.waitFor()
  await checkHomeUrl()
  await projectLink.click()
  await win.waitFor({ state: 'detached' })
  await page.getByRole('button', { name: '创建项目群聊' }).waitFor()
  await checkHomeUrl()

  // Hash changes, history traversal and fresh loads must never open internal tabs.
  const missing = page.getByRole('heading', { name: '页面不存在' })
  const checkMissing = async () => {
    await missing.waitFor()
    assert.equal(await page.locator('[data-internal-window], .rukksh-app-host').count(), 0)
    assert.equal(await page.getByText('打开 Dashboard').count(), 0)
  }
  await page.goto('http://dashboard-window.test/dashboard')
  await checkMissing()
  await page.getByRole('link', { name: '返回首页' }).click()
  await homeMain.waitFor()
  await page.goto('http://dashboard-window.test/?direct#/dashboard')
  await checkMissing()
  await page.reload()
  await checkMissing()
  await page.getByRole('link', { name: '返回首页' }).click()
  await homeMain.waitFor()
  await page.goBack()
  await checkMissing()
  await page.goForward()
  await homeMain.waitFor()
  await page.locator('.sl-agents__dashboard').click()
  await win.waitFor()
  for (const path of ['dashboard', 'todos/projects?project=proj1', 'memory/profile', 'settings', 'article/notes', 'browser/new-1', 'search?q=notes', 'subconscious']) {
    await page.evaluate(path => { location.hash = '#/' + path }, path)
    await checkMissing()
  }

  // An address without a fragment must also stay fragment-free on close.
  const bareUrl = 'http://dashboard-window.test/?bare'
  await page.goto(bareUrl)
  await page.locator('.sl-agents__dashboard').click()
  await launcher.getByRole('link', { name: '知识库' }).click({ button: 'middle' })
  const knowledgeHub = win.locator('.kn-hub')
  await knowledgeHub.waitFor()
  // Distinct from Dashboard's centered icon launcher: uses top-aligned workspace layout, not .dash-launcher.
  assert.equal(await win.locator('[data-page="knowledge"] .dash-launcher').count(), 0)
  await knowledgeHub.getByRole('heading', { name: '知识库', exact: true }).waitFor()
  await knowledgeHub.locator('.kn-hub__row', { hasText: '架构笔记' }).waitFor()
  const knowledgeDir = knowledgeHub.getByRole('navigation', { name: '知识库目录' })
  assert.deepEqual(
    await knowledgeDir.locator('.kn-hub__tile-body strong').allInnerTexts(),
    ['文档', '网页快照', '知识图谱'],
  )
  assert.deepEqual(
    await knowledgeDir.locator('.kn-hub__tile-body span').allInnerTexts(),
    ['3 篇', '2 条', '实体关系'],
  )
  assert.equal(await knowledgeHub.locator('.kn-hub__actions a[href="#/import"]').count(), 1)
  assert.equal(await knowledgeHub.locator('.kn-hub__actions a[href="#/analyze"]').count(), 1)
  const knowledgeText = await knowledgeHub.innerText()
  assert.doesNotMatch(
    knowledgeText,
    /从一份资料开始|收集、阅读与整理|浏览与探索|收集与加工|回到已有的知识|为知识库添入新的内容|翻阅已保存的文档|进入/,
    'minimalist knowledge workspace should omit marketing copy, group subtitles, descriptions, and enter arrows',
  )
  const checkKnowledgeGrid = async count => {
    const layout = await knowledgeDir.evaluate(el => ({
      columns: getComputedStyle(el).gridTemplateColumns.split(' ').length,
      overflow: el.scrollWidth - el.clientWidth,
    }))
    assert.equal(layout.columns, count)
    assert.ok(layout.overflow <= 1)
  }
  await checkKnowledgeGrid(3)
  await page.evaluate(() => { document.documentElement.dataset.scheme = 'light' })
  await page.screenshot({ path: path.join(output, '10-knowledge-1440-light.png'), animations: 'disabled' })
  await page.evaluate(() => { document.documentElement.dataset.scheme = 'dark' })
  await page.screenshot({ path: path.join(output, '10-knowledge-1440-dark.png'), animations: 'disabled' })
  // Switch recent feed tab to snapshots and verify rows render cleanly.
  await knowledgeHub.getByRole('tab', { name: '最近快照', exact: true }).click()
  await knowledgeHub.locator('.kn-hub__row', { hasText: 'Web Co-Browsing Architecture' }).waitFor()
  await knowledgeHub.getByRole('tab', { name: '最近文档', exact: true }).click()
  await knowledgeHub.locator('.kn-hub__row', { hasText: '架构笔记' }).waitFor()
  for (const width of [390, 320]) {
    await page.setViewportSize({ width, height: 844 })
    await checkKnowledgeGrid(1)
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1), true)
    if (width === 390) {
      await page.screenshot({ path: path.join(output, '10-knowledge-390-dark.png'), animations: 'disabled' })
    }
  }
  await page.setViewportSize({ width: 1440, height: 920 })
  await knowledgeDir.locator('a[href="#/articles"]').click()
  await tabRegion.getByRole('button', { name: '文档', exact: true }).waitFor()

  // Verify tab right-click context menu: close tabs to the right & close other tabs.
  await openQuickTool('系统设置')
  await openQuickTool('IDE')
  const tabTitles = () => tabRegion.locator('.dash-tab__title').allTextContents()
  assert.deepEqual(await tabTitles(), ['Example Docs', '知识库', '文档', '系统设置', 'IDE'])

  const tabMenu = page.getByRole('menu', { name: '标签页操作' })
  const closeRightItem = tabMenu.getByRole('menuitem', { name: '关闭右侧标签页', exact: true })
  const closeOtherItem = tabMenu.getByRole('menuitem', { name: '关闭其他标签页', exact: true })

  // Rightmost tab: close-right disabled, close-other enabled, Escape closes menu without closing window.
  await tabRegion.getByRole('button', { name: 'IDE', exact: true }).click({ button: 'right' })
  await tabMenu.waitFor()
  assert.equal(await closeRightItem.isDisabled(), true)
  assert.equal(await closeOtherItem.isDisabled(), false)
  await page.keyboard.press('Escape')
  await tabMenu.waitFor({ state: 'detached' })
  assert.equal(await win.isVisible(), true)

  // Inactive middle tab: both enabled; capture light, dark, and 390px clamped screenshots.
  await tabRegion.getByRole('button', { name: '文档', exact: true }).click({ button: 'right' })
  await tabMenu.waitFor()
  assert.equal(await closeRightItem.isDisabled(), false)
  assert.equal(await closeOtherItem.isDisabled(), false)
  await page.evaluate(() => { document.documentElement.dataset.scheme = 'light' })
  await page.screenshot({ path: path.join(output, '11-tab-context-menu-light.png'), animations: 'disabled' })
  await page.evaluate(() => { document.documentElement.dataset.scheme = 'dark' })
  await page.screenshot({ path: path.join(output, '11-tab-context-menu-dark.png'), animations: 'disabled' })

  await page.setViewportSize({ width: 390, height: 844 })
  await tabMenu.waitFor({ state: 'detached' })
  await tabRegion.getByRole('button', { name: '文档', exact: true }).click({ button: 'right' })
  await tabMenu.waitFor()
  const narrowMenuBox = await tabMenu.boundingBox()
  assert.ok(narrowMenuBox && narrowMenuBox.x >= 8 && narrowMenuBox.x + narrowMenuBox.width <= 390 - 8,
    `context menu must clamp inside 390px viewport, got ${JSON.stringify(narrowMenuBox)}`)
  await page.screenshot({ path: path.join(output, '11-tab-context-menu-390-dark.png'), animations: 'disabled' })

  // Click "关闭右侧标签页" on inactive "文档" -> closes 系统设置 & 用量与统计, keeps left Playwright tab, activates 文档.
  await closeRightItem.click()
  await tabMenu.waitFor({ state: 'detached' })
  assert.deepEqual(await tabTitles(), ['Example Docs', '知识库', '文档'])
  assert.equal(await tabRegion.getByRole('button', { name: '文档', exact: true }).getAttribute('aria-current'), 'page')
  assert.equal(recorded.interacts.some(i => i.id === 'user-tab-1' && i.action === 'close'), false)

  // Restore desktop viewport, open 系统设置 again, right-click inactive 文档 -> "关闭其他标签页" closes left Playwright tab too.
  await page.setViewportSize({ width: 1440, height: 920 })
  await openQuickTool('系统设置')
  assert.deepEqual(await tabTitles(), ['Example Docs', '知识库', '文档', '系统设置'])
  await tabRegion.getByRole('button', { name: '文档', exact: true }).click({ button: 'right' })
  await tabMenu.waitFor()
  await closeOtherItem.click()
  await tabMenu.waitFor({ state: 'detached' })
  assert.deepEqual(await tabTitles(), ['文档'])
  assert.equal(await tabRegion.getByRole('button', { name: '文档', exact: true }).getAttribute('aria-current'), 'page')
  assert.equal(recorded.interacts.some(i => i.id === 'user-tab-1' && i.action === 'close'), true)

  // Sole remaining tab: both items disabled; outside click dismisses menu.
  await tabRegion.getByRole('button', { name: '文档', exact: true }).click({ button: 'right' })
  await tabMenu.waitFor()
  assert.equal(await closeRightItem.isDisabled(), true)
  assert.equal(await closeOtherItem.isDisabled(), true)
  await win.locator('.dash-win__pane').click({ position: { x: 40, y: 40 } })
  await tabMenu.waitFor({ state: 'detached' })

  while (await tabRegion.locator('.dash-tab__close').count()) {
    await tabRegion.locator('.dash-tab__close').first().click()
  }
  await win.getByRole('heading', { name: 'Dashboard', exact: true }).waitFor()
  assert.equal(await tabRegion.locator('.dash-tab__select').count(), 0)
  await page.keyboard.press('Escape')
  await win.waitFor({ state: 'detached' })
  assert.equal(page.url(), bareUrl)

  await page.getByRole('button', { name: '搜索', exact: true }).click()
  const search = page.locator('#rukksh-home-search')
  await search.getByLabel('搜索关键词').fill('notes')
  await search.getByRole('button', { name: '知识库', exact: true }).click()
  const result = page.getByRole('link', { name: '架构笔记' })
  await result.click()
  await win.getByText('标签页管理测试内容。').waitFor()
  assert.equal(await win.locator('.dash-win__crumbbar').count(), 0)
  await win.locator('a.kn-article__back[href="#/articles"]').click()
  await win.locator('.kn-row').first().waitFor()
  assert.equal(await win.locator('.dash-win__crumbbar').count(), 0)
  await page.keyboard.press('Escape')
  await win.waitFor({ state: 'detached' })
  assert.equal(page.url(), bareUrl)
  await search.waitFor()
  assert.deepEqual(errors, [])
  await context.unrouteAll({ behavior: 'ignoreErrors' })
  await context.close()
  console.log('Dashboard internal window + built-in Playwright AI co-browsing end-to-end checks passed.')
} finally {
  await browser.close()
}
