import { openTab } from './dashboardFixture.mjs'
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
const peers = [member, { ...member, id:'writer', name:'撰稿人', role:'文案策划', builtin:false }]
const creationRequests = [], searchRequests = []
const now = Date.now()
groups[0].updatedAt = now + 1000
groups[0].lastInteractionAt = now - 3000
groups[1].updatedAt = now - 1000
const approvals = []
const sessions = [
  { id:'home', title:'原会话', generating:false, updatedAt:new Date(now-2000).toISOString() },
  { id:'old', title:'改过设置的旧会话', agentId:'writer', lastInteractionAt:now-5000, updatedAt:new Date(now+2000).toISOString() },
  { id:'latest', title:'最近互动', agentId:'writer', lastInteractionAt:now, updatedAt:new Date(now).toISOString() },
]
const transcript = [{ id: 10, role:'user', content:'问题原文' }, { id: 11, role:'assistant', content:'原始回复' }]
const errors = [], actions = [], changes = []
const sharedTasks = [{ id:'shared', version:3, state:'doing', projectId:'p', title:'待办事项一' }]
const linked = new Set(['shared'])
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
page.on('dialog', d => { errors.push('Unexpected browser dialog: ' + d.message()); return d.dismiss() })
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
  if (p === '/api/project-work' && req.method() === 'POST') return json({ id: 'goal-1' })
  if (p.endsWith('/events')) return route.fulfill({ contentType:'text/event-stream', body:'' })
  if (p === '/api/settings') return json({ models:[], defaultModelId:'env', embedding:{ mode:'llm' }, rerank:{ mode:'off' } })
  if (p === '/api/agents/peers' && req.method() === 'POST') {
    const body = req.postDataJSON()
    creationRequests.push(body)
    if (peers.some(peer => peer.name === body.name)) return route.fulfill({ status:400, json:{message:'已有同名成员'} })
    const peer = { ...member, ...body, id:'quick', builtin:false }
    peers.push(peer)
    return json(peer)
  }
  if (p === '/api/agents/peers') return json(peers)
  if (p === '/api/search') {
    const body = req.postDataJSON()
    searchRequests.push(body)
    // Mixed data also exercises client-side filtering on a rolling deployment.
    return json({ query: body.query, hits: [{ kind:'chunk', chunkId:1, title:'内部资料', snippet:'知识库检索', sourceRef:'local' }],
      web: { enabled:body.query !== '关闭', results:[{ title:'外部网页', url:'https://example.com', snippet:'网页检索' }] } })
  }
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
  if (p.endsWith('/todos') && req.method() === 'POST') {
    const task = { id:'added', version:0, state:'idea', ...req.postDataJSON() }
    sharedTasks.push(task)
    linked.add(task.id)
    return json(task)
  }
  if (p.endsWith('/todos')) return json(sharedTasks.filter(t => linked.has(t.id)))
  if (p === '/api/todos/overview') return json({ items:sharedTasks, projects, todayFocus:[], today:'2026-12-15' })
  if (p === '/api/sessions/home/todos/added') {
    if (req.method() === 'DELETE') linked.delete('added')
    if (req.method() === 'PUT') linked.add('added')
    return json({ deleted:true })
  }
  if (p === '/api/todos/added/state') {
    const body = req.postDataJSON(), task = sharedTasks.at(-1)
    assert.equal(task.version,body.version)
    task.state = body.action === 'complete' ? 'done' : 'idea'
    task.version++
    return json(task)
  }
  if (p.endsWith('/steps')) return json([{id:71, content:'检索参考文件',status:'pending'}])
  if (p.endsWith('/compact')) { changes.push(req.postDataJSON()); return json({ compacted:true, compactedCount:4 }) }
  if (p === '/api/projects/sessions/home/organize') {
    const created = { id:'organized', status:'active', ...req.postDataJSON() }
    projects.push(created)
    sessions[0].projectId = created.id
    return json(created)
  }
  if (p === '/api/projects/sessions/home/continuation') {
    approvals.push(req.method() === 'POST' ? req.postDataJSON() : req.method())
    return json({ confirmed: true, revoked: true })
  }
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
  await openTab(page, 'http://conversation.test/#/dashboard')
  await page.getByRole('heading', { name:'Dashboard', exact:true }).waitFor()
  assert.equal(await page.getByRole('link', { name:'经济', exact:true }).count(), 0)
  assert.equal(await page.getByRole('link', { name:'群聊', exact:true }).count(), 0)
  await page.goto('http://conversation.test/#/economy')
  await page.getByText(/404/).waitFor()
  await page.goto('http://conversation.test/#/groups')
  await page.getByText(/404/).waitFor()

  // Verify unified home sidebar (Agents + Groups) and the anchored "+" menu.
  await page.goto('http://conversation.test/#/')
  await page.locator('#rukksh-history').getByText('甲组', { exact:true }).waitFor()
  await page.locator('#rukksh-history').getByText('乙组', { exact:true }).waitFor()
  const sidebar = page.locator('.sl-agents__list')
  const pinned = button('与主 Agent 小助手 对话')
  await pinned.waitFor()
  await sidebar.getByText('最近互动', { exact: true }).waitFor()
  const card = await pinned.boundingBox()
  assert.ok(card && card.y + card.height <= (await sidebar.boundingBox()).y)
  assert.equal(await pinned.getAttribute('aria-pressed'), 'true')
  const plus = button('新建')
  const menu = page.getByRole('menu', { name:'新建' })
  const agentItem = menu.getByRole('menuitem', { name:'新建 Agent' })
  const groupItem = menu.getByRole('menuitem', { name:'新建群聊' })
  const createDialog = page.getByRole('dialog', { name:'新建 Agent' })
  const newGroupDialog = page.getByRole('dialog', { name:'新建群聊' })
  const settleSidebar = () => page.locator('#rukksh-history').evaluate(async el => {
    await Promise.allSettled(el.getAnimations({ subtree: true })
      .filter(animation => animation instanceof CSSTransition).map(animation => animation.finished))
  })
  const checkFloating = async dialog => {
    await dialog.waitFor()
    await settleSidebar()
    assert.ok(await menu.isHidden())
    assert.equal(await page.locator('.sl-chat__scrim').count(), 0)
    assert.ok(await dialog.evaluate(el => {
      const backdrop = getComputedStyle(el, '::backdrop')
      return backdrop.backgroundColor === 'rgba(0, 0, 0, 0)' &&
        backdrop.backdropFilter === 'none' && getComputedStyle(el).boxShadow.includes('6px 22px')
    }))
  }
  assert.equal(await sidebar.locator('.sl-agents__section-label').count(), 0)
  assert.deepEqual(await sidebar.locator('.sl-agents__peer-label').allTextContents(), ['撰稿人','乙组','甲组'])
  assert.equal(await sidebar.locator('.sl-agents__peer-preview').first().innerText(), '最近互动')
  const shot = name => process.env.RUKKSH_SCREENSHOTS ? page.screenshot({path:path.join(process.env.RUKKSH_SCREENSHOTS, name + '.png')}) : null
  for (const width of [375, 1400]) {
    await page.setViewportSize({ width, height: 812 })
    await page.emulateMedia({ colorScheme: width === 375 ? 'dark' : 'light' })
    if (width === 375) await button('展开会话列表').click()
    await plus.click()
    await menu.waitFor()
    await settleSidebar()
    const anchor = await plus.boundingBox()
    const box = await menu.boundingBox()
    assert.ok(box.y > anchor.y + anchor.height && box.x >= 0 && Math.abs(box.x + box.width - anchor.x - anchor.width) < 1)
    assert.deepEqual(await menu.getByRole('menuitem').allTextContents(), ['新建 Agent', '新建群聊'])
    assert.equal(await menu.locator('button > svg').count(), 2)
    assert.ok((await agentItem.boundingBox()).y < (await groupItem.boundingBox()).y)
    await shot('home-create-menu-' + width)
    await page.keyboard.press('ArrowDown')
    assert.ok(await groupItem.evaluate(el => el === document.activeElement))
    await page.keyboard.press('Escape')
    assert.ok(await menu.isHidden())
    assert.ok(await plus.evaluate(el => el === document.activeElement))
    if (width === 375) {
      for (const [item, dialog, name] of [[agentItem, createDialog, 'agent'], [groupItem, newGroupDialog, 'group']]) {
        await plus.click()
        await item.click()
        await checkFloating(dialog)
        await shot('quick-' + name + '-dark')
        await page.keyboard.press('Escape')
        await dialog.waitFor({state:'hidden'})
        await button('展开会话列表').click()
      }
    }
  }
  await plus.click()
  await page.mouse.click(20, 70)
  assert.ok(await menu.isHidden())
  await plus.click()
  await agentItem.click()
  await checkFloating(createDialog)
  const nameInput = createDialog.getByLabel('智能体名称')
  assert.ok(await nameInput.evaluate(el => el === document.activeElement))
  await nameInput.fill('   ')
  assert.ok(await button('创建并对话').isDisabled())
  await nameInput.fill('小助手')
  await nameInput.press('Enter')
  await createDialog.getByRole('alert').waitFor()
  assert.equal(await nameInput.inputValue(), '小助手')
  await nameInput.fill('  小林  ')
  await shot('quick-agent')
  await nameInput.press('Enter')
  await createDialog.waitFor({state:'hidden'})
  await page.getByPlaceholder('和 小林 一起工作').waitFor()
  assert.deepEqual(creationRequests,[{name:'小助手'},{name:'小林'}])
  const quickAvatar = sidebar.locator('.sl-agents__peer.is-active .sl-agents__peer-avatar')
  await quickAvatar.locator('svg').waitFor()
  const assigned = await quickAvatar.evaluate(el => ({ ...el.dataset }))
  const heading = page.locator('.sl-chat__agent-heading .live-avatar')
  assert.deepEqual(await heading.evaluate(el => ({ ...el.dataset })), assigned)
  assert.ok(assigned.shape && assigned.color)
  assert.equal(new URL(page.url()).hash, '#/')
  await plus.click()
  await agentItem.click()
  await createDialog.getByRole('button', { name:'取消' }).click()
  await plus.press('ArrowUp')
  assert.ok(await groupItem.evaluate(el => el === document.activeElement))
  await page.keyboard.press('Enter')
  await checkFloating(newGroupDialog)
  await newGroupDialog.getByLabel('群聊名称').fill('  测试新群  ')
  assert.equal(await newGroupDialog.locator('select, input[type=checkbox]').count(), 0)
  assert.doesNotMatch(await newGroupDialog.innerText(), /发言调度|智能选人|所属项目|兜底模型|临时群聊|文案策划/)
  const members = newGroupDialog.getByRole('group', { name:/群成员/ })
  const options = members.getByRole('button')
  const createGroup = newGroupDialog.getByRole('button', { name:'创建群聊' })
  assert.equal(await options.count(), 3)
  const selectedMembers = members.getByRole('button', { pressed:true })
  const ticks = members.locator('.sl-gmodal__tick')
  assert.equal(await selectedMembers.count(), 0)
  assert.equal(await ticks.count(), 0)
  assert.ok(await createGroup.isDisabled())
  const writer = members.getByRole('button', { name:'撰稿人' })
  const still = await members.getByRole('button', { name:'小林' }).locator('img').getAttribute('src')
  assert.notEqual(await writer.locator('img').getAttribute('src'), still)
  assert.ok(decodeURIComponent(still).includes(assigned.color))
  await writer.click()
  assert.ok(await writer.locator('.sl-gmodal__tick').isVisible())
  assert.ok(await createGroup.isEnabled())
  await writer.click()
  assert.equal(await ticks.count(), 0)
  assert.ok(await createGroup.isDisabled())
  await members.getByRole('button', { name:'小助手' }).click()
  await members.getByRole('button', { name:'小林' }).click()
  assert.equal(await selectedMembers.count(), 2)
  assert.equal(await ticks.count(), 2)
  for (const width of [1400, 375]) {
    await page.setViewportSize({ width, height: 812 })
    await settleSidebar()
    assert.ok(await members.evaluate(el => {
      const [first, second] = el.children
      const avatar = first.firstElementChild.getBoundingClientRect()
      const tick = first.querySelector('.sl-gmodal__tick').getBoundingClientRect()
      return first.offsetTop === second.offsetTop && first.offsetLeft < second.offsetLeft &&
        tick.left < avatar.right && tick.right > avatar.right &&
        tick.top < avatar.bottom && tick.bottom > avatar.bottom &&
        tick.bottom <= first.lastElementChild.getBoundingClientRect().top &&
        el.scrollWidth <= el.clientWidth
    }))
    await shot('quick-group-' + width)
  }
  await page.setViewportSize({ width:1400, height:950 })
  await createGroup.click()
  await newGroupDialog.waitFor({ state:'hidden' })
  assert.deepEqual(changes.at(-1), { title:'测试新群', memberIds:['builtin','quick'],
    projectId:null, modelId:null, routingMode:'auto', memoryOff:false })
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
  const metadata = (await streaming).postDataJSON().clientContext
  assert.equal(metadata.client, 'web')
  assert.equal(metadata.browser, 'Chrome')
  assert.ok(metadata.timeZone)
  assert.deepEqual(metadata.share, { basic:true, hardware:false, proxy:false, ip:false })
  assert.equal(metadata.logicalProcessors, undefined)
  await open('乙组')
  await page.getByText('乙组原文').waitFor()
  assert.equal(await prompt.inputValue(),'乙组草稿')
  groups.find(group => group.id === 'a').lastInteractionAt = Date.now()
  await stream.fulfill({ contentType:'text/event-stream',body:'event: user_message\ndata: '+JSON.stringify(groupMessage('a',3,'甲组追问'))+'\n\n' })
  await sidebar.locator('.sl-agents__peer-label').first().filter({ hasText:'甲组' }).waitFor()
  assert.deepEqual(await pinned.boundingBox(), card)
  assert.equal(await pinned.getAttribute('aria-pressed'), 'false')
  await prompt.fill('')
  await button('回退重发').click()
  const confirm = page.getByRole('alertdialog')
  assert.match(await confirm.innerText(),/乙组.*1 条消息/)
  await page.keyboard.press('Escape')
  await confirm.waitFor({state:'hidden'})
  assert.equal(history.b.length,1)
  await button('回退重发').click()
  await button('确认回退').click()
  await button('回退重发').waitFor({state:'hidden'})
  await page.waitForFunction(() => document.querySelector('textarea')?.value === '乙组原文')
  assert.equal(await prompt.inputValue(),'乙组原文')
  assert.deepEqual(actions[0],{messageId:2,lastMessageId:2})
  await shot('home-group-desktop')

  // A progress event must render without ending the speaker, then survive a history refresh.
  const reloadedGroup = page.waitForResponse('**/groups/a/messages?*')
  await open('甲组')
  await reloadedGroup
  await page.getByText('甲组原文').waitFor()
  const groupProgress = { ...groupMessage('a',5,'已定位到配置文件，接着核对。'), role:'peer', peerId:'builtin', peerName:'小助手', kind:'progress' }
  const groupFinal = { ...groupProgress, id:6, content:'配置正确。', kind:null }
  await page.evaluate(({ progress, answer }) => {
    const original = window.fetch
    window.fetch = (url, init) => {
      if (!String(url).endsWith('/api/groups/a/stream')) return original(url, init)
      const body = new ReadableStream({ start(controller) {
        const emit = (name, data) => controller.enqueue(new TextEncoder().encode('event: ' + name + '\ndata: ' + JSON.stringify(data) + '\n\n'))
        emit('user_message', {sessionId:'a', id:4, role:'user', content:'核对配置'})
        emit('speaker_start', {peerId:'builtin', peerName:'小助手'})
        emit('content', {peerId:'builtin', delta:'本轮临时正文'})
        emit('progress', progress)
        emit('expression', { peerId:'builtin', expression:'curious' })
        emit('expression', { peerId:'writer', expression:'sad' })
        emit('expression', { peerId:'builtin', expression:'invalid' })
        emit('content', {peerId:'builtin', delta:'正在核对'})
        window.finishGroup = () => {
          emit('speaker_end', answer)
          emit('done', {sessionId:'a',speeches:1})
          controller.close()
          window.fetch = original
        }
      } })
      return Promise.resolve(new Response(body, { headers:{ 'Content-Type':'text/event-stream' } }))
    }
  }, { progress:groupProgress, answer:groupFinal })
  await button('回退重发').first().waitFor()
  await prompt.fill('核对配置')
  await prompt.press('Enter')
  await page.locator('.sl-group .sl-chat__update').waitFor()
  await page.locator('.sl-group__msg-avatar [data-expression="curious"] svg').waitFor()
  assert.equal(await page.locator('.sl-group__member-chip [data-expression="curious"]').count(), 1)
  assert.equal(await pinned.locator('[data-expression]').count(), 0)
  assert.equal(await page.locator('.sl-group__answer.is-live').innerText(), '正在核对')
  assert.equal(await page.getByText('本轮临时正文').count(), 0)
  assert.ok(await page.locator('.sl-group__user-text').last().evaluate(el =>
    el.clientHeight <= Math.ceil(parseFloat(getComputedStyle(el).lineHeight))))
  await shot('group-progress')
  history.a.push(groupMessage('a',4,'核对配置'),groupProgress,groupFinal)
  const refreshed = page.waitForResponse('**/groups/a/messages?*')
  await page.evaluate(() => window.finishGroup())
  await refreshed
  await page.getByText('配置正确。').waitFor()
  assert.equal(await page.locator('.sl-group__msg-avatar [data-expression]').count(), 0)
  assert.equal(await page.getByText(groupProgress.content).count(),1)

  // A delayed event from a stopped speaker must not bring the avatar back to life.
  await page.route('**/groups/a/stop', route => route.fulfill({ json: { stopped:true } }))
  await page.evaluate(() => {
    const original = window.fetch
    window.fetch = (url, init) => {
      if (!String(url).endsWith('/api/groups/a/stream')) return original(url, init)
      window.fetch = original
      const body = new ReadableStream({ start(controller) {
        window.groupEvent = (name, data) => controller.enqueue(new TextEncoder().encode('event: ' + name + '\ndata: ' + JSON.stringify({ peerId:'builtin', ...data }) + '\n\n'))
        window.groupEvent('user_message', { sessionId:'a', id:7, role:'user', content:'再查一次' })
        window.groupEvent('speaker_start', { peerName:'小助手' })
        window.groupEvent('tool', { name:'read_file', args:'{}' })
        window.stopGroupStream = () => { window.groupEvent('done', { sessionId:'a', stopped:true }); controller.close() }
      } })
      return Promise.resolve(new Response(body, { headers:{ 'Content-Type':'text/event-stream' } }))
    }
  })
  await prompt.fill('再查一次')
  await prompt.press('Enter')
  const liveGroupFace = page.locator('.sl-group__msg-avatar .live-avatar')
  await page.locator('.sl-group__msg-avatar [data-activity="working"]').waitFor()
  await page.evaluate(() => window.groupEvent('round', {}))
  await page.locator('.sl-group__msg-avatar [data-state="thinking"]').waitFor()
  await page.evaluate(() => window.groupEvent('expression', { expression:'happy' }))
  await page.locator('.sl-group__msg-avatar [data-expression="happy"]').waitFor()
  await page.locator('.sl-group__stop-btn').click()
  await page.locator('.sl-group__msg-avatar .live-avatar:not([data-expression])').waitFor()
  await page.evaluate(() => {
    window.groupEvent('expression', { expression:'sad' })
    window.groupEvent('content', { delta:'在途片段' })
  })
  await page.getByText('在途片段', { exact:true }).waitFor()
  assert.equal(await liveGroupFace.getAttribute('data-expression'), null)
  await page.evaluate(() => window.stopGroupStream())
  await liveGroupFace.waitFor({ state:'hidden' })

  // Switch back to main Agent chat via sidebar and verify single-agent flows.
  await pinned.click()
  await button('回答依据').waitFor()
  assert.equal(await pinned.getAttribute('aria-pressed'), 'true')
  assert.equal(await page.evaluate(() => localStorage.getItem('rukksh.agent.lastSession')), 'home')

  // Check the native font first, then exercise both limits independently of the host OS.
  const picker = page.getByRole('dialog', { name:'选择表情' })
  const emojiSearch = picker.getByLabel('搜索表情')
  const emojiOptions = picker.locator('.sl-emoji__option')
  const openPicker = async () => {
    await button('添加表情').click()
    await emojiOptions.first().waitFor()
    assert.doesNotMatch(await picker.innerText(), /兼容|基线|15\.1|16\.0/)
    const faces = await emojiOptions.allTextContents()
    assert.ok(faces.includes('🙂‍↔️') && !faces.includes('🫪') && !faces.includes('🫫'))
    return faces.includes('🫩')
  }
  console.log('Native Emoji 16.0 support:', await openPicker())
  await shot('emoji-auto')
  for (const mode of ['missing', 'blocked', 'supported']) {
    await page.reload()
    await page.evaluate(mode => {
      const proto = CanvasRenderingContext2D.prototype
      if (mode === 'blocked') {
        proto.getImageData = () => { throw new DOMException('Blocked', 'SecurityError') }
        return
      }
      const draw = proto.fillText
      proto.fillText = function (text, ...args) {
        if (text === '🫩' || text === '🪾') {
          this.fillStyle = mode === 'supported' ? 'orange' : 'black'
          this.fillRect(4, 4, 24, 24)
        } else draw.call(this, text, ...args)
      }
    }, mode)
    assert.equal(await openPicker(), mode === 'supported')
    await emojiSearch.fill('有眼袋')
    if (mode === 'supported') assert.equal(await emojiOptions.innerText(), '🫩')
    else await picker.getByText('没有找到表情').waitFor()
  }
  for (const query of ['变形的脸', '🫫', '👯🏻']) {
    await emojiSearch.fill(query)
    await picker.getByText('没有找到表情').waitFor()
  }
  await emojiSearch.fill('👯')
  assert.equal(await emojiOptions.getAttribute('data-variants'), null)
  await emojiSearch.fill('👍🏽')
  await emojiSearch.press('Enter')
  assert.equal(await page.locator('main textarea[placeholder]').last().inputValue(), '👍🏽')
  await page.setViewportSize({width:375,height:812})
  await page.reload()
  await openPicker()
  assert.ok(await picker.evaluate(el => el.scrollWidth <= el.clientWidth && el.getBoundingClientRect().top >= 0))
  await shot('emoji-auto-narrow')
  await page.keyboard.press('Escape')
  await page.setViewportSize({width:1400,height:950})
  await page.goto('http://conversation.test/?chat=home#/')
  // Keep the SSE stream open after meta, as a slow provider would, until the real stop button is used.
  await page.evaluate(() => {
    const original = window.fetch
    let end
    window.fetch = (url, init) => {
      if (String(url).endsWith('/api/chat/stream')) {
        const { input, sessionId, clientContext } = JSON.parse(init.body)
        if (clientContext?.client !== 'web' || !clientContext.timeZone || clientContext.share.ip) throw Error('单聊设备共享默认值错误')
        const stopped = input !== '同时完成'
        const message = !stopped ? '正常完成' : input === '部分生成' ? '已收到的部分内容' : ''
        const messageId = !stopped ? 15 : message ? 13 : 12
        const stream = new ReadableStream({ start(controller) {
          const emit = (name, data) => controller.enqueue(new TextEncoder().encode(`event: ${name}\ndata: ${JSON.stringify(data)}\n\n`))
          emit('meta', { sessionId, messageId })
          window.reactFace = expression => emit('expression', { agentId:'builtin', expression })
          window.toolActivity = running => emit('activity', { callId:'one', name:'now', target:'', running })
          emit('reasoning', { delta:'思考中' })
          if (!stopped) {
            emit('content', {delta:'临时草稿'})
            emit('interim', {messageId:16, kind:'progress', content:'找到了差异，接下来验证。'})
            window.reactFace('excited')
            emit('round', {round:1})
          }
          if (message) emit('content', { delta:message })
          end = id => {
            if (id !== messageId) throw new Error('stopped the wrong turn')
            emit('done', { sessionId, messageId, message, success:true, stopped })
            controller.close()
            return stopped
          }
        } })
        return Promise.resolve(new Response(stream, { headers: { 'Content-Type':'text/event-stream' } }))
      }
      if (String(url).endsWith('/api/chat/stop')) {
        const stopped = end(JSON.parse(init.body).messageId)
        return Promise.resolve(Response.json({ stopped }))
      }
      return original(url, init)
    }
  })
  const chatInput = page.locator('main textarea[placeholder]').last()
  const stopped = page.getByText('你已停止生成', { exact:true })
  for (const [i, question] of ['等待回复','部分生成'].entries()) {
    await chatInput.fill(question)
    await chatInput.press('Enter')
    await page.locator(i ? '.sl-chat__stream' : '.sl-chat__thinking').waitFor()
    if (!i) {
      await page.locator('.sl-chat__agent-heading [data-state="thinking"]').waitFor()
      await page.evaluate(() => window.toolActivity(true))
      await page.locator('.sl-chat__agent-heading [data-activity="working"]').waitFor()
      await page.evaluate(() => window.reactFace('happy'))
      await page.locator('.sl-chat__agent-heading [data-expression="happy"] svg').waitFor()
      await pinned.locator('[data-expression="happy"]').waitFor()
      await page.evaluate(() => window.toolActivity(false))
      await page.locator('.sl-chat__agent-heading [data-state="thinking"]').waitFor({ timeout: 6000 })
    }
    await page.evaluate(() => window.reactFace('wary'))
    await page.locator('.sl-chat__agent-heading [data-expression="wary"]').waitFor()
    await button('停止回复').click()
    await stopped.nth(i).waitFor()
    assert.equal(await heading.getAttribute('data-expression'), null)
    assert.equal(await page.locator('.sl-chat__thinking').count(), 0)
    assert.deepEqual(await page.locator('.sl-chat__answer').allInnerTexts(), i ? ['原始回复','已收到的部分内容'] : ['原始回复'])
    assert.equal(await button('复制回复').count(), i + 1)
  }
  await shot('chat-stopped')
  await chatInput.fill('同时完成')
  await chatInput.press('Enter')
  await page.locator('.sl-chat__stream').waitFor()
  await page.getByText('找到了差异，接下来验证。', {exact:true}).waitFor()
  assert.equal(await heading.getAttribute('data-expression'), 'excited')
  assert.equal(await page.getByText('临时草稿').count(), 0)
  await shot('chat-progress')
  await button('停止回复').click()
  await page.locator('.sl-chat__stream').waitFor({state:'detached'})
  assert.equal(await stopped.count(), 2, 'a completed reply must not be labeled as stopped')
  await page.getByText('正常完成', {exact:true}).waitFor()
  transcript.push({ id:12, role:'user', content:'等待回复', stopped:true }, { id:13, role:'user', content:'部分生成' },
    { id:14, role:'assistant', content:'已收到的部分内容', stopped:true },
    { id:15, role:'user', content:'同时完成' }, { id:16, role:'assistant', kind:'progress', content:'找到了差异，接下来验证。' },
    { id:17, role:'assistant', content:'正常完成' })
  await page.setViewportSize({width:375,height:812})
  await page.emulateMedia({ colorScheme:'dark' })
  await page.reload()
  await stopped.nth(1).waitFor()
  assert.equal(await page.locator('.sl-chat__answer').count(), 3)
  assert.equal(await page.locator('.sl-chat__update').count(), 1)
  assert.equal(await page.locator('.is-progress button').count(), 0)
  await shot('chat-stopped-mobile')
  transcript.splice(2)
  await page.emulateMedia({ colorScheme:'light' })
  await page.setViewportSize({width:1400,height:950})
  await page.reload()
  const search = page.locator('#rukksh-home-search')
  const queryInput = search.getByLabel('搜索关键词')
  const scope = name => search.getByRole('button', {name, exact:true})
  for (const width of [1400, 390, 320, 1440]) {
    const dark = width === 390 || width === 1440
    await page.setViewportSize({width,height:width > 760 ? 900 : 690})
    await page.emulateMedia({colorScheme:dark ? 'dark' : 'light'})
    if (width < 760) await button('展开会话列表').click()
    await button('搜索').click()
    await search.getByText('打开文件夹',{exact:true}).waitFor()
    await settleSidebar()
    assert.ok(await queryInput.evaluate(el => document.activeElement === el))
    assert.ok(await search.evaluate(el => {
      const modes = el.querySelector('.sl-search__modes')
      const results = el.querySelector('.sl-search__results')
      const rect = el.getBoundingClientRect()
      const backdrop = getComputedStyle(el, '::backdrop')
      return rect.left > 0 && rect.right < innerWidth && rect.bottom < innerHeight &&
        modes.scrollWidth <= modes.clientWidth + 1 && results.scrollWidth <= results.clientWidth + 1 &&
        backdrop.backdropFilter === 'none' && backdrop.backgroundColor !== 'rgba(0, 0, 0, 0)'
    }))
    await shot('search-' + width)
    if (width === 390) {
      await page.setViewportSize({width, height:360})
      await page.waitForFunction(() => document.querySelector('.sl-search__modes').getBoundingClientRect().bottom <= innerHeight)
    }
    await queryInput.press('ArrowDown')
    await search.getByRole('option', {name:'打开文件夹',selected:true}).waitFor()
    await scope('智能体').click()
    await queryInput.fill('撰稿')
    assert.equal(await search.getByRole('option').count(),1)
    await scope('清空搜索').click()
    await scope('项目').click()
    await search.getByRole('option', {name:'测试项目'}).waitFor()
    await scope('操作').click()
    const modesTop = (await search.locator('.sl-search__modes').boundingBox()).y
    await queryInput.press('ArrowUp')
    assert.equal((await search.locator('.sl-search__modes').boundingBox()).y, modesTop)
    await queryInput.press('Escape')
    await search.waitFor({state:'hidden'})
  }
  const homeUrl = page.url()
  await button('搜索').click()
  await search.getByRole('option', {name:'打开文件夹'}).click()
  await page.getByRole('heading',{name:'打开文件夹',exact:true}).waitFor()
  assert.equal(page.url(), homeUrl)
  await button('关闭 Dashboard 窗口').click()
  await button('搜索').click()
  await scope('对话').click()
  await search.getByRole('option', {name:/甲组/}).click()
  await page.getByRole('heading', {name:'甲组',exact:true}).waitFor()
  await button('搜索').click()
  await search.getByRole('option',{name:'新对话',exact:true}).click()
  await button('历史对话').waitFor()
  await button('搜索').click()
  await scope('对话').click()
  await queryInput.fill('原会话')
  await queryInput.press('Enter')
  await search.waitFor({state:'hidden'})
  await button('回答依据').waitFor()
  assert.deepEqual(searchRequests,[])
  await button('搜索').click()
  await page.mouse.click(8, 8)
  await search.waitFor({state:'hidden'})
  await button('搜索').click()
  await queryInput.fill('资料')
  await queryInput.dispatchEvent('keydown', {key:'Enter', isComposing:true})
  assert.deepEqual(searchRequests,[])
  await queryInput.press('Enter')
  await search.getByText('外部网页',{exact:true}).waitFor()
  assert.equal(await search.getByText('内部资料').count(),0)
  await shot('web-results')
  await scope('知识库').click()
  await search.getByText('内部资料',{exact:true}).waitFor()
  assert.equal(await search.getByText('外部网页').count(),0)
  await shot('rag-results')
  assert.deepEqual(searchRequests,[{query:'资料',scope:'WEB'},{query:'资料',scope:'RAG'}])
  await queryInput.fill('关闭')
  await scope('网页').click()
  await search.getByText(/网页搜索未开启/).waitFor()
  await page.keyboard.press('Escape')
  await button('回答依据').click()
  await page.getByText('经验 #8 · 来源 task:12').waitFor()
  await button('从这里分支').click()
  await page.getByText('分支副本',{exact:true}).first().waitFor()
  assert.deepEqual(actions.at(-1),{messageId:11})
  await button('回退重发').click()
  await button('确认回退').click()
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
  assert.match(await groupDialog.getByRole('combobox', { name: '所属项目', exact: true }).innerText(), /空项目/)
  await page.keyboard.press('Escape')
  assert.equal(await prompt.isDisabled(), true)
  await button('展开会话列表').click()
  await open('乙组')
  await button('群设置').click()
  await button('删除群聊').click()
  await confirm.getByRole('button',{name:'取消'}).click()
  const chooseIn = async (scope, label, optionName) => {
    await scope.getByRole('combobox', { name: label, exact: true }).click()
    await page.getByRole('listbox', { name: label, exact: true }).getByRole('option', { name: optionName, exact: true }).click()
  }
  await chooseIn(groupDialog, '所属项目', '不绑定项目')
  await chooseIn(groupDialog, '默认兜底模型', '跟随成员 / 系统默认')
  await button('保存').click()
  await groupDialog.waitFor({state:'hidden'})
  assert.equal(changes.at(-1).projectId, '')
  assert.equal(changes.at(-1).modelId, '')
  await prompt.fill('@')
  await prompt.dispatchEvent('keydown', {key:'Enter', isComposing:true})
  assert.equal(await prompt.inputValue(),'@')
  await prompt.fill('未确认的草稿')
  const rejected = page.waitForResponse('**/groups/b/stream')
  await button('发送').click()
  await rejected
  await button('发送').waitFor()
  assert.equal(await prompt.inputValue(),'未确认的草稿')
  assert.ok(await page.locator('.sl-group').evaluate(el => el.scrollWidth <= el.clientWidth + 1))
  await shot('s2-group')
  await page.evaluate(() => { localStorage.removeItem('rukksh.agent.lastGroup'); localStorage.setItem('rukksh.agent.lastSession', 'home') })
  sessions.push({ id:'allowed', title:'来源对话样例', generating:false },
    { id:'private', title:'临时来源', memoryOff:true }, { id:'cross', title:'异项目来源', projectId:'p' })
  await page.goto('http://conversation.test/?manage#/')
  await button('对话管理').click()
  const panel = page.getByRole('dialog',{name:'对话管理'})
  await panel.getByText('1 项未完成').waitFor()
  assert.ok(await panel.evaluate(el => getComputedStyle(el).boxShadow.includes('6px 22px') &&
    getComputedStyle(el, '::backdrop').backgroundColor === 'rgba(0, 0, 0, 0)' &&
    getComputedStyle(el, '::backdrop').backdropFilter === 'none'))
  assert.ok(await panel.getByText('待办事项一').isHidden())
  await shot('session-default')
  await panel.getByText('续接对话', { exact:true }).click()
  await panel.getByRole('combobox',{ name:'来源对话' }).click()
  const sourceOptions = page.getByRole('listbox',{ name:'来源对话' })
  assert.doesNotMatch(await sourceOptions.innerText(),/临时来源|异项目来源|最近互动|原会话/)
  await sourceOptions.getByRole('option',{name:/来源对话样例/}).click()
  await button('授权续接').click()
  await confirm.getByRole('button',{name:'取消'}).click()
  assert.deepEqual(approvals,[])
  await button('授权续接').click()
  await confirm.getByRole('button',{name:'确认授权'}).click()
  await panel.getByText(/已授权所选来源/).waitFor()
  assert.deepEqual(approvals,[{sourceSessionId:'allowed',agentId:'builtin',projectId:null}])
  await button('停止接收续接').click()
  await panel.getByText(/已停止从其他会话/).waitFor()
  assert.equal(approvals.at(-1),'DELETE')
  assert.ok(await panel.evaluate(el=>el.scrollWidth<=el.clientWidth+1))
  await shot('session-mobile')
  await page.setViewportSize({ width:1516, height:982 })
  await shot('session-wide')
  await page.keyboard.press('Escape')
  await page.emulateMedia({ colorScheme: 'dark' })
  await button('对话管理').click()
  await panel.getByText('1 项未完成').waitFor()
  await shot('session-dark')
  await page.emulateMedia({ colorScheme: 'light' })
  await page.setViewportSize({ width:375, height:812 })
  await panel.getByText('将对话整理为项目').click()
  await panel.getByLabel('项目名称').fill('文档整理')
  await chooseIn(panel, '项目类型', '研究与学习')
  await button('创建或绑定项目').click()
  await panel.getByText('已绑定项目「文档整理」').waitFor()
  assert.equal(projects.at(-1).kind,'research')
  assert.match(await panel.getByRole('combobox', { name: '所属项目', exact: true }).innerText(), /文档整理/)
  await chooseIn(panel, '所属项目', '测试项目')
  await button('应用').click()
  await panel.getByText('项目已更新').waitFor()
  assert.equal(sessions[0].projectId,'p')
  await panel.locator('summary').filter({hasText:'会话待办'}).click()
  const newTodo = panel.getByLabel('新建会话待办')
  await newTodo.fill('共用任务')
  await newTodo.press('Enter')
  const added = panel.locator('.session-task').filter({hasText:'共用任务'})
  await added.getByRole('button',{name:'完成',exact:true}).click()
  await added.getByRole('button',{name:'重新打开'}).click()
  await added.getByRole('button',{name:'解除关联：共用任务'}).click()
  await added.waitFor({state:'detached'})
  assert.equal(sharedTasks.length,2)
  await panel.getByRole('button',{name:'关联已有待办'}).click()
  await chooseIn(panel,'选择已有待办','共用任务')
  await added.waitFor()
  assert.equal(await added.getByRole('link').getAttribute('href'),'#/todos/tasks?project=p&todo=added')
  assert.ok(await panel.evaluate(el=>el.scrollWidth<=el.clientWidth+1))
  await panel.getByText(/执行步骤 · 1/).click()
  await panel.getByText('检索参考文件').waitFor()
  await shot('shared-task-mobile')
  await panel.locator('.session-task').filter({hasText:'待办事项一'}).getByRole('button', { name:'委托项目推进' }).click()
  const transfer = page.waitForRequest('**/api/project-work')
  await page.getByRole('alertdialog').getByRole('button', { name:'委托推进' }).click()
  assert.deepEqual((await transfer).postDataJSON(), {
    projectId:'p', agentId:'builtin', mode:'A', objective:'待办事项一', sessionId:'home', todoId:'shared', todoVersion:3,
  })
  await panel.getByText(/已委托项目推进/).waitFor()
  await panel.locator('summary').filter({hasText:'任务段'}).click()
  await panel.getByLabel('任务名称').fill('校对')
  // Navigating to a Dashboard tab must release the top-layer dialog without losing its draft.
  await page.locator('.sl-agents__dashboard').evaluate(button => button.click())
  await page.getByRole('heading', {name:'Dashboard',exact:true}).waitFor()
  assert.equal(await page.locator('.session-panel[open]').count(),0)
  await button('关闭 Dashboard 窗口').click()
  await panel.waitFor()
  assert.equal(await panel.getByLabel('任务名称').inputValue(),'校对')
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
  await button('删除对话').click()
  await button('确认删除对话').click()
  await panel.waitFor({state:'hidden'})
  assert.equal(await page.evaluate(() => localStorage.getItem('rukksh.agent.lastSession')), null)
  await button('对话管理').click()
  await chooseIn(panel, '所属项目', '测试项目')
  await button('应用').click()
  await panel.getByText('项目已更新').waitFor()
  await shot('session-new')
  await page.keyboard.press('Escape')
  await input.fill('项目中的首轮提问')
  const createRequest = page.waitForRequest(r => r.url().endsWith('/api/sessions') && r.method() === 'POST')
  await button('发送消息').click()
  assert.deepEqual((await createRequest).postDataJSON(), {projectId:'p',memoryOff:false})

  await page.setViewportSize({width:1200,height:860})
  await openTab(page, 'http://conversation.test/?memory#/memory')
  await chooseIn(page, '筛选 Agent', '未绑定 Agent')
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
  await chooseIn(page, '筛选 Agent', '小助手')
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
