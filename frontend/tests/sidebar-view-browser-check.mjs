import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const dist = path.resolve(process.env.RUKKSH_FRONTEND_DIST || path.join(frontend, 'dist'))
const output = path.resolve(frontend, '../backend/target/sidebar-view-browser-check')
await fs.mkdir(output, { recursive: true })

const require = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))
const { chromium } = require('playwright')
const browser = await chromium.launch({ channel: 'chrome', headless: true })

const variants = [
  { name: 'desktop-light', scheme: 'light', viewport: { width: 1440, height: 920 } },
  { name: 'desktop-dark', scheme: 'dark', viewport: { width: 1440, height: 920 } },
  { name: 'mac-window', scheme: 'light', viewport: { width: 1280, height: 754 }, mac: true },
  { name: 'windows-dark', scheme: 'dark', viewport: { width: 1280, height: 720 }, windows: true },
  { name: 'narrow-light', scheme: 'light', viewport: { width: 390, height: 844 } },
]

try {
  for (const variant of variants) {
    const narrow = variant.viewport.width <= 760
    const context = await browser.newContext({ viewport: variant.viewport, deviceScaleFactor: 2 })
    if (variant.mac || variant.windows) {
      await context.addInitScript(platform => {
        Object.defineProperty(navigator, 'platform', { value: platform })
        window.__TAURI_INTERNALS__ = {}
        window.__TAURI__ = { core: { invoke: async cmd =>
          cmd === 'plugin:window|is_fullscreen' && Boolean(window.testFullscreen),
        } }
      }, variant.mac ? 'MacIntel' : 'Win32')
    }
    await context.addInitScript(mode => {
      window.__RUKKSH_LOCAL_TOKEN__ = 'fixture-token'
      localStorage.setItem('rukksh.appearance', mode)
      if (!sessionStorage.getItem('sidebar-view-test-init')) {
        sessionStorage.setItem('sidebar-view-test-init', '1')
        localStorage.removeItem('rukksh.sidebar.view')
        localStorage.setItem('rukksh.agent.lastSession', 's1')
      }
    }, variant.scheme)

    const errors = []
    const now = Date.now()
    const peers = [
      { id: 'builtin', name: '小R', role: '主助手', builtin: true, enabled: true, terminals: [], executionKind: 'CHAT' },
      { id: 'writer', name: '撰稿人', role: '文案策划', builtin: false, enabled: true, terminals: [], executionKind: 'CHAT' },
      ...Array.from({ length: 5 }, (_, i) => ({
        id: 'helper-' + i, name: '助手 ' + i, role: '协作', builtin: false, enabled: true, terminals: [], executionKind: 'CHAT',
      })),
    ]
    const projects = [
      { id: 'p-zen', name: '禅境 ZenZone', kind: 'software', status: 'active', createdAt: now - 600_000, updatedAt: now - 60_000 },
      { id: 'p-astro', name: 'astro-bear', kind: 'software', status: 'active', createdAt: now - 500_000, updatedAt: now - 120_000 },
      { id: 'p-aigis', name: 'aigis', kind: 'software', status: 'active', createdAt: now - 400_000, updatedAt: now - 180_000 },
      { id: 'p-bootfs', name: 'bootfs', kind: 'software', status: 'active', createdAt: now - 300_000, updatedAt: now - 240_000 },
      { id: 'p-rukksh', name: 'rukksh', kind: 'software', status: 'active', createdAt: now - 200_000, updatedAt: now - 300_000 },
      { id: 'p-hostid', name: 'hostid', kind: 'software', status: 'active', createdAt: now - 100_000, updatedAt: now - 360_000 },
      { id: 'p-archived', name: '已归档项目', kind: 'other', status: 'archived', createdAt: now - 900_000, updatedAt: now - 900_000 },
    ]
    const sessions = [
      { id: 's1', title: '简历架构描述', agentId: null, projectId: null, generating: false, unread: false, lastInteractionAt: now - 10_000, updatedAt: new Date(now - 10_000).toISOString() },
      { id: 's2', title: '完善简历中的 rukksh 项目', agentId: null, projectId: 'p-rukksh', generating: false, unread: false, lastInteractionAt: now - 20_000, updatedAt: new Date(now - 20_000).toISOString() },
      { id: 's3', title: '分析 three.js 推荐视频风格', agentId: 'writer', projectId: 'p-zen', generating: false, unread: false, lastInteractionAt: now - 30_000, updatedAt: new Date(now - 30_000).toISOString() },
      { id: 's4', title: '查找 .bland 导出 FBX 的方法', agentId: null, projectId: 'p-rukksh', generating: false, unread: true, lastInteractionAt: now - 40_000, updatedAt: new Date(now - 40_000).toISOString() },
      { id: 's5', title: '检查三月七模型页面', agentId: null, projectId: null, generating: false, unread: false, lastInteractionAt: now - 50_000, updatedAt: new Date(now - 50_000).toISOString() },
      { id: 's6', title: '优化侧边栏视图切换动效', agentId: null, projectId: null, generating: false, unread: false, lastInteractionAt: now - 60_000, updatedAt: new Date(now - 60_000).toISOString() },
      { id: 's7', title: '梳理项目记忆隔离边界', agentId: null, projectId: 'p-hostid', generating: false, unread: false, lastInteractionAt: now - 70_000, updatedAt: new Date(now - 70_000).toISOString() },
      { id: 's8', title: '排查本地容器构建缓存', agentId: null, projectId: null, generating: false, unread: false, lastInteractionAt: now - 80_000, updatedAt: new Date(now - 80_000).toISOString() },
      { id: 's9', title: '整理暗色主题语义令牌', agentId: null, projectId: null, generating: false, unread: false, lastInteractionAt: now - 90_000, updatedAt: new Date(now - 90_000).toISOString() },
      { id: 's10', title: '验证键盘导航焦点回退', agentId: null, projectId: null, generating: false, unread: false, lastInteractionAt: now - 100_000, updatedAt: new Date(now - 100_000).toISOString() },
      { id: 's11', title: '使用默认用户头像', agentId: null, projectId: null, generating: false, unread: false, lastInteractionAt: now - 110_000, updatedAt: new Date(now - 110_000).toISOString() },
    ]
    const messagesBySession = Object.fromEntries(
      sessions.map((s, i) => [s.id, [
        { id: i * 10 + 1, role: 'user', content: `关于「${s.title}」的讨论` },
        { id: i * 10 + 2, role: 'assistant', content: `这是「${s.title}」的回复内容。` },
      ]]),
    )
    const createdProjects = []
    const createdSessions = []
    const renamedCalls = []
    const pinCalls = []
    const archiveCalls = []
    const projectBindCalls = []
    const agentChanges = []
    let rejectChange = true
    const deletedIds = []

    const page = await context.newPage()
    page.setDefaultTimeout(10000)
    page.on('pageerror', err => errors.push(err.message))
    page.on('dialog', d => { errors.push('Unexpected browser dialog: ' + d.message()); void d.dismiss() })

    await context.route('**/*', async route => {
      const req = route.request()
      const url = new URL(req.url())
      const p = url.pathname
      if (url.origin !== 'http://sidebar-view.test') return route.abort()
      if (!p.startsWith('/api/')) {
        const file = path.resolve(dist, p === '/' ? 'index.html' : '.' + p)
        if (!file.startsWith(dist + path.sep)) return route.abort()
        try { return await route.fulfill({ path: file }) } catch { return route.fulfill({ status: 404, body: '' }) }
      }
      const json = data => route.fulfill({ json: data })
      if (p === '/api/auth/me') return json({ id: 'u1', username: 'demo', nickname: '演示用户', role: 'admin' })
      if (p === '/api/events/stream' || p === '/api/web/browser/stream') return route.fulfill({ contentType: 'text/event-stream', body: '' })
      if (p === '/api/web/browser/live') return json([])
      if (p === '/api/settings') return json({ models: [], defaultModelId: 'env', embedding: { mode: 'llm' }, rerank: { mode: 'off' } })
      if (p === '/api/agents/peers') return json(peers)
      if (p === '/api/chat/stream') return route.fulfill({ contentType: 'text/event-stream',
        body: 'event: done\ndata: {"success":true,"message":"收到"}\n\n' })
      if (p === '/api/groups') return json([])
      if (p === '/api/projects' && req.method() === 'POST') {
        const body = req.postDataJSON()
        const created = {
          id: `p-new-${projects.length}`,
          name: body.name,
          kind: body.kind || 'other',
          status: 'active',
          createdAt: Date.now(),
          updatedAt: Date.now(),
        }
        projects.unshift(created)
        createdProjects.push(body)
        return json(created)
      }
      if (p === '/api/projects') return json(projects)
      if (p === '/api/sessions/previews') return json(Object.fromEntries(sessions.map(s => [s.id, `这是「${s.title}」的回复内容。`])))
      if (p === '/api/sessions' && req.method() === 'POST') {
        const body = req.postDataJSON()
        createdSessions.push(body)
        const session = {
          id: `s-created-${sessions.length}`,
          title: '新建项目测试会话',
          agentId: null,
          projectId: body.projectId || null,
          memoryOff: Boolean(body.memoryOff),
          generating: false,
          unread: false,
          lastInteractionAt: Date.now(),
          updatedAt: new Date().toISOString(),
        }
        sessions.unshift(session)
        messagesBySession[session.id] = []
        return json(session)
      }
      if (p === '/api/sessions') return json(sessions.filter(s => !s.archived))
      if (p.endsWith('/project') && req.method() === 'PUT') {
        const id = p.split('/')[3]
        const { projectId } = req.postDataJSON()
        const target = sessions.find(s => s.id === id)
        if (target) target.projectId = projectId || null
        projectBindCalls.push({ id, projectId: projectId || null })
        return json({ id, projectId: projectId || null })
      }
      if (p.endsWith('/title') && req.method() === 'PUT') {
        const id = p.split('/')[3]
        const { title } = req.postDataJSON()
        const target = sessions.find(s => s.id === id)
        if (target) target.title = String(title || '').trim()
        renamedCalls.push({ id, title: target?.title })
        return json(target || { id, title })
      }
      if (p.endsWith('/pin') && req.method() === 'PUT') {
        const id = p.split('/')[3]
        const { pinned } = req.postDataJSON()
        const target = sessions.find(s => s.id === id)
        if (target) {
          target.pinned = Boolean(pinned)
          target.pinnedAt = target.pinned ? Date.now() : null
        }
        pinCalls.push({ id, pinned: Boolean(pinned) })
        return json(target || { id, pinned: Boolean(pinned) })
      }
      if (p.endsWith('/archive') && req.method() === 'PUT') {
        const id = p.split('/')[3]
        const { archived } = req.postDataJSON()
        const target = sessions.find(s => s.id === id)
        if (target) {
          target.archived = Boolean(archived)
          target.archivedAt = target.archived ? Date.now() : null
          if (target.archived) {
            target.pinned = false
            target.pinnedAt = null
          }
        }
        archiveCalls.push({ id, archived: Boolean(archived) })
        return json(target || { id, archived: Boolean(archived) })
      }
      if (p.startsWith('/api/sessions/') && p.split('/').length === 4 && req.method() === 'DELETE') {
        const id = p.split('/')[3]
        const idx = sessions.findIndex(s => s.id === id)
        if (idx >= 0) sessions.splice(idx, 1)
        deletedIds.push(id)
        return json({ sessionId: id, removed: 2 })
      }
      if (p.endsWith('/scenes')) return json({ active: null, resumable: [], forkOverride: null, forkEnabled: true })
      if (p.endsWith('/todos')) return json([])
      if (p.endsWith('/messages')) {
        const id = p.split('/')[3]
        return json(messagesBySession[id] || [])
      }
      if (p.endsWith('/live')) return json({ running: false, content: '', trace: [] })
      if (p.endsWith('/config')) {
        const id = p.split('/')[3]
        const target = sessions.find(s => s.id === id)
        if (req.method() === 'PUT') {
          const { agentId } = req.postDataJSON()
          if (rejectChange) return route.fulfill({ status: 409, json: { message: '正在生成' } })
          agentChanges.push({ id, agentId })
          if (agentId != null) target.agentId = agentId || null
        }
        return json(target)
      }
      return json([])
    })

    await page.goto('http://sidebar-view.test/#/')
    const main = page.locator('main.sl-chat__main')
    const side = page.locator('#rukksh-history')
    await main.getByText('这是「简历架构描述」的回复内容。', { exact: true }).waitFor()

    // 1. Agent View: verify Theme button is strictly the rightmost tool in top-right header.
    const headTools = main.locator('.sl-chat__headtools')
    const historyBtn = headTools.getByRole('button', { name: '历史对话', exact: true })
    const newChatHeadBtn = headTools.getByRole('button', { name: '新对话', exact: true })
    const themeBtn = headTools.locator('.sl-appearance')
    await historyBtn.waitFor({ state: 'visible' })
    await newChatHeadBtn.waitFor({ state: 'visible' })
    await themeBtn.waitFor({ state: 'visible' })

    const historyBox = await historyBtn.boundingBox()
    const newChatBox = await newChatHeadBtn.boundingBox()
    const themeBox = await themeBtn.boundingBox()
    assert.ok(historyBox && newChatBox && themeBox, `${variant.name}: Agent view header tools must have boxes`)
    assert.ok(
      historyBox.x + historyBox.width <= newChatBox.x + 1 && newChatBox.x + newChatBox.width <= themeBox.x + 1,
      `${variant.name}: Agent view order must be [历史对话] [新对话] [主题按钮], got x=[${historyBox.x}, ${newChatBox.x}, ${themeBox.x}]`,
    )
    // Verify Agent heading button is present in Agent view.
    await main.locator('.sl-chat__agent-heading strong', { hasText: '小R' }).waitFor({ state: 'visible' })

    // Open sidebar drawer on narrow viewports and wait for slide-in transition to settle.
    const settleSidebar = () => side.evaluate(async el => {
      await Promise.allSettled(el.getAnimations({ subtree: true })
        .filter(animation => animation instanceof CSSTransition)
        .map(animation => animation.finished))
    })
    const ensureSidebarOpen = async () => {
      if (!narrow) return
      const openBtn = main.getByRole('button', { name: '展开会话列表', exact: true })
      if (await openBtn.isVisible()) {
        await openBtn.click()
        await side.locator('.sl-agents__head').waitFor({ state: 'visible' })
        await settleSidebar()
      }
    }
    await ensureSidebarOpen()

    // 2. Verify View Switcher button sits strictly to the left of Search button.
    const viewBtn = side.getByRole('button', { name: '切换视图', exact: true })
    const searchBtn = side.getByRole('button', { name: '搜索', exact: true })
    const createBtn = side.getByRole('button', { name: '新建', exact: true })
    await viewBtn.waitFor({ state: 'visible' })
    const [viewBox, searchBox, createBox, sideBox] = await Promise.all([
      viewBtn.boundingBox(),
      searchBtn.boundingBox(),
      createBtn.boundingBox(),
      side.boundingBox(),
    ])
    assert.ok(viewBox && searchBox && createBox && sideBox, `${variant.name}: sidebar header buttons must have boxes`)
    if (variant.windows) {
      const { width, height } = variant.viewport
      assert.equal(sideBox.y, 0)
      assert.equal(sideBox.height, height)
      assert.equal(await side.evaluate(el => getComputedStyle(el).borderRightWidth), '0px')
      const panel = await main.boundingBox()
      assert.equal(panel.x, sideBox.width)
      assert.equal(panel.y, 32)
      assert.equal(panel.x + panel.width, width - 8)
      assert.equal(panel.y + panel.height, height - 8)
      const frame = await main.evaluate(el => {
        const panel = getComputedStyle(el)
        const blur = getComputedStyle(el.querySelector('.sl-chat__header'), '::before')
        return {
          border: [panel.borderStyle, panel.borderWidth],
          radius: panel.borderRadius,
          innerCorners: [blur.borderTopLeftRadius, blur.borderTopRightRadius],
        }
      })
      assert.deepEqual(frame, { border: ['solid', '1px'], radius: '16px', innerCorners: ['15px', '15px'] })
      assert.equal(await page.locator('.df__titlebar img').count(), 0)
      assert.equal(await page.locator('.df__titlebar').textContent(), '')
      assert.equal(await page.evaluate(() => document.elementFromPoint(500, 16)?.hasAttribute('data-tauri-drag-region')), true)
      await page.screenshot({ path: path.join(output, 'windows-agent-inset.png') })
    }
    assert.ok(
      viewBox.x + viewBox.width <= searchBox.x + 1 && searchBox.x + searchBox.width <= createBox.x + 1,
      `${variant.name}: view button must be left of search button`,
    )
    assert.ok(Math.abs(viewBox.y - searchBox.y) <= 1, `${variant.name}: view and search buttons must align vertically`)

    // Open minimal view dropdown and verify exact three items, left-edge alignment, viewport bounds, and keyboard navigation.
    await viewBtn.click()
    const viewMenu = side.getByRole('menu', { name: '侧边栏视图' })
    await viewMenu.waitFor({ state: 'visible' })
    const menuBox = await viewMenu.boundingBox()
    assert.ok(menuBox, `${variant.name}: view menu must have bounding box`)
    assert.ok(
      Math.abs(menuBox.x - viewBox.x) <= 1 && menuBox.x + menuBox.width <= variant.viewport.width - 4,
      `${variant.name}: view menu must open from trigger top-left and stay inside viewport (${JSON.stringify(menuBox)} vs trigger ${JSON.stringify(viewBox)})`,
    )
    assert.ok(menuBox.y >= viewBox.y + viewBox.height, `${variant.name}: view menu must open below trigger`)
    assert.deepEqual(
      await viewMenu.getByRole('menuitemradio').allTextContents(),
      ['Agent 视图', 'Agent 极简视图', '项目视图'],
    )
    assert.equal(await viewMenu.getByRole('menuitemradio', { name: 'Agent 视图' }).getAttribute('aria-checked'), 'true')
    assert.equal(await viewMenu.getByRole('menuitemradio', { name: 'Agent 极简视图' }).getAttribute('aria-checked'), 'false')
    assert.equal(await viewMenu.getByRole('menuitemradio', { name: '项目视图' }).getAttribute('aria-checked'), 'false')

    if (!narrow) {
      await page.screenshot({ path: path.join(output, `${variant.name}-01-agent-view-dropdown.png`) })
    }

    // Keyboard Escape closes menu and returns focus to trigger.
    await page.keyboard.press('Escape')
    await viewMenu.waitFor({ state: 'hidden' })
    assert.equal(await viewBtn.evaluate(el => el === document.activeElement), true)

    // Switch to Agent Minimal Rail View via ArrowDown + Enter and verify rail layout & popovers.
    await viewBtn.click()
    await viewMenu.waitFor({ state: 'visible' })
    await page.keyboard.press('ArrowDown')
    await page.keyboard.press('Enter')
    await viewMenu.waitFor({ state: 'hidden' })
    assert.equal(await page.evaluate(() => localStorage.getItem('rukksh.sidebar.view')), 'agent-minimal')
    await side.locator('.sl-rail').waitFor({ state: 'visible' })
    await settleSidebar()

    const railBox = await side.boundingBox()
    assert.ok(railBox && railBox.width <= 100, `${variant.name}: minimal rail must stay narrow (got ${railBox?.width})`)
    await side.locator('.sl-rail__primary').waitFor({ state: 'visible' })
    const checkRail = async (width, top) => {
      await settleSidebar()
      const rail = await side.boundingBox()
      const card = await side.locator('.sl-rail__primary').boundingBox()
      assert.equal(rail.width, width)
      assert.equal(card.y - rail.y, top)
      assert.ok(Math.abs(card.x + card.width / 2 - rail.x - width / 2) <= 1)
    }
    if (variant.mac) {
      await checkRail(98, 48)
      await page.evaluate(() => {
        window.testFullscreen = true
        window.dispatchEvent(new Event('resize'))
      })
      await page.locator('.df--fullscreen').waitFor()
      await checkRail(98, 48)
      // WebKit sends its final resize while the native window still reports fullscreen.
      await page.evaluate(() => {
        window.dispatchEvent(new Event('resize'))
        window.testFullscreen = false
        window.dispatchEvent(new Event('rukksh:fullscreenchange'))
      })
      await page.locator('.df--mac:not(.df--fullscreen)').waitFor()
      await checkRail(98, 48)
    } else {
      await checkRail(84, 14)
    }
    await side.locator('.sl-rail__divider').waitFor({ state: 'visible' })
    await side.getByRole('button', { name: '撰稿人', exact: true }).waitFor({ state: 'visible' })

    const railViewBtn = side.getByRole('button', { name: '切换视图', exact: true })
    const railCreateBtn = side.getByRole('button', { name: '新建', exact: true })
    const railSearchBtn = side.getByRole('button', { name: '搜索', exact: true })
    const railDashBtn = side.getByRole('button', { name: 'Dashboard', exact: true })
    const railUserBtn = side.getByRole('button', { name: '用户', exact: true })
    const railFooterBoxes = await Promise.all([
      railViewBtn.boundingBox(),
      railCreateBtn.boundingBox(),
      railSearchBtn.boundingBox(),
      railDashBtn.boundingBox(),
      railUserBtn.boundingBox(),
    ])
    for (let i = 0; i < railFooterBoxes.length - 1; i++) {
      assert.ok(
        railFooterBoxes[i] && railFooterBoxes[i + 1] && railFooterBoxes[i].y < railFooterBoxes[i + 1].y,
        `${variant.name}: minimal rail footer icons must stack vertically`,
      )
    }
    // Right chat header remains in Agent mode with 历史对话 preserved.
    await headTools.locator('button[aria-label="历史对话"]').waitFor({ state: 'attached' })
    await main.locator('.sl-chat__agent-heading strong', { hasText: '小R' }).waitFor({ state: 'attached' })
    await page.screenshot({ path: path.join(output, `${variant.name}-01b-agent-minimal-rail.png`) })

    // Minimal rail ViewMenu opens to the right of the rail without clipping inside viewport.
    await railViewBtn.click()
    const railMenu = side.getByRole('menu', { name: '侧边栏视图' })
    await railMenu.waitFor({ state: 'visible' })
    const railMenuBox = await railMenu.boundingBox()
    assert.ok(
      railMenuBox && railMenuBox.x >= railBox.x + railBox.width - 2 && railMenuBox.x + railMenuBox.width <= variant.viewport.width - 4,
      `${variant.name}: rail view menu must open outside rail inside viewport (${JSON.stringify(railMenuBox)} vs rail ${JSON.stringify(railBox)})`,
    )
    assert.equal(await railMenu.getByRole('menuitemradio', { name: 'Agent 极简视图' }).getAttribute('aria-checked'), 'true')
    await page.screenshot({ path: path.join(output, `${variant.name}-01c-agent-minimal-menu.png`) })

    // Switch to Project View via ArrowDown + Enter from the rail menu.
    await page.keyboard.press('ArrowDown')
    await page.keyboard.press('Enter')
    await railMenu.waitFor({ state: 'hidden' })

    assert.equal(await page.evaluate(() => localStorage.getItem('rukksh.sidebar.view')), 'project')

    // 3. Verify Project View sidebar structure: 新会话 above 项目 above 最近!
    const newSessionBtn = side.getByRole('button', { name: '新会话', exact: true })
    const projectsHeading = side.locator('#sl-projnav-projects-title')
    const recentHeading = side.locator('#sl-projnav-recent-title')
    await newSessionBtn.waitFor({ state: 'visible' })
    await projectsHeading.waitFor({ state: 'visible' })
    await recentHeading.waitFor({ state: 'visible' })
    await settleSidebar()

    const [newSessBox, projHeadBox, recentHeadBox] = await Promise.all([
      newSessionBtn.boundingBox(),
      projectsHeading.boundingBox(),
      recentHeading.boundingBox(),
    ])
    assert.ok(newSessBox && projHeadBox && recentHeadBox)
    assert.ok(newSessBox.y + newSessBox.height <= projHeadBox.y + 1, `${variant.name}: 新会话 must be above 项目`)
    assert.ok(projHeadBox.y + projHeadBox.height < recentHeadBox.y, `${variant.name}: 项目 must be above 最近`)

    // Active projects shown (archived excluded).
    const projectLabels = await side.locator('.sl-projnav__project .sl-projnav__label').allTextContents()
    assert.deepEqual(projectLabels, ['禅境 ZenZone', 'astro-bear', 'aigis', 'bootfs', 'rukksh', 'hostid'])

    // Recent sessions shown with active pill on current session '简历架构描述'.
    const activeRecent = side.locator('.sl-projnav__session.is-active')
    assert.equal(await activeRecent.textContent(), '简历架构描述')
    // Pinned section must NOT be displayed when there are no pinned sessions.
    assert.equal(await side.locator('#sl-projnav-pinned-title').count(), 0, `${variant.name}: 已固定 section should be hidden when empty`)

    await page.screenshot({ path: path.join(output, `${variant.name}-02-project-view.png`) })

    // 3b. Hover over a session row -> right-side PIN & Archive buttons become visible and non-overlapping.
    const hoverTargetRow = side.locator('.sl-projnav__item-row', { hasText: '简历架构描述' }).first()
    await hoverTargetRow.hover()
    const hoverPinBtn = hoverTargetRow.getByRole('button', { name: '置顶 简历架构描述', exact: true })
    const hoverArchiveBtn = hoverTargetRow.getByRole('button', { name: '归档 简历架构描述', exact: true })
    await hoverPinBtn.waitFor({ state: 'visible' })
    await hoverArchiveBtn.waitFor({ state: 'visible' })
    const [rowBox, pinBtnBox, archBtnBox] = await Promise.all([
      hoverTargetRow.boundingBox(),
      hoverPinBtn.boundingBox(),
      hoverArchiveBtn.boundingBox(),
    ])
    assert.ok(rowBox && pinBtnBox && archBtnBox, `${variant.name}: hover action buttons must have boxes`)
    assert.ok(
      pinBtnBox.x + pinBtnBox.width <= archBtnBox.x + 1 && archBtnBox.x + archBtnBox.width <= rowBox.x + rowBox.width + 1,
      `${variant.name}: PIN button must sit left of Archive button inside row`,
    )
    if (!narrow) {
      await page.screenshot({ path: path.join(output, `${variant.name}-02b-session-hover-actions.png`) })
    }

    // 3c. Click hover PIN button -> 已固定 section appears directly below 新会话 and above 项目 & 最近!
    await hoverPinBtn.click()
    const pinnedHeading = side.locator('#sl-projnav-pinned-title')
    await pinnedHeading.waitFor({ state: 'visible' })
    assert.equal(await pinnedHeading.textContent(), '已固定')
    const [newBoxAfterPin, pinnedHeadBox, projHeadAfterPin] = await Promise.all([
      newSessionBtn.boundingBox(),
      pinnedHeading.boundingBox(),
      projectsHeading.boundingBox(),
    ])
    assert.ok(newBoxAfterPin && pinnedHeadBox && projHeadAfterPin)
    assert.ok(
      newBoxAfterPin.y + newBoxAfterPin.height <= pinnedHeadBox.y + 1 && pinnedHeadBox.y + pinnedHeadBox.height < projHeadAfterPin.y,
      `${variant.name}: 已固定 must appear directly below 新会话 and above 项目`,
    )
    const pinnedSection = side.locator('section[aria-labelledby="sl-projnav-pinned-title"]')
    assert.deepEqual(
      await pinnedSection.locator('.sl-projnav__label').allTextContents(),
      ['简历架构描述'],
    )
    // Pinned item is no longer duplicated in 最近.
    const recentSection = side.locator('section[aria-labelledby="sl-projnav-recent-title"]')
    assert.equal(await recentSection.locator('.sl-projnav__label', { hasText: '简历架构描述' }).count(), 0)
    await page.screenshot({ path: path.join(output, `${variant.name}-02c-pinned-section.png`) })

    // Unpin via hover PIN button in 已固定 -> 已固定 section disappears again!
    const pinnedRow = pinnedSection.locator('.sl-projnav__item-row', { hasText: '简历架构描述' })
    await pinnedRow.hover()
    await pinnedRow.getByRole('button', { name: '取消置顶 简历架构描述', exact: true }).click()
    await pinnedHeading.waitFor({ state: 'detached' })
    assert.equal(await pinnedHeading.count(), 0)
    await recentSection.locator('.sl-projnav__label', { hasText: '简历架构描述' }).waitFor({ state: 'visible' })

    // 3d. Right-click context menu: verify all 6 items, viewport clamping, and Escape preserves narrow drawer.
    const ctxTargetRow = recentSection.locator('.sl-projnav__item-row', { hasText: '检查三月七模型页面' })
    await ctxTargetRow.click({ button: 'right' })
    const ctxMenu = page.getByRole('menu', { name: '会话操作菜单' })
    await ctxMenu.waitFor({ state: 'visible' })
    const ctxLabels = await ctxMenu.locator(':scope > button[role="menuitem"]').allTextContents()
    assert.deepEqual(ctxLabels, ['置顶', '重命名', '移至项目', '从项目中移除', '归档', '删除'])
    // Unbound session has '从项目中移除' disabled.
    assert.equal(await ctxMenu.getByRole('menuitem', { name: '从项目中移除', exact: true }).isDisabled(), true)
    const ctxBox = await ctxMenu.boundingBox()
    assert.ok(ctxBox, `${variant.name}: context menu must have bounding box`)
    assert.ok(
      ctxBox.x >= 4 && ctxBox.y >= 4 && ctxBox.x + ctxBox.width <= variant.viewport.width - 4 && ctxBox.y + ctxBox.height <= variant.viewport.height - 4,
      `${variant.name}: context menu must fit cleanly inside viewport (${JSON.stringify(ctxBox)})`,
    )
    await page.screenshot({ path: path.join(output, `${variant.name}-02d-context-menu.png`) })

    // Open '移至项目' submenu (hover on desktop, click on narrow) and verify viewport bounds!
    const moveMenuItem = ctxMenu.getByRole('menuitem', { name: '移至项目', exact: true })
    if (narrow) await moveMenuItem.click()
    else await moveMenuItem.hover()
    const projectSubmenu = page.getByRole('menu', { name: '选择目标项目' })
    await projectSubmenu.waitFor({ state: 'visible' })
    const subBox = await projectSubmenu.boundingBox()
    assert.ok(subBox, `${variant.name}: project submenu must have bounding box`)
    assert.ok(
      subBox.x >= 4 && subBox.y >= 4 && subBox.x + subBox.width <= variant.viewport.width - 4 && subBox.y + subBox.height <= variant.viewport.height - 4,
      `${variant.name}: project submenu must fit cleanly inside viewport (${JSON.stringify(subBox)})`,
    )
    await page.screenshot({ path: path.join(output, `${variant.name}-02e-move-to-project-submenu.png`) })
    // Move '检查三月七模型页面' to project 'bootfs'.
    await projectSubmenu.getByRole('menuitem', { name: 'bootfs', exact: true }).click()
    await ctxMenu.waitFor({ state: 'detached' })
    assert.equal(projectBindCalls.at(-1)?.id, 's5')
    assert.equal(projectBindCalls.at(-1)?.projectId, 'p-bootfs')
    // Target project folder expands and shows the moved session!
    const bootfsChildren = side.getByRole('group', { name: 'bootfs 的会话' })
    await bootfsChildren.waitFor({ state: 'visible' })
    await bootfsChildren.locator('.sl-projnav__label', { hasText: '检查三月七模型页面' }).waitFor({ state: 'visible' })

    // Right-click moved session inside bootfs -> Escape closes menu without closing narrow drawer!
    const movedChildRow = bootfsChildren.locator('.sl-projnav__item-row', { hasText: '检查三月七模型页面' })
    await movedChildRow.click({ button: 'right' })
    await ctxMenu.waitFor({ state: 'visible' })
    assert.equal(await ctxMenu.getByRole('menuitem', { name: '从项目中移除', exact: true }).isDisabled(), false)
    await page.keyboard.press('Escape')
    await ctxMenu.waitFor({ state: 'detached' })
    assert.equal(await newSessionBtn.isVisible(), true, `${variant.name}: Escape from context menu must not close sidebar drawer`)

    // Right-click again -> '从项目中移除' detaches from bootfs!
    await movedChildRow.click({ button: 'right' })
    await ctxMenu.waitFor({ state: 'visible' })
    await ctxMenu.getByRole('menuitem', { name: '从项目中移除', exact: true }).click()
    await ctxMenu.waitFor({ state: 'detached' })
    await bootfsChildren.locator('.sl-projnav__label', { hasText: '检查三月七模型页面' }).waitFor({ state: 'detached' })
    assert.equal(projectBindCalls.at(-1)?.id, 's5')
    assert.equal(projectBindCalls.at(-1)?.projectId, null)

    // Right-click -> '置顶' pins session, then right-click in 已固定 -> shows '取消置顶'.
    const s5RecentRow = recentSection.locator('.sl-projnav__item-row', { hasText: '检查三月七模型页面' })
    await s5RecentRow.click({ button: 'right' })
    await ctxMenu.waitFor({ state: 'visible' })
    await ctxMenu.getByRole('menuitem', { name: '置顶', exact: true }).click()
    await pinnedHeading.waitFor({ state: 'visible' })
    const s5PinnedRow = pinnedSection.locator('.sl-projnav__item-row', { hasText: '检查三月七模型页面' })
    await s5PinnedRow.waitFor({ state: 'visible' })
    await s5PinnedRow.click({ button: 'right' })
    await ctxMenu.waitFor({ state: 'visible' })
    assert.equal(await ctxMenu.locator(':scope > button[role="menuitem"]').first().textContent(), '取消置顶')

    // Click '重命名' from right-click menu -> rename dialog updates title!
    await ctxMenu.getByRole('menuitem', { name: '重命名', exact: true }).click()
    const renameDialog = page.locator('#rukksh-home-rename-session')
    await renameDialog.waitFor({ state: 'visible' })
    const renameInput = renameDialog.getByLabel('会话名称')
    assert.equal(await renameInput.inputValue(), '检查三月七模型页面')
    await renameInput.fill('三月七页面巡检')
    await renameDialog.getByRole('button', { name: '保存', exact: true }).click()
    await renameDialog.waitFor({ state: 'hidden' })
    assert.equal(renamedCalls.at(-1)?.title, '三月七页面巡检')
    await pinnedSection.locator('.sl-projnav__label', { hasText: '三月七页面巡检' }).waitFor({ state: 'visible' })

    // Hover Archive button on a session -> archives it, hides from sidebar, toast offers Undo -> click Undo restores it!
    const archiveTargetRow = recentSection.locator('.sl-projnav__item-row', { hasText: '优化侧边栏视图切换动效' })
    await archiveTargetRow.hover()
    await archiveTargetRow.getByRole('button', { name: '归档 优化侧边栏视图切换动效', exact: true }).click()
    await archiveTargetRow.waitFor({ state: 'detached' })
    assert.deepEqual(archiveCalls.at(-1), { id: 's6', archived: true })
    if (narrow) {
      await side.getByRole('button', { name: '收起会话列表', exact: true }).click()
    }
    const toast = main.locator('.sl-chat__toast')
    await toast.waitFor({ state: 'visible' })
    await toast.getByRole('button', { name: '撤销', exact: true }).click()
    assert.deepEqual(archiveCalls.at(-1), { id: 's6', archived: false })
    await ensureSidebarOpen()
    await recentSection.locator('.sl-projnav__label', { hasText: '优化侧边栏视图切换动效' }).waitFor({ state: 'visible' })

    // Right-click -> '归档' archives pinned session and hides empty 已固定 section!
    const s5PinnedRenamed = pinnedSection.locator('.sl-projnav__item-row', { hasText: '三月七页面巡检' })
    await s5PinnedRenamed.click({ button: 'right' })
    await ctxMenu.waitFor({ state: 'visible' })
    await ctxMenu.getByRole('menuitem', { name: '归档', exact: true }).click()
    await pinnedHeading.waitFor({ state: 'detached' })
    assert.deepEqual(archiveCalls.at(-1), { id: 's5', archived: true })

    // Right-click -> '删除' opens confirm dialog and deletes session!
    const deleteTargetRow = recentSection.locator('.sl-projnav__item-row', { hasText: '整理暗色主题语义令牌' })
    await deleteTargetRow.click({ button: 'right' })
    await ctxMenu.waitFor({ state: 'visible' })
    await ctxMenu.getByRole('menuitem', { name: '删除', exact: true }).click()
    const confirmDialog = page.locator('dialog.sl-confirm')
    await confirmDialog.waitFor({ state: 'visible' })
    await confirmDialog.getByRole('button', { name: '确认删除对话', exact: true }).click()
    await confirmDialog.waitFor({ state: 'hidden' })
    await deleteTargetRow.waitFor({ state: 'detached' })
    assert.equal(deletedIds.includes('s9'), true)

    // 4. Verify right chat header in Project View:
    //    - Top-center button is now Project button (shows '未绑定项目' for s1).
    //    - Top-right removed 历史对话, keeps 新对话 + 主题按钮 (rightmost).
    if (narrow) {
      await side.getByRole('button', { name: '收起会话列表', exact: true }).click()
    }
    const projectHeadingBtn = main.locator('.sl-chat__project-heading')
    await projectHeadingBtn.waitFor({ state: 'visible' })
    assert.equal(await projectHeadingBtn.locator('strong').textContent(), '未绑定项目')
    assert.equal(await projectHeadingBtn.locator('small').textContent(), '简历架构描述')
    assert.equal(await headTools.getByRole('button', { name: '历史对话', exact: true }).count(), 0)
    await headTools.getByRole('button', { name: '新对话', exact: true }).waitFor({ state: 'visible' })
    const pNewBox = await headTools.getByRole('button', { name: '新对话', exact: true }).boundingBox()
    const pThemeBox = await headTools.locator('.sl-appearance').boundingBox()
    assert.ok(pNewBox && pThemeBox && pNewBox.x + pNewBox.width <= pThemeBox.x + 1)

    // 5. Expand project 'rukksh' in sidebar, inspect its child sessions, and click one -> right header updates to 'rukksh'!
    await ensureSidebarOpen()
    const rukkshProjectBtn = side.locator('.sl-projnav__project', { hasText: 'rukksh' })
    await rukkshProjectBtn.click()
    assert.equal(await rukkshProjectBtn.getAttribute('aria-expanded'), 'true')
    const rukkshChildren = side.getByRole('group', { name: 'rukksh 的会话' })
    await rukkshChildren.waitFor({ state: 'visible' })
    assert.deepEqual(
      await rukkshChildren.locator('.sl-projnav__child .sl-projnav__label').allTextContents(),
      ['完善简历中的 rukksh 项目', '查找 .bland 导出 FBX 的方法'],
    )
    await rukkshChildren.getByRole('button', { name: '完善简历中的 rukksh 项目', exact: true }).click()
    await main.getByText('这是「完善简历中的 rukksh 项目」的回复内容。', { exact: true }).waitFor()
    assert.equal(await projectHeadingBtn.locator('strong').textContent(), 'rukksh')
    assert.equal(await projectHeadingBtn.locator('small').textContent(), '完善简历中的 rukksh 项目')
    assert.equal(await projectHeadingBtn.locator('.sl-chat__project-badge.is-bound').count(), 1)
    await settleSidebar()

    if (!narrow) {
      await page.screenshot({ path: path.join(output, `${variant.name}-03-project-expanded-bound.png`) })
    }

    // Changing the recipient keeps the same project, messages and draft, even on a conflict.
    const composer = main.locator('.sl-chat__composer textarea')
    await composer.fill('待发送的项目草稿')
    await projectHeadingBtn.click()
    const sessionDialog = page.getByRole('dialog', { name: '切换 Agent' })
    const agent = sessionDialog.getByRole('combobox', { name: 'Agent' })
    await agent.waitFor()
    assert.equal(await sessionDialog.getByRole('combobox').count(), 1)
    assert.doesNotMatch(await sessionDialog.innerText(), /所属项目|会话待办|最近动作|压缩上下文/)
    await agent.click()
    const writer = page.getByRole('option', { name: /撰稿人/ })
    await writer.waitFor()
    await page.screenshot({ path: path.join(output, variant.name + '-agent-picker.png'), animations: 'disabled' })
    const search = sessionDialog.getByPlaceholder('搜索 Agent…')
    const iconGap = await search.evaluate(input => {
      const style = getComputedStyle(input)
      const start = input.getBoundingClientRect().left + parseFloat(style.borderLeftWidth) + parseFloat(style.paddingLeft)
      return start - input.parentElement.querySelector('.sl-select__search-icon').getBoundingClientRect().right
    })
    assert.ok(iconGap >= 4, `Agent search text must clear the icon, gap = ${iconGap}px`)
    await search.fill('撰稿')
    assert.equal(await sessionDialog.getByRole('option').count(), 1)
    const clear = sessionDialog.getByRole('button', { name: '清空搜索' })
    const clearGap = await search.evaluate(input => {
      const style = getComputedStyle(input)
      const end = input.getBoundingClientRect().right - parseFloat(style.borderRightWidth) - parseFloat(style.paddingRight)
      return input.parentElement.querySelector('.sl-select__search-clear').getBoundingClientRect().left - end
    })
    assert.ok(clearGap >= 3, `Agent search text must clear the reset button, gap = ${clearGap}px`)
    await clear.click()
    assert.equal(await search.inputValue(), '')
    assert.equal(await sessionDialog.getByRole('option').count(), peers.length)
    await writer.click()
    await sessionDialog.getByText(/正在回复/).waitFor()
    assert.match(await agent.innerText(), /小R/)
    rejectChange = false
    await agent.click()
    await writer.click()
    await agent.getByText('撰稿人').waitFor()
    await page.keyboard.press('Escape')
    await sessionDialog.waitFor({ state: 'hidden' })
    assert.deepEqual(agentChanges, [{ id: 's2', agentId: 'writer' }])
    assert.equal(await projectHeadingBtn.locator('strong').textContent(), 'rukksh')
    assert.equal(await composer.inputValue(), '待发送的项目草稿')
    assert.match(await composer.getAttribute('placeholder'), /撰稿人/)
    assert.equal(await page.evaluate(() => localStorage.getItem('rukksh.agent.lastSession')), 's2')
    await main.getByText('这是「完善简历中的 rukksh 项目」的回复内容。', { exact: true }).waitFor()
    await projectHeadingBtn.click()
    await agent.click()
    await page.getByRole('option', { name: /小R/ }).click()
    await agent.getByText('小R').waitFor()
    assert.deepEqual(agentChanges.at(-1), { id: 's2', agentId: '' })
    await page.keyboard.press('Escape')

    // 7. Hover action: start a new session directly inside project 'astro-bear' -> right header shows 'astro-bear' / '新对话'.
    await ensureSidebarOpen()
    const astroRow = side.locator('.sl-projnav__project-row', { hasText: 'astro-bear' })
    await astroRow.hover()
    await side.getByRole('button', { name: '在项目 astro-bear 中新建会话', exact: true }).click()
    assert.equal(await projectHeadingBtn.locator('strong').textContent(), 'astro-bear')
    assert.equal(await projectHeadingBtn.locator('small').textContent(), '新对话')
    await main.locator('.sl-chat__welcome').waitFor({ state: 'visible' })

    await composer.fill('项目中的首轮提问')
    await projectHeadingBtn.click()
    await agent.click()
    await writer.click()
    await agent.getByText('撰稿人').waitFor()
    await page.keyboard.press('Escape')
    assert.equal(await composer.inputValue(), '项目中的首轮提问')
    assert.equal(await projectHeadingBtn.locator('strong').textContent(), 'astro-bear')
    assert.equal(agentChanges.length, 2)
    const sent = page.waitForRequest('**/api/chat/stream')
    await main.getByRole('button', { name: '发送消息', exact: true }).click()
    await sent
    assert.deepEqual(createdSessions.at(-1), { projectId: 'p-astro', memoryOff: false })
    assert.equal(agentChanges.at(-1).agentId, 'writer')
    await main.getByText('收到', { exact: true }).waitFor()

    // Click top sidebar '新会话' button -> resets to unbound new conversation ('未绑定项目').
    await ensureSidebarOpen()
    await side.getByRole('button', { name: '新会话', exact: true }).click()
    assert.equal(await projectHeadingBtn.locator('strong').textContent(), '未绑定项目')
    assert.equal(await projectHeadingBtn.locator('small').textContent(), '新对话')

    // 8. Create a new project from the Project View sidebar.
    await ensureSidebarOpen()
    await side.getByRole('button', { name: '新建项目', exact: true }).click()
    const createProjDialog = page.locator('#rukksh-home-create-project')
    await createProjDialog.waitFor({ state: 'visible' })
    await createProjDialog.getByLabel('项目名称').fill('nova-core')
    await createProjDialog.getByRole('button', { name: '创建项目', exact: true }).click()
    await createProjDialog.waitFor({ state: 'hidden' })
    assert.equal(createdProjects.length, 1)
    assert.equal(createdProjects[0].name, 'nova-core')
    assert.equal(await projectHeadingBtn.locator('strong').textContent(), 'nova-core')

    // 9. Reload page -> Project View persists across reload!
    await page.reload()
    await main.locator('.sl-chat__project-heading').waitFor({ state: 'visible' })
    assert.equal(await headTools.getByRole('button', { name: '历史对话', exact: true }).count(), 0)
    await ensureSidebarOpen()
    await side.getByRole('button', { name: '新会话', exact: true }).waitFor({ state: 'visible' })
    assert.ok(await side.locator('.sl-projnav__project', { hasText: 'nova-core' }).isVisible())

    // 10. Switch back to Agent View -> restores Agent sidebar, Agent header button, and 历史对话 (with theme button still rightmost).
    await side.getByRole('button', { name: '切换视图', exact: true }).click()
    await side.getByRole('menuitemradio', { name: 'Agent 视图' }).click()
    assert.equal(await page.evaluate(() => localStorage.getItem('rukksh.sidebar.view')), 'agent')
    await side.locator('.sl-agents__primary').waitFor({ state: 'visible' })
    if (narrow) {
      await side.getByRole('button', { name: '收起会话列表', exact: true }).click()
    }
    await headTools.getByRole('button', { name: '历史对话', exact: true }).waitFor({ state: 'visible' })
    await main.locator('.sl-chat__agent-heading strong', { hasText: '小R' }).waitFor({ state: 'visible' })

    // Verify no horizontal overflow on narrow and desktop viewports.
    assert.ok(await main.evaluate(el => el.scrollWidth <= el.clientWidth + 1), `${variant.name}: main horizontal overflow`)
    assert.deepEqual(errors, [])
    await context.close()
    console.log(variant.name, 'sidebar view switcher, Codex project view, project heading & theme button order passed')
  }
} finally {
  await browser.close()
}
