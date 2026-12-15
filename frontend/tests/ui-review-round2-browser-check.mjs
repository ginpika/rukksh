import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const dist = path.resolve(process.env.RUKKSH_FRONTEND_DIST || path.join(frontend, 'dist'))
const output = path.resolve(frontend, '../backend/target/ui-review-round2')
await fs.mkdir(output, { recursive: true })
const require = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))
const { chromium } = require('playwright')

const now = Date.parse('2026-10-16T06:25:00Z')
const dayStart = Date.parse('2026-10-15T16:00:00Z')
const dayEnd = dayStart + 86400000

const peers = [
  { id: 'builtin', sort: 0, name: 'Rukksh 核心', builtin: true, terminals: [], modelId: 'm1', avatar: null, note: '主助手，负责总控调度与日常协作', role: '主控', roleColor: '#1f883d', executionKind: 'CHAT' },
  { id: 'analyst', sort: 1, name: '研究员', builtin: false, terminals: [], modelId: 'm2', avatar: null, note: '负责架构分析、指标追踪与视觉审查', role: '研究', roleColor: '#0969da', executionKind: 'CHAT' },
  { id: 'coder', sort: 2, name: '工程师', builtin: false, terminals: [], modelId: 'm1', avatar: null, note: '前端设计系统与全栈实现', role: '研发', roleColor: '#8250df', executionKind: 'CODING' },
]

const models = [
  { id: 'm1', name: 'Gemini 4 Neon', baseUrl: 'https://generativelanguage.googleapis.com/v1beta', apiKey: 'AIza-test-1234', model: 'gemini-4-neon', apiFormat: 'google-ai', contextWindow: 1048576, maxOutputTokens: 65536, reasoningEfforts: ['low', 'medium', 'high', 'xhigh'], builtin: false },
  { id: 'm2', name: 'DeepSeek Reasoner', baseUrl: 'https://api.deepseek.com/v1', apiKey: 'sk-test-5678', model: 'deepseek-reasoner', apiFormat: 'openai', contextWindow: 128000, maxOutputTokens: 16384, reasoningEfforts: ['low', 'high'], builtin: false },
]

const project = {
  id: 'proj1', name: 'Rukksh UI 第二轮', status: 'active', kind: 'software',
  note: '自定义日期选择器、统一 Switch、暗色悬停修复与弹窗 Esc 防穿透',
  createdAt: now - 86400000, updatedAt: now,
}

const todoItems = [
  {
    id: 't1', title: '完成 DatePicker / MonthPicker / DateTimePicker 全站替换',
    note: '替换 Stats、Todos、MemoryWorkbench 共 10 处原生日期控件',
    projectId: 'proj1', projectName: project.name, projectStatus: 'active',
    state: 'doing', plannedOn: '2026-10-16', dueAt: Date.parse('2026-10-18T18:00:00+08:00'),
    createdAt: now - 86400000, updatedAt: now, firstStartedAt: now - 1500000,
    completedAt: null, closedAt: null, version: 1, spentMillis: 2400000,
  },
  {
    id: 't2', title: '统一全站滑动开关与危险确认弹窗',
    note: '消灭残留的原生 checkbox 与 window.confirm',
    projectId: 'proj1', projectName: project.name, projectStatus: 'active',
    state: 'done', plannedOn: '2026-10-15', dueAt: null,
    createdAt: now - 172800000, updatedAt: now - 3600000, firstStartedAt: now - 7200000,
    completedAt: now - 3600000, closedAt: now - 3600000, version: 2, spentMillis: 3600000,
  },
]

const terminalTargets = [
  {
    id: 'ws-local', name: '本机工作台', kind: 'local', enabled: true,
    workdir: '/Users/yuzhou/rukksh', timeoutMs: 30000, maxOutput: 65536,
    allowPatterns: ['^git status', '^npm test'], denyPatterns: ['rm -rf'], writePaths: ['/Users/yuzhou/rukksh'],
    dockerHost: null, hostWorkdir: null, image: null, container: null,
    sshHost: null, sshPort: null, sshUser: null, authKind: null, keyPath: null, hasSecret: false,
    note: '本地开发环境',
  },
  {
    id: 'ws-docker', name: '构建容器', kind: 'docker', enabled: true,
    workdir: '/workspace', timeoutMs: 60000, maxOutput: 65536,
    allowPatterns: [], denyPatterns: [], writePaths: [],
    dockerHost: null, hostWorkdir: '/Users/yuzhou/rukksh', image: 'ubuntu:24.04', container: 'rukksh-build',
    sshHost: null, sshPort: null, sshUser: null, authKind: null, keyPath: null, hasSecret: false,
    note: '用于隔离构建与测试',
  },
]

