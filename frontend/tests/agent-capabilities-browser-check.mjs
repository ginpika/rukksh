import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const dist = path.join(frontend, 'dist')
const output = path.resolve(frontend, '../backend/target/agent-capabilities-browser-check')
await fs.mkdir(output, { recursive: true })
const require = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))
const { chromium } = require('playwright')
const peers = ['builtin', 'member'].map((id, sort) => ({
  id, sort, name: ['核心助手', '专业成员'][sort], builtin: id !== 'member',
  terminals: id === 'member' ? ['one'] : [], modelId: null, avatar: null, note: null, role: null, roleColor: null,
  executionKind: 'CHAT',
}))
const targets = [{ id: 'one', name: '开发环境', kind: 'ssh', enabled: true }, { id: 'new', name: '新增环境', kind: 'docker', enabled: false }]
const recalls = [
  { id: 1, channel: 'memory', tool: 'memory_inject', source: 'chat', query: '项目交付偏好', result: '交付前核对改动、验证结果和待跟进事项。' },
  { id: 2, channel: 'vector', tool: 'search_vector_chunks', source: 'plan', query: '项目验收记录', result: '本周待审阅的工作项已汇总到项目记录。' },
].map(row => ({ ...row, agentId: 'builtin', createdAt: Date.UTC(2026, 10, 19, 2, 0), resultChars: row.result.length }))
const creates = [], saves = [], errors = []
let rejectProfileSave = false
let terminalRequests = 0
let gitInfo = { state: 'OK', branch: 'main', commit: 'a12b34cd', upstream: 'origin/main' }
let policy = { mode: 'review', dailyLimit: 12, dailyTokens: 100000, dailyCost: 5 }
const decisions = []
const browser = await chromium.launch({ channel: 'chrome', headless: true })
try {
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } })
  await context.addInitScript(() => {
    window.__RUKKSH_LOCAL_TOKEN__ = 'fixture-desktop-token'
    localStorage.setItem('rukksh.theme.v4', JSON.stringify({ v: 4, themeId: 'old', schemeMode: 'system', override: { seed: {} }, mono: { sidebar: false, hideChrome: false } }))
  })
  const page = await context.newPage()
  page.setDefaultTimeout(10000)
  page.on('pageerror', error => errors.push(error.message))
  await context.route('**/*', async route => {
    const req = route.request(), url = new URL(req.url())
    if (url.origin !== 'http://agent-capabilities.test') return route.abort()
    if (!url.pathname.startsWith('/api/')) {
      const file = path.resolve(dist, url.pathname === '/' ? 'index.html' : '.' + url.pathname)
      if (!file.startsWith(dist + path.sep)) return route.abort()
      try { return await route.fulfill({ path: file }) } catch { return route.fulfill({ status: 404, body: '' }) }
    }
    const json = value => route.fulfill({ json: value })
    if (url.pathname === '/api/auth/me') return json({ id: 'fixture', username: 'fixture', nickname: '验收用户', role: 'user' })
    if (url.pathname.endsWith('/events')) return route.fulfill({ contentType: 'text/event-stream', body: '' })
    if (url.pathname === '/api/sessions') return json([{ id: 'fixture-session', title: '聊天入口验收', generating: false }])
    if (url.pathname === '/api/memory/autonomy/builtin') {
      if (req.method() === 'PUT') return json(policy = req.postDataJSON())
      if (req.method() === 'POST') { decisions.push(req.postDataJSON()); return json({ updated: true }) }
      return json({ policy, lessons: [{ id: 1, status: decisions.length ? 'validated' : 'hypothesis',
        principle: '先验证输入文件', source_refs: '[{"ref":"task:9"}]', helped: 2, harmed: 0 }],
        beats: [], excluded: [], available: true, uncertain: [] })
    }
    if (url.pathname === '/api/settings') return json({ models: [], embedding: { mode: 'llm' }, rerank: { mode: 'off' } })
    if (url.pathname === '/api/terminal') {
      terminalRequests++
      return json({ targets })
    }
    if (url.pathname === '/api/agents/peers' && req.method() === 'POST') {
      const body = req.postDataJSON()
      creates.push(body)
      const created = { ...body, id: 'created', sort: peers.length, builtin: false, terminals: [], executionKind: 'CHAT' }
      peers.push(created)
      return json(created)
    }
    if (url.pathname === '/api/agents/peers') return json(peers)
    if (url.pathname === '/api/settings/tts') return json({ endpoints: [], profiles: [], defaultProfileId: null })
    if (url.pathname.endsWith('/tts')) return json({ profileId: null })
    if (url.pathname.endsWith('/heartbeat')) return json({ enabled: true, tickMs: 60000, content: '检查常驻职责的运行状态。', modelId: null })
    if (url.pathname.endsWith('/pulse')) return json({ heartbeats: [] })
    if (url.pathname.endsWith('/resources')) return json({ planUsage: [] })
    if (url.pathname === '/api/agents/builtin/plans') return json([{ id: 'weekly', name: '检查项目进度', enabled: true, intervalMs: 3600000, channels: ['silent'], tools: ['recall_memory'], content: '汇总项目中需要跟进的事项。' }])
    if (url.pathname === '/api/agents/builtin/rag-recalls') return json(recalls.filter(row => !url.searchParams.has('channel') || row.channel === url.searchParams.get('channel')))
    if (url.pathname.endsWith('/anchor')) return json({ anchor: null, graph: { nodes: [], edges: [] } })
    if (url.pathname === '/api/coding/capabilities') return json({ enabled: true, agent: peers.find(p => p.id === 'builtin') })
    if (url.pathname === '/api/coding/runs/profile') return json({
      id: 'profile', agentId: 'builtin', repositoryId: 'p1', prompt: '检查资料',
      status: 'COMPLETED', attempt: 1, createdAt: 1, updatedAt: 1,
    })
    if (url.pathname === '/api/coding/projects/p1/git') return json(gitInfo)
    if (url.pathname === '/api/coding/projects') return json([{ id: 'p1', name: '角色配置验收', workspaceId: 'one', workspaceName: '开发环境', directory: '.', rootPath: '/opt/workspace', kind: 'ssh', enabled: true }])
    if (url.pathname.endsWith('/files')) return json({ entries: [], path: '.' })
    if (url.pathname.endsWith('/prompts')) return json({ categories: [
      { key: 'chat', name: '对话', description: '用于这位智能体的日常对话。', contexts: [{
        key: 'chat', name: '系统提示词', description: '模型按以下顺序读取提示词。', runtime: [{ key: 'memory', name: '记忆与资料', description: '对话时按需填入。' }],
        parts: ['身份与职责', '上下文增强', '工具使用约定'].map((name, index) => {
          const peer = peers.find(p => p.id === url.pathname.split('/').at(-2))
          if (index || !peer) return { key: `prompt_${index}`, name, description: '', builtin: '示例提示词', builtinSource: 'code', versions: [] }
          return { key: 'identity', name, description: '', activeVersionId: null, versions: [],
            builtin: peer.builtin ? '主控体专属人格' : `你是智能体「${peer.name}」。`, builtinSource: peer.builtin ? 'env' : 'member' }
        }),
      }] },
      { key: 'skills', name: 'Skills · 状态化提示词', description: '进入编程任务时启用。', contexts: [{ key: 'ide', name: '编程任务', description: '普通聊天不加载。', parts: [{ key: 'coding_skill', name: '编程 Skill', description: '编程任务规程', builtin: '保留调查、实施、验证与交付规程。', builtinSource: 'code', versions: [] }], runtime: [] }] },
    ] })
    if (req.method() === 'PUT' && url.pathname.startsWith('/api/agents/peers/')) {
      const id = url.pathname.split('/').at(-1), body = req.postDataJSON()
      if (rejectProfileSave) {
        rejectProfileSave = false
        return route.fulfill({ status: 400, json: { message: '成员名字已被使用' } })
      }
      saves.push({ id, body }); Object.assign(peers.find(p => p.id === id), body)
      return json(peers.find(p => p.id === id))
    }
    return json([])
  })
  const open = async id => {
    await page.goto(`http://agent-capabilities.test/#/multi-agent/${id}`)
    await page.getByRole('heading', { name: peers.find(p => p.id === (id === 'builtin-coding' ? 'builtin' : id)).name, exact: true }).waitFor()
  }
  const mainTabs = page.getByRole('tablist', { name: '配置分类' })
  const memberTabs = ['提示词', '语音', '后台运行', '自主与经验', '图谱锚点', '编程任务']
  const editProfile = page.getByRole('button', { name: '编辑资料', exact: true })
  const profileDialog = page.getByRole('dialog', { name: '编辑成员资料' })
  const profileName = profileDialog.getByRole('textbox', { name: '名字' })
  const saveProfile = profileDialog.getByRole('button', { name: '保存资料', exact: true })
  await open('builtin')
  assert.deepEqual(await mainTabs.getByRole('tab').allTextContents(), memberTabs)
  await page.getByRole('heading', { name: '提示词与上下文' }).waitFor()
  assert.equal(await page.locator('.ad-profile, .ad-profile__toggle, .ad-layout').count(), 0)
  assert.equal(await page.getByRole('button', { name: '保存资料', exact: true }).count(), 0)
  assert.equal(await page.locator('.ad-main').evaluate(node => node.clientWidth >= document.querySelector('.ad-hero').clientWidth - 3), true)
  await editProfile.click()
  assert.equal(await profileDialog.evaluate(el => el.matches(':modal')), true)
  assert.equal(await profileName.evaluate(el => el === document.activeElement), true)
  assert.equal(await profileDialog.getByText('移出圆桌').count(), 0)
  await profileName.fill('取消后不应显示')
  assert.equal(await page.locator('.ad-hero h1').textContent(), '核心助手')
  await profileDialog.getByRole('button', { name: '取消' }).click()
  await profileDialog.waitFor({ state: 'detached' })
  assert.equal(await editProfile.evaluate(el => el === document.activeElement), true)
  await editProfile.click()
  assert.equal(await profileName.inputValue(), '核心助手')
  assert.equal(saves.length, 0)
  await profileName.fill(' ')
  await saveProfile.click()
  await profileDialog.getByRole('alert').filter({ hasText: '请填写成员名字' }).waitFor()
  await profileName.fill('核心助手')
  await saveProfile.click()
  await page.getByText('「核心助手」的资料已保存', { exact: true }).waitFor()
  await page.getByRole('button', { name: '关闭通知' }).click()
  assert.equal(Object.hasOwn(saves.at(-1).body, 'tools'), false)
  assert.equal(Object.hasOwn(saves.at(-1).body, 'terminals'), false)
  await mainTabs.getByRole('tab', { name: '自主与经验' }).click()
  await page.getByRole('radio', { name: /^主动/ }).check()
  await page.getByRole('button', { name: '保存策略' }).click()
  await page.getByText('已更新', { exact: true }).waitFor()
  assert.equal(policy.mode, 'active')
  await page.getByText('来源 task:9', { exact: true }).waitFor()
  const daily = page.getByRole('spinbutton', { name: '每天最多唤醒' })
  await daily.fill('1441')
  await page.getByRole('button', { name: '保存策略' }).click()
  assert.equal(await daily.evaluate(el => el.validity.rangeOverflow), true)
  await daily.fill('7')
  await page.getByRole('button', { name: '确认经验' }).click()
  await page.getByRole('button', { name: '设为核心原则' }).waitFor()
  assert.deepEqual(decisions, [{ action: 'approve', id: 1, note: '' }])
  assert.equal(await daily.inputValue(), '7')
  assert.equal(policy.dailyLimit, 12)
  await page.getByRole('button', { name:'纠正', exact:true }).click()
  const editor = page.getByRole('textbox',{name:/修改并确认经验/})
  await editor.fill('先核对本次输入文件')
  await page.getByRole('button',{name:'确认纠正'}).click()
  await editor.waitFor({state:'hidden'})
  assert.deepEqual(decisions.at(-1),{action:'correct',id:1,note:'先核对本次输入文件'})
  await page.getByRole('button',{name:'放弃修改'}).click()
  assert.equal(await daily.inputValue(),'12')
  const runtime = mainTabs.getByRole('tab', { name: '后台运行' })
  await runtime.click()
  const runtimeTabs = page.getByRole('tablist', { name: '后台运行' })
  assert.deepEqual(await runtimeTabs.getByRole('tab').allTextContents(), ['心跳', '常驻职责', '行动日志', 'RAG 召回'])
  await page.getByRole('heading', { name: '心跳', exact: true }).waitFor()
  await runtimeTabs.getByRole('tab', { name: '心跳', exact: true }).focus()
  await page.keyboard.press('End')
  await page.getByRole('heading', { name: 'RAG 召回', exact: true }).waitFor()
  assert.equal(await runtimeTabs.getByRole('tab', { name: 'RAG 召回' }).getAttribute('aria-selected'), 'true')
  await mainTabs.getByRole('tab', { name: '语音', exact: true }).click()
  await page.getByRole('heading', { name: '语音配置', exact: true }).waitFor()
  assert.equal(await runtimeTabs.count(), 0)
  await runtime.click()
  await page.getByRole('heading', { name: 'RAG 召回', exact: true }).waitFor()
  await page.getByText('项目交付偏好', { exact: true }).waitFor()
  await page.emulateMedia({ colorScheme: 'dark' })
  await page.locator('html[data-scheme=dark]').waitFor()
  await page.screenshot({ path: path.join(output, 'runtime-1440-dark.png'), fullPage: true })
  await editProfile.click()
  await page.screenshot({ path: path.join(output, 'edit-1440-dark.png'), fullPage: true })
  await profileDialog.getByRole('button', { name: '关闭编辑窗口' }).click()
  await page.getByText('项目交付偏好', { exact: true }).waitFor()
  await page.setViewportSize({ width: 320, height: 780 })
  for (const item of ['心跳', '常驻职责', '行动日志', 'RAG 召回']) {
    await runtimeTabs.getByRole('tab', { name: item }).click()
    if (item === '心跳') await page.getByRole('button', { name: '敲一次', exact: true }).waitFor()
    if (item === '常驻职责') await page.getByText('检查项目进度', { exact: true }).waitFor()
    if (item === 'RAG 召回') await page.getByText('项目交付偏好', { exact: true }).waitFor()
    assert.ok(await page.locator('.sl-page__main').evaluate(el => el.scrollWidth <= el.clientWidth + 1), `overflow on ${item}`)
  }
  await page.emulateMedia({ colorScheme: 'light' })
  await page.locator('html[data-scheme=light]').waitFor()
  await page.setViewportSize({ width: 1440, height: 1000 })
  await mainTabs.getByRole('tab', { name: '图谱锚点' }).click()
  await page.getByRole('button', { name: '新建图谱人格锚点' }).waitFor()
  await mainTabs.getByRole('tab', { name: '编程任务' }).click()
  await page.getByRole('heading', { name: '我的编码任务' }).waitFor()
  await mainTabs.getByRole('tab', { name: '提示词', exact: true }).click()
  await page.getByText('身份与职责', { exact: true }).waitFor()
  await page.getByText('内置 .env', { exact: true }).waitFor()
  await page.screenshot({ path: path.join(output, 'prompt-1440.png'), fullPage: true })
  await page.setViewportSize({ width: 390, height: 844 })
  await editProfile.click()
  await profileName.fill('Esc 放弃')
  assert.ok(await profileDialog.evaluate(el => el.scrollWidth <= el.clientWidth + 1 && el.getBoundingClientRect().bottom <= innerHeight))
  await page.screenshot({ path: path.join(output, 'edit-390.png'), fullPage: true })
  await page.keyboard.press('Escape')
  await profileDialog.waitFor({ state: 'detached' })
  await editProfile.click()
  assert.equal(await profileName.inputValue(), '核心助手')
  await profileDialog.getByRole('button', { name: '取消' }).click()
  assert.ok(await page.locator('.sl-page__main').evaluate(el => el.scrollWidth <= el.clientWidth + 1))
  await page.screenshot({ path: path.join(output, 'prompt-390.png'), fullPage: true })
  await page.setViewportSize({ width: 1440, height: 1000 })
  await open('member')
  await page.getByRole('button', { name: 'Skills · 状态化提示词', exact: true }).click()
  await page.getByText('编程 Skill', { exact: true }).waitFor()
  assert.deepEqual(await mainTabs.getByRole('tab').allTextContents(), memberTabs)
  await editProfile.click()
  await profileDialog.getByRole('button', { name: '移出圆桌' }).waitFor()
  await profileDialog.getByRole('textbox', { name: '角色', exact: true }).fill('验收员')
  const note = profileDialog.getByRole('textbox', { name: '备注', exact: true })
  await note.fill('负责验收工作')
  await page.screenshot({ path: path.join(output, 'edit-1440.png'), fullPage: true })
  await page.setViewportSize({ width: 320, height: 520 })
  assert.ok(await profileDialog.evaluate(el => {
    const scroll = el.querySelector('.ad-profile-dialog__scroll')
    const actions = el.querySelector('footer').getBoundingClientRect()
    return scroll.scrollHeight > scroll.clientHeight && scroll.scrollWidth <= scroll.clientWidth + 1
      && actions.bottom <= innerHeight && actions.right <= innerWidth
  }))
  await page.setViewportSize({ width: 1440, height: 1000 })
  rejectProfileSave = true
  await saveProfile.click()
  await profileDialog.getByRole('alert').filter({ hasText: '成员名字已被使用' }).waitFor()
  assert.equal(await note.inputValue(), '负责验收工作')
  await saveProfile.click()
  await page.getByText('「专业成员」的资料已保存', { exact: true }).waitFor()
  await page.locator('.ad-hero').getByText('验收员').waitFor()
  assert.equal(saves.at(-1).body.note, '负责验收工作')
  assert.equal(Object.hasOwn(saves.at(-1).body, 'tools'), false)
  assert.equal(Object.hasOwn(saves.at(-1).body, 'terminals'), false)
  assert.deepEqual(peers.find(peer => peer.id === 'member').terminals, ['one'])
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('http://agent-capabilities.test/#/multi-agent/new')
  await page.getByRole('heading', { name: '成员资料' }).waitFor()
  assert.equal(await mainTabs.count(), 0)
  await page.getByRole('textbox', { name: /^名字/ }).fill('新建验收成员')
  await page.getByRole('button', { name: '加入圆桌' }).click()
  await page.getByRole('heading', { name: '提示词与上下文' }).waitFor()
  assert.equal(new URL(page.url()).hash, '#/multi-agent/new')
  await page.getByRole('heading', { name: '新建验收成员', exact: true }).waitFor()
  const checkMemberIdentity = async name => {
    const identity = page.locator('.prompt-slot').filter({ hasText: '身份与职责' })
    await identity.getByText('成员默认身份', { exact: true }).waitFor()
    await identity.getByRole('button', { name: '查看提示词' }).click()
    const viewer = page.locator('.ui-float-window')
    await viewer.getByText('身份与职责 · 成员默认身份', { exact: true }).waitFor()
    assert.equal(await viewer.locator('textarea').inputValue(), `你是智能体「${name}」。`)
    await page.keyboard.press('Escape')
    await viewer.waitFor({ state: 'detached' })
  }
  await checkMemberIdentity('新建验收成员')
  assert.equal(Object.hasOwn(creates.at(-1), 'terminals'), false)
  assert.equal(Object.hasOwn(creates.at(-1), 'avatar'), false)
  const heroAvatar = page.locator('.ad-hero__identity > img')
  const assigned = await heroAvatar.getAttribute('src')
  assert.match(assigned, /^data:image\/svg\+xml,/)
  await editProfile.click()
  await profileName.fill('重命名验收成员')
  await profileDialog.locator('input[type=file]').setInputFiles(path.join(dist, 'icon-64x64.png'))
  await profileDialog.getByRole('button', { name: '移除', exact: true }).waitFor()
  await saveProfile.click()
  await page.getByRole('heading', { name: '重命名验收成员', exact: true }).waitFor()
  await checkMemberIdentity('重命名验收成员')
  assert.match(await heroAvatar.getAttribute('src'), /^data:image\/jpeg;base64,/)
  await editProfile.click()
  await profileDialog.getByRole('button', { name: '移除', exact: true }).click()
  assert.equal(await profileDialog.locator('.ad-avatar__button img').getAttribute('src'), assigned)
  await saveProfile.click()
  await profileDialog.waitFor({ state: 'detached' })
  assert.equal(await heroAvatar.getAttribute('src'), assigned)
  assert.equal(saves.at(-1).body.avatar, '')
  await page.setViewportSize({ width: 1440, height: 1000 })
  await open('builtin-coding')
  assert.deepEqual(await mainTabs.getByRole('tab').allTextContents(), memberTabs)
  assert.equal(terminalRequests, 0)

  await page.goto('http://agent-capabilities.test/#/')
  await page.getByRole('button', { name: '历史对话', exact: true }).click()
  await page.getByRole('button', { name: '聊天入口验收', exact: true }).click()
  const controls = page.getByRole('button', { name: '对话设置', exact: true })
  await controls.click()
  assert.equal(new URL(page.url()).hash, '#/')
  await page.getByRole('switch', { name: '高级模式' }).waitFor()
  await page.keyboard.press('Escape')
  assert.equal(await controls.getAttribute('aria-expanded'), 'false')

  // 新任务用成员选择器，已有任务才显示可点击的资料链接。
  const openTask = async () => {
    const url = 'http://agent-capabilities.test/#/coding?project=p1&run=profile'
    // 内部标签切换保留地址，重复打开同一深链需要重载。
    if (page.url() === url) await page.reload()
    else await page.goto(url)
  }
  await openTask()
  await page.getByRole('link', { name: '编辑核心助手的头像、名字与人设', exact: true }).click()
  await page.getByRole('heading', { name: '核心助手', exact: true }).waitFor()
  await page.getByRole('tab', { name: '提示词', exact: true }).click()
  await page.getByRole('button', { name: 'Skills · 状态化提示词', exact: true }).click()
  await page.getByText('编程 Skill', { exact: true }).waitFor()
  await page.getByText('普通聊天不加载。', { exact: true }).waitFor()
  await editProfile.click()
  await profileName.fill('牧濑红莉栖')
  await profileDialog.locator('input[type=file]').setInputFiles({ name: 'character.png', mimeType: 'image/png', buffer: Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aX1sAAAAASUVORK5CYII=', 'base64') })
  await page.getByRole('button', { name: '移除', exact: true }).waitFor()
  await saveProfile.click()
  await page.getByText('「牧濑红莉栖」的资料已保存', { exact: true }).waitFor()
  assert.equal(saves.at(-1).body.name, '牧濑红莉栖')
  assert.ok(saves.at(-1).body.avatar.startsWith('data:image/jpeg;base64,'))
  const savedAvatar = saves.at(-1).body.avatar
  await page.getByRole('link', { name: '编程工作台', exact: true }).click()
  const picker = page.getByRole('combobox', { name: '编程成员', exact: true })
  assert.equal(await picker.locator('img').getAttribute('src'), savedAvatar)
  await openTask()
  const profileLink = page.getByRole('link', { name: '编辑牧濑红莉栖的头像、名字与人设', exact: true })
  await profileLink.waitFor()
  assert.equal(await profileLink.locator('img').getAttribute('src'), savedAvatar)
  await page.reload()
  await profileLink.waitFor()
  assert.equal(await profileLink.locator('img').getAttribute('src'), savedAvatar)
  for (const width of [1440, 390]) {
    await page.setViewportSize({ width, height: 1000 })
    assert.ok(await profileLink.isVisible())
    const toolbar = page.locator('.coding-toolbar')
    await toolbar.getByRole('button', { name: '切换项目' }).waitFor()
    assert.equal(await toolbar.getByText('IDE', { exact: true }).count(), 0)
    await toolbar.getByText('/opt/workspace', { exact: true }).waitFor()
    await page.locator('.coding-statusbar').getByText('main · a12b34cd · origin/main', { exact: true }).waitFor()
    assert.doesNotMatch(await page.locator('.coding-statusbar').innerText(), /开发环境|workspace/)
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1), `profile overflow at ${width}px`)
    await page.screenshot({ path: path.join(output, `coding-profile-${width}.png`), animations: 'disabled' })
    const statusBox = await page.locator('.coding-git-status').boundingBox()
    assert.ok(statusBox && statusBox.y + statusBox.height <= 1001, `Git status outside viewport at ${width}px`)
  }
  const gitStatus = page.locator('.coding-git-status')
  gitInfo = { state: 'NONE' }
  await gitStatus.click()
  await gitStatus.getByText('非 Git 仓库').waitFor()
  gitInfo = { state: 'OK', branch: '', commit: 'a12b34cd', upstream: '' }
  await gitStatus.click()
  await gitStatus.getByText('分离 HEAD · a12b34cd').waitFor()
  // An explicit empty project opens the start page instead of the remembered project.
  await page.goto('http://agent-capabilities.test/#/coding?project=')
  await page.locator('.coding-picker-project').filter({ hasText: '角色配置验收' }).waitFor()
  await page.goto('http://agent-capabilities.test/#/coding?start=1')
  const ide = page.locator('.coding-page')
  for (const width of [390, 1440]) {
    await page.setViewportSize({ width, height: 1000 })
    await ide.getByRole('heading', { name: '打开文件夹', exact: true }).waitFor()
    const browse = ide.getByRole('button', { name: '打开目录', exact: true })
    await browse.waitFor()
    assert.equal(await ide.getByRole('alert').count(), 0)
    assert.equal(await ide.locator('.coding-toolbar, .coding-explorer').count(), 0)
    assert.equal(await ide.getByRole('button', { name: '打开文件夹', exact: true }).count(), 0)
    await browse.click()
    await ide.getByRole('heading', { name: '选择项目目录' }).waitFor()
    await ide.getByRole('button', { name: '收起目录选择' }).click()
    await page.screenshot({ path: path.join(output, `coding-start-${width}.png`) })
  }
  await ide.locator('.coding-picker-project').filter({ hasText: '角色配置验收' }).click()
  await ide.getByRole('button', { name: '切换项目', exact: true }).click()
  await ide.getByRole('button', { name: '打开文件夹', exact: true }).waitFor()
  await ide.getByRole('button', { name: '关闭打开文件夹标签页' }).click()
  assert.equal(new URL(page.url()).hash, '#/coding?start=1')
  const agentTab = ide.getByRole('button', { name: 'Agent 对话', exact: true })
  if (await agentTab.isVisible()) await agentTab.click()
  assert.equal(await picker.locator('img').getAttribute('src'), savedAvatar)
  await openTask()
  await profileLink.waitFor()
  assert.equal(await profileLink.locator('img').getAttribute('src'), savedAvatar)
  await profileLink.click()
  await editProfile.click()
  await page.getByRole('button', { name: '移除', exact: true }).click()
  await saveProfile.click()
  await page.getByText('「牧濑红莉栖」的资料已保存', { exact: true }).waitFor()
  assert.equal(saves.at(-1).body.avatar, '')
  await page.getByRole('link', { name: '编程工作台', exact: true }).click()
  assert.equal(await picker.locator('img').getAttribute('src'), '/icon-64x64.png')
  await openTask()
  await profileLink.waitFor()
  assert.equal(await profileLink.locator('img').getAttribute('src'), '/icon-64x64.png')
  assert.equal(await profileLink.locator('.coding-agent-name').textContent(), '牧濑红莉栖')
  assert.deepEqual(errors, [])
  console.log('Agent detail: current tabs, keyboard navigation, responsive layout, profile creation and coding profile flows passed.')
} finally {
  await browser.close()
}
