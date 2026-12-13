import assert from 'node:assert/strict'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const dist = path.resolve(frontend, 'dist')
const { chromium } = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))('playwright')
const browser = await chromium.launch({ channel: 'chrome', headless: true })
const member = { id: 'builtin', name: '小助手', builtin: true, terminals: [], executionKind: 'CHAT' }
const groups = ['甲组', '乙组'].map((title,i) => ({ id: 'ab'[i], title, routingMode:'auto', memberIds:['builtin'],
  members:[member], messageCount:1, createdAt: Date.now(), running:false }))
const groupMessage = (sessionId,id,content) => ({ id,sessionId,role:'user',content,createdAt:Date.now() })
const history = { a:[groupMessage('a',1,'甲组原文')], b:[groupMessage('b',2,'乙组原文')] }
const sessions = [{ id:'home', title:'原会话', generating:false }]
const transcript = [{ id: 10, role:'user', content:'问题原文' }, { id: 11, role:'assistant', content:'原始回复' }]
const errors = [], actions = [], changes = []
const projects = [{ id: 'p', name: '测试项目', status: 'active' }, { id: 'other', name: '空项目', status: 'active' }]
Object.assign(groups[1], { projectId: 'p', modelId: 'env' })
const scenes = { active: null, resumable: [], forkOverride: null }
const memory = { id: 9, owner: 'USER', domain: 'USER_PROFILE', status: 'active', layer: 'L1',
  title: '全局规则', body: '测试规则原文', active: true, version: 2, createdAt: Date.now() }
