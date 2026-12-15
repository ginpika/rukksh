import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const dist = path.resolve(process.env.RUKKSH_FRONTEND_DIST || path.join(frontend, 'dist'))
const output = path.resolve(frontend, '../backend/target/ui-review-round1')
await fs.mkdir(output, { recursive: true })
const require = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))
const { chromium } = require('playwright')

const peers = [
  { id: 'builtin', sort: 0, name: 'Rukksh 核心', builtin: true, terminals: [], modelId: 'm1', avatar: null, note: '主助手', role: '主控', roleColor: '#1f883d', executionKind: 'CHAT' },
  { id: 'analyst', sort: 1, name: '研究员', builtin: false, terminals: [], modelId: 'm2', avatar: null, note: '负责架构与视觉评审', role: '研究', roleColor: '#0969da', executionKind: 'CHAT' },
  { id: 'coder', sort: 2, name: '工程师', builtin: false, terminals: [], modelId: 'm1', avatar: null, note: '前端与全栈实现', role: '研发', roleColor: '#8250df', executionKind: 'CODING' },
]
const models = [
  { id: 'm1', name: 'Gemini 4 Neon', baseUrl: 'https://generativelanguage.googleapis.com/v1beta', apiKey: 'AIza-test-1234', model: 'gemini-4-neon', apiFormat: 'google-ai', contextWindow: 1048576, maxOutputTokens: 65536, reasoningEfforts: ['low', 'medium', 'high', 'xhigh'], builtin: false },
  { id: 'm2', name: 'DeepSeek Reasoner', baseUrl: 'https://api.deepseek.com/v1', apiKey: 'sk-test-5678', model: 'deepseek-reasoner', apiFormat: 'openai', contextWindow: 128000, maxOutputTokens: 16384, reasoningEfforts: ['low', 'high'], builtin: false },
]
const project = { id: 'proj1', name: 'Rukksh UI 重构', status: 'active', kind: 'software', note: '第一轮 UI 全面打磨', createdAt: Date.now() - 86400000, updatedAt: Date.now() }
const group = {
  id: 'g1', title: 'UI 评审工作群', projectId: 'proj1', modelId: null, routingMode: 'auto',
  memberIds: ['builtin', 'analyst', 'coder'],
  members: [
    { id: 'builtin', name: 'Rukksh 核心', avatar: null, role: '主控', roleColor: '#1f883d', modelId: 'm1' },
    { id: 'analyst', name: '研究员', avatar: null, role: '研究', roleColor: '#0969da', modelId: 'm2' },
    { id: 'coder', name: '工程师', avatar: null, role: '研发', roleColor: '#8250df', modelId: 'm1' },
  ],
  messageCount: 2, compacted: false, memoryOff: false, running: false,
  createdAt: new Date(Date.now() - 3600000).toISOString(),
  updatedAt: new Date().toISOString(),
  lastMessageAt: new Date().toISOString(),
  lastPreview: '全部 20 处原生下拉框已替换为自定义组件。',
}