const systemTools = [
  {
    name: 'workspace_exec', description: '在受控工作空间中执行只读或构建命令',
    surfaces: ['CHAT', 'CODING'], writes: true, agentsMayCall: true, parallelizable: false,
    parameters: { properties: { command: { type: 'string', description: 'Shell 命令' } }, required: ['command'] },
  },
  {
    name: 'memory_search', description: '检索当前 Agent 可见范围内的长期记忆与经验',
    surfaces: ['CHAT', 'HEARTBEAT', 'PEER'], writes: false, agentsMayCall: true, parallelizable: true,
    parameters: { properties: { query: { type: 'string', description: '检索关键词' } }, required: ['query'] },
  },
  {
    name: 'admin_purge_audit', description: '仅供管理员清理历史审计记录',
    surfaces: ['SYSTEM'], writes: true, agentsMayCall: false, parallelizable: false,
    parameters: { properties: {}, required: [] },
  },
]

function buildStatsView(url) {
  const from = url.searchParams.get('from') || '2026-09-17'
  const to = url.searchParams.get('to') || '2026-10-16'
  const bucket = {
    key: 'chat', provider: 'https://generativelanguage.googleapis.com/v1beta', model: 'gemini-4-neon',
    promptTokens: 48200, completionTokens: 12600, totalTokens: 61800,
    calls: 18, unpricedCalls: 2,
    costs: [{ currency: 'USD', amount: 0.1425 }, { currency: 'CNY', amount: 1.02 }],
  }
  const daily = []
  for (let t = Date.parse(from + 'T00:00:00Z'); t <= Date.parse(to + 'T00:00:00Z'); t += 86400000) {
    const key = new Date(t).toISOString().slice(0, 10)
    const active = key === to || key === '2026-10-14'
    daily.push({
      ...bucket, key,
      promptTokens: active ? 24100 : 0, completionTokens: active ? 6300 : 0, totalTokens: active ? 30900 : 0,
      calls: active ? 9 : 0, unpricedCalls: active ? 1 : 0, costs: active ? [{ currency: 'USD', amount: 0.0712 }] : [],
    })
  }
  return {
    total: { ...bucket, reportedCalls: 14, estimatedCalls: 2, partialCalls: 2, unsuccessfulCalls: 1, cachedTokens: 9600, reasoningTokens: 4200 },
    bySource: [bucket],
    byModel: [{ ...bucket, key: `${bucket.provider}\n${bucket.model}` }],
    daily, from, to, days: daily.length, timeZone: 'Asia/Shanghai', today: '2026-10-16', generatedAt: now,
    sources: ['chat', 'coding'], models: [{ provider: bucket.provider, model: bucket.model }],
    recordingFailures: 0,
    prices: [{ id: 101, provider: bucket.provider, model: bucket.model, effectiveFrom: '2026-10-01', currency: 'USD', inputPerMillion: 1.25, outputPerMillion: 5.0, cachedPerMillion: 0.31 }],
    recentCalls: [
      { id: 1, createdAt: now - 60000, source: 'chat', provider: bucket.provider, model: bucket.model, promptTokens: 3200, completionTokens: 840, totalTokens: 4200, quality: 'reported', status: 'success', cachedTokens: 600, reasoningTokens: 160, currency: 'USD', cost: 0.0082 },
      { id: 2, createdAt: now - 120000, source: 'coding', provider: bucket.provider, model: bucket.model, promptTokens: 4100, completionTokens: 920, totalTokens: 5100, quality: 'estimated', status: 'success', cachedTokens: 0, reasoningTokens: 80, currency: 'USD', cost: 0.0097 },
      { id: 3, createdAt: now - 180000, source: 'chat', provider: bucket.provider, model: bucket.model, promptTokens: 1500, completionTokens: 200, totalTokens: 1700, quality: 'partial', status: 'interrupted', cachedTokens: 0, reasoningTokens: 0, currency: null, cost: null },
    ],
  }
}