let deleteConflict = true, previewMismatch = true
let stale, stream, hold = true
const page = await browser.newPage({ viewport: { width: 1400, height: 950 } })
page.setDefaultTimeout(6500)
page.on('pageerror', e => errors.push(e.message))
page.on('dialog', d => { actions.push(d.message()); return d.accept() })
await page.addInitScript(() => {
  window.__RUKKSH_LOCAL_TOKEN__ = 'fixture'
  localStorage.setItem('rukksh.agent.lastSession','home')
})
await page.route('**/*', async route => {
  const req = route.request(), url = new URL(req.url()), p = url.pathname
  if (url.origin !== 'http://conversation.test') return route.abort()
  if (!p.startsWith('/api/')) {
    const file = path.resolve(dist,p === '/' ? 'index.html' : '.' + p)
    if (!file.startsWith(dist + path.sep)) return route.abort()
    try { return await route.fulfill({ path:file }) } catch { return route.fulfill({ status:404 }) }
  }
  const json = value => route.fulfill({ json:value })
  if (p === '/api/auth/me') return json({ id:'fixture', username:'fixture', role:'admin' })
  if (p.endsWith('/events')) return route.fulfill({ contentType:'text/event-stream', body:'' })
  if (p === '/api/settings') return json({ models:[], defaultModelId:'env', embedding:{ mode:'llm' }, rerank:{ mode:'off' } })
  if (p === '/api/agents/peers') return json([member])
  if (p === '/api/projects') return json(projects)
  if (p === '/api/groups/b' && req.method() === 'PUT') {
    const body = req.postDataJSON()
    changes.push(body)
    for (const [key, value] of Object.entries(body)) if (value != null) groups[1][key] = value || null
    return json(groups[1])
  }
  if (p === '/api/groups/b/stream') return route.fulfill({ status:409, json:{ message:'已有发言' } })
  if (p.endsWith('/scenes') && req.method() === 'POST') {
    scenes.active = { id: 7, ...req.postDataJSON() }
    return json(scenes.active)
  }
  if (p.endsWith('/scenes/7/end')) {
    scenes.resumable = [scenes.active]
    scenes.active = null
    return json(scenes.resumable[0])
  }
  if (p.endsWith('/scenes/7/resume')) {
    scenes.active = scenes.resumable.pop()
    return json(scenes.active)
  }
  if (p.endsWith('/scenes')) return json(scenes)
  if (p.endsWith('/todos')) return json([{ seq:1, status:'in_progress', content:'待办事项一' }])
  if (p.endsWith('/compact')) { changes.push(req.postDataJSON()); return json({ compacted:true, compactedCount:4 }) }
  if (p === '/api/sessions/home/project') {
    const { projectId } = req.postDataJSON()
    sessions[0].projectId = projectId
    return json({ id:'home', projectId })
  }
  if (p === '/api/sessions/home' && req.method() === 'DELETE') {
    if (deleteConflict) return route.fulfill({ status:409, json:{ message:'正在生成' } })
    sessions.shift()
    return json({ sessionId:'home', removed:2 })
  }
  if (p === '/api/memory/items') return json([memory, { ...memory, id:10, agentId:'builtin', owner:'AGENT', layer:'L2', title:'私有经验' }])
  if (p === '/api/memory/items/10/promote') { changes.push(req.postDataJSON()); return json({ id:5 }) }
  if (p === '/api/memory/purge/preview') return json({ matched:1, active:1, userProfile:1, items:[previewMismatch ? { ...memory, version:3 } : memory] })
  if (p === '/api/memory/purge') { changes.push(req.postDataJSON()); return json({ changed:1 }) }
  if (p === '/api/groups' && req.method() === 'POST') {
    const body = req.postDataJSON()
    changes.push(body)
    const created = { id:'c', title: body.title || '新建群', routingMode: body.routingMode || 'auto',
      projectId: body.projectId || null, modelId: body.modelId || null, memoryOff: !!body.memoryOff,
      memberIds: body.memberIds || ['builtin'], members:[member], messageCount:0, createdAt: Date.now(), running:false }
    groups.unshift(created)
    history.c = []
    return json(created)
  }
  if (p === '/api/groups') return json(groups)
  if (p === '/api/groups/a/messages' && hold) { stale = route; return }
  if (p === '/api/groups/a/stream') { stream = route; return }
  if (p === '/api/groups/b/rewind') { actions.push(req.postDataJSON()); history.b = []; return json({removed:1}) }
  if (p.endsWith('/messages') && p.startsWith('/api/groups/')) return json(history[p.split('/')[3]])
  if (p === '/api/sessions' && req.method() === 'POST') {
    actions.push(req.postDataJSON())
    sessions.push({ id:'temporary', title:'临时', generating:false, memoryOff:true })
    return json(sessions.at(-1))
  }
  if (p === '/api/sessions') return json(sessions)
  if (p === '/api/sessions/home/branch') {
    actions.push(req.postDataJSON())
    sessions.push({ id:'branch', title:'分支副本', generating:false })
    return json(sessions.at(-1))
  }
  if (p === '/api/sessions/branch/rewind') { actions.push(req.postDataJSON()); return json({removed:2}) }
  if (p === '/api/memory/observation/answers/home/11') return json(['经验 #8 · 来源 task:12'])
  if (p.endsWith('/messages')) return json(actions.some(x => x.lastMessageId === 11) ? [] : transcript)
  if (p.endsWith('/config')) return json(sessions.at(-1))
  if (p.endsWith('/live')) return json({ running:false, content:'', trace:[] })
  if (p === '/api/chat/stream') return route.fulfill({ contentType:'text/event-stream', body:'event: done\ndata: {"success":true,"message":"完成"}\n\n' })
  return json([])
})
try {
  const open = name => page.locator('#rukksh-history').getByText(name, { exact:true }).first().click()
  const button = name => page.getByRole('button',{name,exact:true})
  const prompt = page.getByPlaceholder(/输入群聊消息/)

  // Verify Dashboard removed economy & group chat shortcuts, and legacy standalone routes 404.
  await page.goto('http://conversation.test/#/dashboard')
  await page.getByRole('heading', { name:'Dashboard', exact:true }).waitFor()
  assert.equal(await page.getByRole('link', { name:'经济', exact:true }).count(), 0)
  assert.equal(await page.getByRole('link', { name:'群聊', exact:true }).count(), 0)
  await page.goto('http://conversation.test/#/economy')
  await page.getByText(/404/).waitFor()
  await page.goto('http://conversation.test/#/groups')
  await page.getByText(/404/).waitFor()

  // Verify unified home sidebar (Agents + Groups) and "+" dual-card creation dialog.
  await page.goto('http://conversation.test/#/')
  await page.locator('#rukksh-history').getByText('甲组', { exact:true }).waitFor()
  await page.locator('#rukksh-history').getByText('乙组', { exact:true }).waitFor()
  await button('新建').click()
  const createDialog = page.locator('#rukksh-home-create')
  await createDialog.waitFor()
  const leftCard = createDialog.getByRole('link', { name:/创建新智能体/ })
  const rightCard = createDialog.getByRole('button', { name:/创建群聊/ })
  assert.equal(await leftCard.getAttribute('href'), '#/multi-agent/new')
  const leftBox = await leftCard.boundingBox()
  const rightBox = await rightCard.boundingBox()
  assert.ok(leftBox && rightBox && leftBox.x < rightBox.x, 'left card must be positioned left of right card')
  const shot = name => process.env.RUKKSH_SCREENSHOTS ? page.screenshot({path:path.join(process.env.RUKKSH_SCREENSHOTS, name + '.png')}) : null
  await shot('home-create-dialog')
  await rightCard.click()
  const newGroupDialog = page.getByRole('dialog', { name:'新建群聊' })
  await newGroupDialog.waitFor()
  await newGroupDialog.locator('#sl-gmodal-title').fill('测试新群')
  await button('保存').click()
  await newGroupDialog.waitFor({ state:'hidden' })
  await page.getByRole('heading', { name:'测试新群', exact:true }).waitFor()

  // Group history race, draft isolation, background SSE, and rewind inside home conversation.
  const waitFirst = page.waitForRequest('**/groups/a/messages?*')
  await open('甲组')
  await waitFirst
  await open('乙组')
  await page.getByText('乙组原文').waitFor()
  hold = false
  await stale.fulfill({ json:history.a })
  await prompt.fill('乙组草稿')
  assert.equal(await page.getByText('甲组原文').count(),0)
  await open('甲组')
  await page.getByText('甲组原文').waitFor()
  await prompt.fill('甲组追问')
  await button('回退重发').waitFor()
  const streaming = page.waitForRequest('**/groups/a/stream')
  await prompt.press('Enter')
  await streaming
  await open('乙组')
  await page.getByText('乙组原文').waitFor()
  assert.equal(await prompt.inputValue(),'乙组草稿')
  await stream.fulfill({ contentType:'text/event-stream',body:'event: user_message\ndata: '+JSON.stringify(groupMessage('a',3,'甲组追问'))+'\n\n' })
  await prompt.fill('')
  await button('回退重发').click()
  await button('回退重发').waitFor({state:'hidden'})
  await page.waitForFunction(() => document.querySelector('textarea')?.value === '乙组原文')
  assert.equal(await prompt.inputValue(),'乙组原文')
  assert.match(actions[0],/乙组.*1 条消息/)
  assert.deepEqual(actions[1],{messageId:2,lastMessageId:2})
  await shot('home-group-desktop')

  // Switch back to main Agent chat via sidebar and verify single-agent flows.
  await page.evaluate(() => { localStorage.removeItem('rukksh.agent.lastGroup'); localStorage.setItem('rukksh.agent.lastSession', 'home') })
  await page.goto('http://conversation.test/?chat=home#/')
  await button('回答依据').click()
  await page.getByText('经验 #8 · 来源 task:12').waitFor()
  await button('从这里分支').click()
  await page.getByText('分支副本',{exact:true}).first().waitFor()
  assert.deepEqual(actions.at(-1),{messageId:11})
  await button('回退重发').click()
  const input = page.locator('main textarea[placeholder]').last()
  await page.waitForFunction(() => document.querySelector('main textarea[placeholder]')?.value === '问题原文')
  assert.equal(actions.at(-1).lastMessageId,11)
  await input.fill('')
  await button('新对话').click()
  await page.getByRole('checkbox',{name:'临时'}).check()
  await input.fill('新的临时问题')
  const created = page.waitForResponse(r => r.url().endsWith('/api/sessions') && r.request().method() === 'POST')
  await input.press('Enter')
  await created
  assert.equal(actions.at(-1).memoryOff,true)
  // Unrelated groups must never become the target of a project deep link.
  await page.setViewportSize({width:375,height:812})
  await page.goto('http://conversation.test/?narrow#/?groupProject=other')
  await button('创建项目群聊').click()
  const groupDialog = page.getByRole('dialog')
  assert.equal(await groupDialog.getByLabel('所属项目').inputValue(), 'other')
  await page.keyboard.press('Escape')
  assert.equal(await prompt.isDisabled(), true)
  await button('展开会话列表').click()
  await open('乙组')
  await button('群设置').click()
  await groupDialog.getByLabel('所属项目').selectOption('')
  await groupDialog.getByLabel('默认兜底模型').selectOption('')
  await button('保存').click()
  await groupDialog.waitFor({state:'hidden'})
  assert.equal(changes.at(-1).projectId, '')
  assert.equal(changes.at(-1).modelId, '')
  await prompt.fill('未确认的草稿')
  const rejected = page.waitForResponse('**/groups/b/stream')
  await button('发送').click()
  await rejected
  await button('发送').waitFor()
  assert.equal(await prompt.inputValue(),'未确认的草稿')
  assert.ok(await page.locator('.sl-group').evaluate(el => el.scrollWidth <= el.clientWidth + 1))
  await shot('s2-group')
  await page.evaluate(() => { localStorage.removeItem('rukksh.agent.lastGroup'); localStorage.setItem('rukksh.agent.lastSession', 'home') })
  await page.goto('http://conversation.test/?manage#/')
  await button('对话管理').click()
  const panel = page.getByRole('dialog',{name:'对话管理'})
  await panel.getByText('待办事项一').waitFor()
  await panel.getByLabel('所属项目').selectOption('p')
  await button('应用').click()
  await panel.getByText('项目已更新').waitFor()
  assert.equal(sessions[0].projectId,'p')
  await panel.getByText('新建任务段或副本').click()
  await panel.getByLabel('任务名称').fill('校对')
  await button('开始任务段').click()
  await button('结束任务段').click()
  await button('恢复').click()
  await button('结束任务段').waitFor()
  assert.equal(scenes.active.name,'校对')
  await button('压缩上下文').click()
  await panel.getByText('已压缩 4 条早期消息').waitFor()
  assert.equal(changes.at(-1).keepTurns,2)
  assert.ok(await panel.evaluate(el => el.scrollWidth <= el.clientWidth + 1))
  await shot('s2-session')
  await button('删除对话').click()
  await button('确认删除对话').click()
  await panel.getByText(/对话状态已变化/).waitFor()
  assert.equal(await page.evaluate(() => localStorage.getItem('rukksh.agent.lastSession')), 'home')
  deleteConflict = false
  await button('确认删除对话').click()
  await panel.waitFor({state:'hidden'})
  assert.equal(await page.evaluate(() => localStorage.getItem('rukksh.agent.lastSession')), null)
  await button('对话管理').click()
  await panel.getByLabel('所属项目').selectOption('p')
  await button('应用').click()
  await panel.getByText('项目已更新').waitFor()
  await page.keyboard.press('Escape')
  await input.fill('项目中的首轮提问')
  const createRequest = page.waitForRequest(r => r.url().endsWith('/api/sessions') && r.method() === 'POST')
  await button('发送消息').click()
  assert.deepEqual((await createRequest).postDataJSON(), {projectId:'p',memoryOff:false})

  await page.setViewportSize({width:1200,height:860})
  await page.goto('http://conversation.test/?memory#/memory')
  await page.getByLabel('筛选 Agent').selectOption('shared')
  await page.locator('.mem-galaxy-result').filter({hasText:'全局规则'}).click()
  await button('遗忘').click()
  await page.getByText(/条目已变化/).waitFor()
  assert.ok(await button('确认遗忘此条目').isDisabled())
  previewMismatch = false
  await button('遗忘').click()
  await page.getByText(/匹配 1 条记忆/).waitFor()
  await button('确认遗忘此条目').click()
  await page.getByText(/已遗忘并撤回/).waitFor()
  assert.deepEqual(changes.at(-1).itemIds,[9])
  await button('关闭详情').click()
  await page.getByLabel('筛选 Agent').selectOption('builtin')
  await page.locator('.mem-galaxy-result').filter({hasText:'私有经验'}).click()
  await button('申请提升').click()
  await button('确认提交').click()
  await page.getByText(/已列为提升候选/).waitFor()
  assert.equal(changes.at(-1).toLayer,'L4')
  assert.deepEqual(errors,[])
  console.log('Project scopes, group settings, rejected draft, session panel, memory preview and promotion passed.')
  console.log('Group history race, pending SSE, draft isolation, rewind, provenance, branch and temporary session passed.')
} catch (e) {
  console.error(errors, (await page.locator('body').innerText()).slice(0,500))
  throw e
} finally { await browser.close() }