async function setupRoutes(context, errors) {
  await context.route('**/*', async route => {
    const req = route.request()
    const url = new URL(req.url())
    const p = url.pathname
    if (url.origin !== 'http://ui-review.test') return route.abort()
    if (!p.startsWith('/api/')) {
      const file = path.resolve(dist, p === '/' ? 'index.html' : '.' + p)
      if (!file.startsWith(dist + path.sep)) return route.abort()
      try { return await route.fulfill({ path: file }) } catch { return route.fulfill({ status: 404, body: '' }) }
    }
    const json = data => route.fulfill({ json: data })
    if (p === '/api/auth/me') return json({ id: 'u1', username: 'yuzhou', nickname: '于舟', role: 'admin' })
    if (p === '/api/health') return json({ status: 'ok' })
    if (p === '/api/events/stream' || p === '/api/system/stream' || p === '/api/web/browser/stream') {
      return route.fulfill({ contentType: 'text/event-stream', body: ': keepalive\n\n' })
    }
    if (p === '/api/web/browser/live') return json([])
    if (p === '/api/settings') return json({
      models, defaultModelId: 'm1',
      embedding: { mode: 'llm', llmModelId: 'm1', model: 'text-embedding-3-small' },
      rerank: { mode: 'off', llmModelId: 'm1', model: '' },
    })
    if (p.endsWith('/balance')) return json({
      status: 'ok',
      available: true,
      checkedAt: Date.now(),
      balances: [{ currency: 'CNY', totalBalance: '128.50', grantedBalance: '0.00', toppedUpBalance: '128.50' }],
    })
    if (p === '/api/settings/deployment') return json([
      { key: 'WEB_SEARCH_MODE', group: 'server', label: '网页搜索模式', hint: '选择默认搜索策略', type: 'choice', choices: ['auto', 'deepseek', 'off'], min: null, max: null, active: 'auto', saved: 'auto', fallback: 'auto', source: 'saved', editable: true, resettable: true, pendingRestart: false },
      { key: 'AUTO_MEMORY', group: 'memory', label: '自动记忆抽取', hint: '对话结束后自动提炼事实', type: 'boolean', choices: [], min: null, max: null, active: 'true', saved: 'true', fallback: 'true', source: 'saved', editable: true, resettable: false, pendingRestart: false },
    ])
    if (p === '/api/settings/tts') return json({ endpoints: [], profiles: [], defaultProfileId: null })
    if (p === '/api/settings/comfyui') return json({ endpoints: [], profiles: [], defaultProfileId: null })
    if (p === '/api/settings/deepseek-web') return json({ baseUrl: 'https://api.deepseek.com', hasApiKey: false, fastEnabled: false, ragEnabled: false, fetchEnabled: false, count: 10, timeoutSeconds: 15 })
    if (p === '/api/agents/peers') return json(peers)
    if (p === '/api/agents/working') return json(['analyst'])
    if (p === '/api/sessions') return json([{ id: 's1', title: '第一轮 UI Review', generating: false, updatedAt: new Date().toISOString(), projectId: 'proj1' }])
    if (p === '/api/sessions/previews') return json({ s1: '全部下拉框与暗色模式已统一升级。' })
    if (p === '/api/sessions/s1/messages') return json([
      { id: 1, role: 'user', content: '看看第一轮 UI Review 的效果。' },
      { id: 2, role: 'assistant', content: '已完成全站 UI 审查与美化：\n\n```\nconst status = "zero-native-selects";\n```\n\n| 检查项 | 结果 |\n| --- | --- |\n| 原生 select | 0 处 |\n| 暗色模式 | 全量对齐 |' },
    ])
    if (p.endsWith('/scenes')) return json({ active: null, resumable: [], forkOverride: null, forkEnabled: true })
    if (p.endsWith('/todos')) return json([])
    if (p.endsWith('/live')) return json({ running: false, content: '', trace: [] })
    if (p === '/api/groups') return json([group])
    if (p === '/api/groups/g1/messages') return json([
      { id: 10, role: 'user', content: '核对群聊顶栏的调度下拉框与停止按钮对比度', createdAt: new Date().toISOString() },
      { id: 11, role: 'assistant', agentId: 'analyst', agentName: '研究员', roleLabel: '研究', roleColor: '#0969da', content: '调度菜单已升级为带描述的自定义下拉框。', createdAt: new Date().toISOString() },
    ])
    if (p === '/api/projects') return json([project])
    if (p === '/api/projects/workspace-bindings') return json([])
    if (p === '/api/projects/workspaces') return json([
      { id: 'ws1', name: '本地开发目录', kind: 'local', enabled: true, workdir: '/Users/yuzhou/rukksh' },
      { id: 'ws2', name: '测试容器', kind: 'docker', enabled: true, workdir: '/workspace' },
    ])
    if (p === '/api/todos/projects') return json([{ projectId: 'proj1', spentMillis: 5400000, doingCount: 2, completedCount: 5, droppedCount: 0, openCount: 3 }])
    if (p === '/api/memory/items') return json([
      { id: 1, domain: 'USER_PROFILE', layer: 'L2', scope: 'preference', owner: 'AGENT', agentId: 'builtin', title: '界面审美偏好', body: '偏好克制统一的自定义控件和清晰暗色层次。', status: 'active', pinned: true, version: 1, updatedAt: Date.now() },
    ])
    if (p === '/api/memory/shared') return json([])
    if (p.startsWith('/api/memory/galaxy/work')) return json([
      { id: 'w1', title: '验证下拉框统一', kind: 'task', state: 'OPEN', agentId: 'builtin', updatedAt: Date.now() },
    ])
    if (p.startsWith('/api/memory/topology')) return json({ nodes: [], edges: [] })
    if (p.startsWith('/api/memory/autonomy/')) return json({
      policy: { mode: 'review', dailyLimit: 12, dailyTokens: 100000, dailyCost: 5 },
      lessons: [], beats: [], excluded: [], available: false, uncertain: [],
    })
    if (p.startsWith('/api/graph/anchors') || p.startsWith('/api/graph/neighbors')) return json({
      nodes: [
        { id: '1', name: 'Rukksh', type: 'PROJECT', props: [{ k: '状态', v: '活跃', t: 'text' }], createdAt: Date.now(), updatedAt: Date.now() },
        { id: '2', name: '设计令牌', type: 'CONCEPT', props: [], createdAt: Date.now(), updatedAt: Date.now() },
      ],
      edges: [{ id: 'e1', from: '1', to: '2', predicate: '包含', props: [] }],
    })
    if (p.startsWith('/api/graph/entities')) return json([{ id: '1', name: 'Rukksh', type: 'PROJECT' }, { id: '2', name: '设计令牌', type: 'CONCEPT' }])
    if (p === '/api/web/snapshots/snap1') return json({
      id: 'snap1', url: 'https://example.com/ui-guide', title: 'UI 规范暗色阅读示例',
      rationale: '验证暗色模式离线正文阅读背景与对比度', summary: '暗色模式下应呈现深炭黑底色与高对比排版。',
      sourceHtml: '<p>这是一段离线正文内容，支持<code>代码块</code>与信息卡片。</p><pre><code>color-scheme: dark;</code></pre>',
      claims: [{ kind: 'fact', text: 'SnapshotReader 已监听 data-scheme 并注入暗色变量。', evidence: [] }],
      warnings: [], enabled: true, indexStatus: 'indexed', capturedAt: Date.now(), contentHash: 'abc123',
    })
    if (p === '/api/web/snapshots/snap1/images') return json({ imageCount: 0, totalOccurrences: 0, totalBytes: 0, duplicateCount: 0, skippedCount: 0, images: [], sources: [] })
    if (p.endsWith('/prompts')) return json({ categories: [] })
    if (p.endsWith('/tts')) return json({ profileId: null })
    if (p.endsWith('/anchor')) return json({ anchor: null, graph: { nodes: [], edges: [] } })
    return json([])
  })
}