async function setupRoutes(context) {
  await context.route('**/*', async route => {
    const req = route.request()
    const url = new URL(req.url())
    const p = url.pathname
    if (url.origin !== 'http://ui-r2.test') return route.abort()
    if (!p.startsWith('/api/')) {
      const file = path.resolve(dist, p === '/' ? 'index.html' : '.' + p)
      if (!file.startsWith(dist + path.sep)) return route.abort()
      try { return await route.fulfill({ path: file }) } catch { return route.fulfill({ status: 404, body: '' }) }
    }
    const json = data => route.fulfill({ json: data })
    if (p === '/api/auth/me') return json({ id: 'u1', username: 'yuzhou', nickname: '于舟', role: 'admin' })
    if (p === '/api/health') return json({ status: 'ok' })
    if (p.endsWith('/stream') || p.endsWith('/events')) return route.fulfill({ contentType: 'text/event-stream', body: ': keepalive\n\n' })
    if (p === '/api/web/browser/live') return json([])
    if (p === '/api/settings') return json({
      models, defaultModelId: 'm1',
      embedding: { mode: 'llm', llmModelId: 'm1', model: 'text-embedding-3-small' },
      rerank: { mode: 'off', llmModelId: 'm1', model: '' },
    })
    if (p.endsWith('/balance')) return json({
      status: 'ok', available: true, checkedAt: now,
      balances: [{ currency: 'CNY', totalBalance: '128.50', grantedBalance: '0.00', toppedUpBalance: '128.50' }],
    })
    if (p === '/api/settings/deployment') return json([
      { key: 'BROWSER_ALLOW_FAKE_IP', group: 'browser', label: '允许代理 Fake-IP 域名浏览', hint: '放行 TUN 代理映射至 198.18.0.0/15 的公网域名', type: 'boolean', choices: [], min: null, max: null, active: 'true', saved: 'true', fallback: 'true', source: 'saved', editable: true, resettable: false, pendingRestart: false },
      { key: 'TERMINAL_AUDIT_STDOUT', group: 'terminal', label: '审计记录保留命令输出摘要', hint: '关闭后仅保留退出码与耗时', type: 'boolean', choices: [], min: null, max: null, active: 'false', saved: 'false', fallback: 'false', source: 'saved', editable: true, resettable: false, pendingRestart: false },
      { key: 'WEB_SEARCH_MODE', group: 'server', label: '网页搜索策略', hint: '选择默认联网检索通道', type: 'choice', choices: ['auto', 'deepseek', 'off'], min: null, max: null, active: 'auto', saved: 'auto', fallback: 'auto', source: 'saved', editable: true, resettable: true, pendingRestart: false },
    ])
    if (p === '/api/settings/comfyui') return json({
      endpoints: [{ id: 'ce1', name: '本地 ComfyUI', baseUrl: 'http://127.0.0.1:8188', hasApiKey: false, enabled: true }],
      profiles: [],
      defaultProfileId: null,
    })
    if (p === '/api/settings/tts') return json({ endpoints: [], profiles: [], defaultProfileId: null })
    if (p === '/api/settings/deepseek-web') return json({ baseUrl: 'https://api.deepseek.com', hasApiKey: false, fastEnabled: true, ragEnabled: false, fetchEnabled: true, count: 10, timeoutSeconds: 15 })
    if (p === '/api/agents/peers') return json(peers)
    if (p === '/api/agents/working') return json(['analyst'])
    if (p === '/api/sessions') return json([{ id: 's1', title: '第二轮 UI Review', generating: false, updatedAt: new Date(now).toISOString(), projectId: 'proj1' }])
    if (p === '/api/sessions/previews') return json({ s1: '自定义日期选择器、统一 Switch 与暗色细节修复。' })
    if (p === '/api/sessions/s1/messages') return json([{ id: 1, role: 'user', content: '检查第二轮 UI Review 效果' }])
    if (p === '/api/groups') return json([])
    if (p === '/api/stats') return json(buildStatsView(url))
    if (p === '/api/projects') return json([project])
    if (p === '/api/projects/workspace-bindings') return json([])
    if (p === '/api/projects/workspaces') return json([
      { id: 'ws-local', name: '本机工作台', kind: 'local', enabled: true, workdir: '/Users/yuzhou/rukksh' },
      { id: 'ws-docker', name: '构建容器', kind: 'docker', enabled: true, workdir: '/workspace' },
    ])
    if (p === '/api/todos/overview') return json({
      today: '2026-10-16', zone: 'Asia/Shanghai', now, dayStart, dayEnd,
      items: todoItems, todayFocus: [], active: null, projects: [project], dayNote: { day: '2026-10-16', body: '', version: 0 },
    })
    if (p === '/api/todos/t1') return json({ item: todoItems[0], focus: [], events: [] })
    if (p === '/api/todos/review') return json({
      month: url.searchParams.get('month') || '2026-10', now, rangeStart: dayStart, rangeEnd: dayEnd,
      completedCount: 1, droppedCount: 0, spentMillis: 6000000, activeDays: 2,
      allocations: [{ todoId: 't1', title: todoItems[0].title, projectId: 'proj1', projectName: project.name, millis: 6000000 }],
      closed: [todoItems[1]], footprints: [], notes: [],
    })
    if (p === '/api/todos/projects') return json([{ ...project, openCount: 1, doingCount: 1, completedCount: 1, droppedCount: 0, spentMillis: 6000000 }])
    if (p === '/api/todos/day') return json({ day: '2026-10-16', zone: 'Asia/Shanghai', now, rangeStart: dayStart, rangeEnd: dayEnd, hours: [], focus: [], items: todoItems })
    if (p === '/api/terminal') return json({ targets: terminalTargets, localAvailable: true, localManageable: true })
    if (p.startsWith('/api/terminal/targets/') && p.endsWith('/files')) return json({ path: '.', entries: [{ name: 'frontend', dir: true, size: 0, modifiedAt: now }, { name: 'README.md', dir: false, size: 1024, modifiedAt: now }] })
    if (p.startsWith('/api/terminal/targets/') && p.endsWith('/shells')) return json([])
    if (p.startsWith('/api/terminal/commands')) return json([])
    if (p === '/api/system/pulse') return json({ heartbeats: [], recentRuns: [] })
    if (p === '/api/system/tools') return json(systemTools)
    if (p === '/api/prompts') return json({ categories: [] })
    return json([])
  })
}