const browser = await chromium.launch({ channel: 'chrome', headless: true })
const errors = []

try {
  for (const scheme of ['light', 'dark']) {
    const context = await browser.newContext({ viewport: { width: 1440, height: 920 } })
    await context.addInitScript(mode => {
      if (window !== window.top) return
      localStorage.setItem('rukksh.theme.v4', JSON.stringify({
        v: 4, themeId: 'old', schemeMode: mode, override: { seed: {} }, mono: { sidebar: false, hideChrome: false },
      }))
    }, scheme)
    await setupRoutes(context, errors)
    const page = await context.newPage()
    page.setDefaultTimeout(10000)
    page.on('pageerror', e => errors.push(`${scheme}: ${e.message}`))
    page.on('dialog', d => { errors.push(`${scheme}: Unexpected browser dialog: ${d.message()}`); void d.dismiss() })

    // 1. Home + sleek 临时 pill toggle + open ModelPicker & EmojiPicker Select
    await page.goto('http://ui-review.test/#/')
    await page.locator('main.sl-chat__main').waitFor()
    assert.equal(await page.locator('select').count(), 0, 'Home must have 0 native selects')
    const tempToggle = page.locator('main.sl-chat__main').getByRole('checkbox', { name: '临时' })
    await tempToggle.check()
    assert.equal(await tempToggle.isChecked(), true)
    const composer = page.locator('.sl-chat__composer textarea')
    await composer.click()
    const focusStyle = await composer.evaluate(el => {
      const cs = getComputedStyle(el)
      return { outlineStyle: cs.outlineStyle, boxShadow: cs.boxShadow }
    })
    assert.equal(focusStyle.outlineStyle, 'none', 'Focused composer textarea must not draw an inner outline')
    assert.equal(focusStyle.boxShadow, 'none', 'Focused composer textarea must not draw an inner box-shadow')
    await page.screenshot({ path: path.join(output, `01-home-temp-${scheme}.png`), animations: 'disabled' })
    await tempToggle.uncheck()

    // Open SessionPanel dialog and open custom Select inside top-layer dialog
    await page.getByRole('button', { name: '对话管理' }).click()
    const sessionDlg = page.getByRole('dialog', { name: '对话管理' })
    await sessionDlg.waitFor()
    assert.equal(await sessionDlg.locator('select').count(), 0, 'SessionPanel must have 0 native selects')
    await sessionDlg.getByRole('combobox', { name: '所属项目', exact: true }).click()
    const projListbox = page.getByRole('listbox', { name: '所属项目', exact: true })
    await projListbox.waitFor()
    assert.equal(await projListbox.isVisible(), true)
    if (scheme === 'dark') {
      await page.screenshot({ path: path.join(output, '02-session-select-dark.png'), animations: 'disabled' })
    }
    await page.keyboard.press('Escape')
    await page.keyboard.press('Escape')

    // 2. Group Chat + custom routing Select with hints open
    await page.locator('.sl-agents__peer', { hasText: 'UI 评审工作群' }).click()
    const routingCombo = page.getByRole('combobox', { name: '发言调度策略', exact: true })
    await routingCombo.waitFor()
    assert.equal(await page.locator('select').count(), 0, 'GroupChat must have 0 native selects')
    await routingCombo.click()
    await page.getByRole('listbox', { name: '发言调度策略', exact: true }).waitFor()
    await page.screenshot({ path: path.join(output, `03-group-routing-select-${scheme}.png`), animations: 'disabled' })
    await page.keyboard.press('Escape')

    // 3. Settings -> custom ConfirmDialog on Delete + Deployment custom Select
    await page.goto('http://ui-review.test/#/settings')
    await page.getByRole('button', { name: '删除', exact: true }).first().click()
    const delConfirm = page.getByRole('alertdialog')
    await delConfirm.waitFor()
    if (scheme === 'dark') {
      await page.screenshot({ path: path.join(output, '04-settings-confirm-dark.png'), animations: 'disabled' })
    }
    await delConfirm.getByRole('button', { name: '取消', exact: true }).click()
    await page.getByRole('tab', { name: '部署', exact: true }).click()
    const deployCombo = page.getByRole('combobox', { name: '网页搜索模式', exact: true })
    await deployCombo.waitFor()
    assert.equal(await page.locator('select').count(), 0, 'Settings Deployment must have 0 native selects')
    await deployCombo.click()
    await page.getByRole('listbox', { name: '网页搜索模式', exact: true }).waitFor()
    if (scheme === 'light') {
      await page.screenshot({ path: path.join(output, '04-settings-deploy-select-light.png'), animations: 'disabled' })
    }
    await page.keyboard.press('Escape')

    // 4. Knowledge Graph -> custom predicate Select open
    await page.goto('http://ui-review.test/#/graph')
    const predCombo = page.getByRole('combobox', { name: '筛选关系谓词', exact: true })
    await predCombo.waitFor()
    assert.equal(await page.locator('select').count(), 0, 'Graph must have 0 native selects')
    await predCombo.click()
    await page.getByRole('listbox', { name: '筛选关系谓词', exact: true }).waitFor()
    if (scheme === 'dark') {
      await page.screenshot({ path: path.join(output, '05-graph-select-dark.png'), animations: 'disabled' })
    }
    await page.keyboard.press('Escape')

    // 5. Projects -> WorkspaceBindDialog solid background + custom Select
    await page.goto('http://ui-review.test/#/todos/projects?project=proj1')
    const bindBtn = page.getByRole('button', { name: /IDE/ })
    await bindBtn.waitFor()
    await bindBtn.click()
    const bindDlg = page.getByRole('dialog', { name: '绑定项目工作目录' })
    await bindDlg.waitFor()
    const cardBg = await bindDlg.locator('> div').evaluate(el => getComputedStyle(el).backgroundColor)
    assert.notEqual(cardBg, 'rgba(0, 0, 0, 0)', 'WorkspaceBindDialog must have a solid panel background')
    assert.equal(await bindDlg.locator('select').count(), 0, 'WorkspaceBindDialog must have 0 native selects')
    await bindDlg.getByRole('combobox', { name: '选择工作空间', exact: true }).click()
    await page.getByRole('listbox', { name: '选择工作空间', exact: true }).waitFor()
    await page.screenshot({ path: path.join(output, `06-project-bind-dialog-${scheme}.png`), animations: 'disabled' })
    await page.keyboard.press('Escape')
    await page.keyboard.press('Escape')

    // 6. AgentDetail -> Profile modal custom model Select + Autonomy tab polish
    await page.goto('http://ui-review.test/#/multi-agent/builtin')
    await page.getByRole('button', { name: '编辑资料', exact: true }).click()
    const profDlg = page.getByRole('dialog')
    await profDlg.waitFor()
    assert.equal(await profDlg.locator('select').count(), 0, 'ProfileDialog must have 0 native selects')
    await profDlg.getByRole('combobox', { name: '模型', exact: true }).click()
    await page.getByRole('listbox', { name: '模型', exact: true }).waitFor()
    if (scheme === 'dark') {
      await page.screenshot({ path: path.join(output, '07-agent-profile-select-dark.png'), animations: 'disabled' })
    }
    await page.keyboard.press('Escape')
    await page.keyboard.press('Escape')

    // 7. SnapshotReader -> dark mode iframe srcDoc theme + custom ConfirmDialog delete
    await page.goto('http://ui-review.test/#/snapshots/snap1')
    const iframe = page.locator('iframe[title*="离线正文"]')
    await iframe.waitFor()
    const srcDoc = await iframe.getAttribute('srcdoc')
    if (scheme === 'dark') {
      assert.match(srcDoc || '', /--bg:#101213/, 'SnapshotReader dark mode must inject dark palette')
      await page.screenshot({ path: path.join(output, '08-snapshot-reader-dark.png'), animations: 'disabled' })
    } else {
      assert.match(srcDoc || '', /--bg:#ffffff/, 'SnapshotReader light mode must inject light palette')
    }
    await page.getByRole('button', { name: '删除快照', exact: true }).click()
    await page.getByRole('alertdialog').waitFor()
    await page.getByRole('alertdialog').getByRole('button', { name: '取消', exact: true }).click()

    await context.close()
  }

  // 8. Narrow 390px mobile settings category custom Select check
  const mobileCtx = await browser.newContext({ viewport: { width: 390, height: 844 } })
  await mobileCtx.addInitScript(() => {
    if (window !== window.top) return
    localStorage.setItem('rukksh.theme.v4', JSON.stringify({
      v: 4, themeId: 'old', schemeMode: 'dark', override: { seed: {} }, mono: { sidebar: false, hideChrome: false },
    }))
  })
  await setupRoutes(mobileCtx, errors)
  const mobilePage = await mobileCtx.newPage()
  mobilePage.on('pageerror', e => errors.push(`mobile: ${e.message}`))
  await mobilePage.goto('http://ui-review.test/#/settings')
  const mobileCat = mobilePage.getByRole('combobox', { name: '设置分类', exact: true })
  await mobileCat.waitFor()
  assert.equal(await mobilePage.locator('select').count(), 0, 'Mobile Settings must have 0 native selects')
  await mobileCat.click()
  await mobilePage.getByRole('listbox', { name: '设置分类', exact: true }).waitFor()
  await mobilePage.screenshot({ path: path.join(output, '09-settings-mobile-select-dark.png'), animations: 'disabled' })
  await mobileCtx.close()

  assert.deepEqual(errors, [], `Unexpected page/dialog errors: ${errors.join('; ')}`)
  console.log('UI Review Round 1 visual & interactive regression suite passed! Output:', output)
} finally {
  await browser.close()
}