async function assertZeroNativeControls(page, label) {
  const counts = await page.evaluate(() => ({
    selects: document.querySelectorAll('select').length,
    dates: document.querySelectorAll('input[type="date"], input[type="month"], input[type="datetime-local"]').length,
  }))
  assert.equal(counts.selects, 0, `${label}: expected 0 native <select>, got ${counts.selects}`)
  assert.equal(counts.dates, 0, `${label}: expected 0 native date/month/datetime-local inputs, got ${counts.dates}`)
}

const browser = await chromium.launch({ channel: 'chrome', headless: true })
const errors = []

try {
  for (const scheme of ['light', 'dark']) {
    const context = await browser.newContext({ viewport: { width: 1440, height: 920 }, timezoneId: 'Asia/Shanghai' })
    await context.addInitScript(mode => {
      if (window !== window.top) return
      localStorage.setItem('rukksh.theme.v4', JSON.stringify({
        v: 4, themeId: 'old', schemeMode: mode, override: { seed: {} }, mono: { sidebar: false, hideChrome: false },
      }))
    }, scheme)
    await setupRoutes(context)
    const page = await context.newPage()
    page.setDefaultTimeout(10000)
    await page.clock.setFixedTime(now)
    page.on('pageerror', e => errors.push(`${scheme}: ${e.message}`))
    page.on('dialog', d => { errors.push(`${scheme}: Unexpected native dialog: ${d.message()}`); void d.dismiss() })

    // 1. Stats -> custom DatePicker (Light & Dark) + PriceEditor ConfirmDialog
    await page.goto('http://ui-r2.test/#/stats')
    await page.locator('.usage-snapshot').waitFor()
    await page.getByRole('button', { name: '自定义日期', exact: true }).click()
    await assertZeroNativeControls(page, `Stats (${scheme})`)
    const startDate = page.getByLabel('开始日期', { exact: true })
    await startDate.click()
    await page.locator('.sl-date__popover').waitFor()
    // Ensure focused text input has no ugly inner outline/box-shadow
    const dateInputFocus = await startDate.evaluate(el => {
      const cs = getComputedStyle(el)
      return { outlineStyle: cs.outlineStyle, boxShadow: cs.boxShadow }
    })
    assert.equal(dateInputFocus.outlineStyle, 'none', 'DatePicker input must not draw an inner outline')
    assert.equal(dateInputFocus.boxShadow, 'none', 'DatePicker input must not draw an inner box-shadow')
    await page.screenshot({ path: path.join(output, `01-stats-datepicker-${scheme}.png`), animations: 'disabled' })
    // Press Esc once -> closes popover only, keeps Dashboard InternalWindow open!
    await page.keyboard.press('Escape')
    await page.locator('.sl-date__popover').waitFor({ state: 'detached' })
    assert.equal(await page.locator('[data-internal-window]').isVisible(), true, 'Esc on DatePicker popover must not close InternalWindow')

    // 2. Settings -> shared Switch in Deployment & ComfyUI delete ConfirmDialog
    await page.goto('http://ui-r2.test/#/settings')
    await page.getByRole('tab', { name: '部署', exact: true }).click()
    const switchEl = page.locator('#settings-deployment .sl-switch').first()
    await switchEl.waitFor()
    await assertZeroNativeControls(page, `Settings Deployment (${scheme})`)
    await page.screenshot({ path: path.join(output, `02-settings-switch-${scheme}.png`), animations: 'disabled' })
    if (scheme === 'dark') {
      await page.getByRole('tab', { name: 'ComfyUI 绘图', exact: true }).click()
      await page.getByRole('button', { name: '删除', exact: true }).first().click()
      const comfyDlg = page.getByRole('alertdialog')
      await comfyDlg.waitFor()
      await comfyDlg.getByRole('button', { name: '取消', exact: true }).click()
    }

    if (scheme === 'dark') {
      // 3. Todos -> MonthPicker in 复盘 + DateTimePicker in TodoEditor
      await page.goto('http://ui-r2.test/#/todos/tasks')
      await page.locator('.todo-capture input').waitFor()
      await assertZeroNativeControls(page, 'Todos tasks (dark)')
      await page.getByRole('tab', { name: '月度回顾', exact: true }).click()
      const monthInput = page.getByLabel('回顾月份', { exact: true })
      await monthInput.waitFor()
      await assertZeroNativeControls(page, 'Todos review (dark)')
      await monthInput.click()
      await page.locator('.sl-date__popover').waitFor()
      await page.screenshot({ path: path.join(output, '03-todos-monthpicker-dark.png'), animations: 'disabled' })
      await page.keyboard.press('Escape')

      // Open TodoEditor -> DateTimePicker
      await page.getByRole('tab', { name: /^今天/ }).click()
      await page.locator('.todo-item-title', { hasText: '完成 DatePicker' }).click()
      const dueInput = page.getByLabel('截止时间', { exact: true })
      await dueInput.waitFor()
      await assertZeroNativeControls(page, 'TodoEditor (dark)')
      await dueInput.click()
      await page.locator('.sl-date__popover').waitFor()
      await page.screenshot({ path: path.join(output, '04-todo-datetimepicker-dark.png'), animations: 'disabled' })
      await page.keyboard.press('Escape')
      await page.keyboard.press('Escape')

      // 4. MultiAgent -> tinted role badges + working dot
      await page.goto('http://ui-r2.test/#/multi-agent')
      await page.locator('.agent-roster__card').first().waitFor()
      await page.screenshot({ path: path.join(output, '05-multi-agent-dark.png'), animations: 'disabled' })

      // 5. Workspace -> primary button contrast, search clear, delete ConfirmDialog & Esc isolation
      await page.goto('http://ui-r2.test/#/workspace')
      await page.locator('.workspace-environments__list').waitFor()
      const primaryColor = await page.locator('.workspace-button--primary').first().evaluate(el => getComputedStyle(el).color)
      assert.notEqual(primaryColor, 'rgb(255, 255, 255)', 'Dark-mode Workspace primary button must not render white text on neon lime')
      await page.getByLabel('搜索环境', { exact: true }).fill('容器')
      await page.getByRole('button', { name: '清空搜索', exact: true }).click()
      assert.equal(await page.getByLabel('搜索环境', { exact: true }).inputValue(), '')
      await page.locator('.workspace-environments__list').getByRole('button', { name: /构建容器/ }).click()
      await page.getByRole('button', { name: /删除工作空间/ }).click()
      const wsConfirm = page.getByRole('alertdialog')
      await wsConfirm.waitFor()
      await page.screenshot({ path: path.join(output, '06-workspace-confirm-dark.png'), animations: 'disabled' })
      await page.keyboard.press('Escape')
      await wsConfirm.waitFor({ state: 'detached' })
      assert.equal(await page.locator('[data-internal-window]').isVisible(), true, 'Esc on Workspace ConfirmDialog must not close InternalWindow')

      // 6. Projects -> WorkspaceBindDialog Esc isolation inside InternalWindow
      await page.goto('http://ui-r2.test/#/todos/projects?project=proj1')
      await page.getByRole('button', { name: /绑定工作目录|IDE/ }).first().click()
      const bindDlg = page.getByRole('dialog', { name: '绑定项目工作目录' })
      await bindDlg.waitFor()
      await page.keyboard.press('Escape')
      await bindDlg.waitFor({ state: 'detached' })
      assert.equal(await page.locator('[data-internal-window]').isVisible(), true, 'Esc on WorkspaceBindDialog must not close InternalWindow')

      // 7. SystemPanel -> Tools tab semantic badges + filter clear
      await page.goto('http://ui-r2.test/#/system')
      await page.getByRole('button', { name: '工具', exact: true }).click()
      await page.locator('.sys-tools-search input').waitFor()
      await page.screenshot({ path: path.join(output, '07-system-tools-dark.png'), animations: 'disabled' })
      await page.locator('.sys-tools-search input').fill('workspace')
      assert.equal(await page.locator('.sys-entry').count(), 1)
      await page.locator('.sys-tools-search button[aria-label="清空筛选"]').click()
      assert.equal(await page.locator('.sys-entry').count(), 3)
    }

    // 8. Polished 404 Page (Light & Dark)
    await page.goto('http://ui-r2.test/#/this-route-does-not-exist')
    await page.getByRole('heading', { name: '页面不存在', exact: true }).waitFor()
    await page.screenshot({ path: path.join(output, `08-not-found-${scheme}.png`), animations: 'disabled' })

    await context.close()
  }

  // 9. Narrow 390px mobile DatePicker popover viewport clamping
  const mobileCtx = await browser.newContext({ viewport: { width: 390, height: 844 }, timezoneId: 'Asia/Shanghai' })
  await mobileCtx.addInitScript(() => {
    if (window !== window.top) return
    localStorage.setItem('rukksh.theme.v4', JSON.stringify({
      v: 4, themeId: 'old', schemeMode: 'dark', override: { seed: {} }, mono: { sidebar: false, hideChrome: false },
    }))
  })
  await setupRoutes(mobileCtx)
  const mobilePage = await mobileCtx.newPage()
  mobilePage.setDefaultTimeout(10000)
  await mobilePage.clock.setFixedTime(now)
  mobilePage.on('pageerror', e => errors.push(`mobile: ${e.message}`))
  await mobilePage.goto('http://ui-r2.test/#/stats')
  await mobilePage.locator('.usage-snapshot').waitFor()
  await mobilePage.getByRole('button', { name: '自定义日期', exact: true }).click()
  await mobilePage.getByLabel('开始日期', { exact: true }).click()
  const mobilePop = mobilePage.locator('.sl-date__popover')
  await mobilePop.waitFor()
  const popBox = await mobilePop.boundingBox()
  assert.ok(popBox && popBox.x >= 4 && popBox.x + popBox.width <= 386, `Mobile DatePicker popover clipped: ${JSON.stringify(popBox)}`)
  await mobilePage.screenshot({ path: path.join(output, '09-stats-datepicker-mobile-dark.png'), animations: 'disabled' })
  await mobileCtx.close()

  assert.deepEqual(errors, [], `Unexpected errors: ${errors.join('; ')}`)
  console.log('UI Review Round 2 visual & interactive regression suite passed! Output:', output)
} finally {
  await browser.close()
}
