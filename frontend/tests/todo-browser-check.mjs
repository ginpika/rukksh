import { openTab, reloadTab } from './dashboardFixture.mjs'
import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const frontend = fileURLToPath(new URL('../', import.meta.url)), dist = path.resolve(frontend, process.env.RUKKSH_TODO_DIST || 'dist')
const output = path.resolve(frontend, '../backend/target/todo-browser-check')
await fs.mkdir(output, { recursive: true })
const require = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))
const { chromium } = require('playwright')
const now = Date.parse('2026-10-16T06:25:00Z'), dayStart = Date.parse('2026-10-15T16:00:00Z'), dayEnd = dayStart + 86400000
const make = (id, title, more = {}) => ({ id, title, note: '', projectId: null, projectName: null, projectStatus: null, state: 'idea', plannedOn: null, dueAt: null, createdAt: now - 86400000, updatedAt: now, firstStartedAt: null, completedAt: null, closedAt: null, version: 0, spentMillis: 0, ...more })
let items = [make('design', '设计个人待办模块', { projectId: 'p', projectName: 'Rukksh', projectStatus: 'active', state: 'doing', plannedOn: '2026-10-16', firstStartedAt: now - 1500000, spentMillis: 1500000 }), make('remember', '验证记忆隔离', { projectId: 'p', projectName: 'Rukksh', projectStatus: 'active', state: 'ready', plannedOn: '2026-10-16' }), make('walk', '傍晚去河边走走', { state: 'ready', plannedOn: '2026-10-16' }), make('old', '处理原计划', { plannedOn: '2026-10-14', state: 'ready' }), make('idea', '试试语音记录想法'), make('done', '修好网页快照的长文阅读', { state: 'done', completedAt: now - 3600000, closedAt: now - 3600000, spentMillis: 4500000, note: '长文章终于可以完整读下去，来源也能追溯了。' })]
let focus = [{ id: 'f1', todoId: 'done', title: items.at(-1).title, projectId: null, projectName: null, startedAt: now - 5 * 3600000, endedAt: now - 5 * 3600000 + 4500000, source: 'timer', note: '检查长文与来源', version: 0 }, { id: 'f2', todoId: 'design', title: items[0].title, projectId: 'p', projectName: 'Rukksh', startedAt: now - 1500000, endedAt: null, source: 'timer', note: '', version: 0 }]
for (const [id, todoId, start, end] of [['f3', 'design', '10:50', '11:15'], ['f4', 'remember', '11:20', '11:30'], ['f5', 'design', '13:00', '13:40']]) {
  const item = items.find(t => t.id === todoId)
  focus.push({ id, todoId, title: item.title, projectId: item.projectId, projectName: item.projectName, startedAt: Date.parse(`2026-10-16T${start}:00+08:00`), endedAt: Date.parse(`2026-10-16T${end}:00+08:00`), source: 'timer', note: '', version: 0 })
}
const projects = [
  { id: 'p', name: 'Rukksh', status: 'active', kind: 'software', note: '打造自己的个人工作台。', createdAt: now - 86400000, updatedAt: now },
  { id: 'research', name: '学习计划', status: 'paused', kind: 'research', note: '整理研究方向与学习目标。', createdAt: now, updatedAt: now },
  { id: 'story', name: '故事集', status: 'archived', kind: 'story', note: '已经告一段落的故事与创作。', createdAt: now, updatedAt: now },
]
let projectSequence = 0, rejectProjectWrite = false
let note = { day: '2026-10-16', body: '', version: -1 }, failRead = false, rejectWrite = false, sequence = 0
const requested = [], errors = [], checks = []
const find = id => items.find(t => t.id === id)
const matches = (t, project) => !project || (project === 'unassigned' ? !t.projectId : t.projectId === project)
const overview = project => ({ today: '2026-10-16', zone: 'Asia/Shanghai', now, dayStart, dayEnd, items: items.filter(t => matches(t, project)), todayFocus: focus.filter(f => matches(f, project)), active: focus.find(f => f.endedAt === null) ?? null, projects, dayNote: note })
function review(project, month) {
  const closed = month === '2026-10' ? items.filter(t => ['done', 'dropped'].includes(t.state) && matches(t, project)) : []
  return { month, now, rangeStart: dayStart, rangeEnd: dayEnd, completedCount: closed.filter(t => t.state === 'done').length, droppedCount: closed.filter(t => t.state === 'dropped').length, spentMillis: 6000000, activeDays: 1, allocations: [{ todoId: 'design', title: '设计个人待办模块', projectId: 'p', projectName: 'Rukksh', millis: 6000000 }], closed, footprints: closed.length ? [{ todoId: closed[0].id, title: '第一次，把想法做成', detail: '完成了第一件事情', occurredAt: now }] : [], notes: note.body && !project ? [note] : [] }
}
const browser = await chromium.launch({ channel: 'chrome', headless: true })
const context = await browser.newContext({ viewport: { width: 1440, height: 1100 }, timezoneId: 'Asia/Shanghai' })
await context.addInitScript(() => { if (!localStorage.getItem('rukksh.appearance')) localStorage.setItem('rukksh.appearance', 'light') })
await context.route('**/*', async route => {
  const request = route.request(), url = new URL(request.url()), method = request.method()
  if (url.origin !== 'http://todo.test') { await route.abort(); return }
  if (!url.pathname.startsWith('/api/')) {
    const file = path.resolve(dist, url.pathname === '/' ? 'index.html' : '.' + url.pathname)
    if (!file.startsWith(dist + path.sep)) { await route.abort(); return }
    try { await route.fulfill({ path: file }) } catch { await route.fulfill({ status: 404, body: '' }) }
    return
  }
  const body = request.postData() ? request.postDataJSON() : null
  requested.push({ path: url.pathname, method, body, query: Object.fromEntries(url.searchParams) })
  const json = value => route.fulfill({ json: value })
  const error = (status, message) => route.fulfill({ status, json: { error: message } })
  if (url.pathname === '/api/auth/me') return json({ id: 'person', username: 'me', nickname: '我', role: 'user' })
  if (url.pathname === '/api/settings') return json({ models: [], embedding: { mode: 'llm' }, rerank: { mode: 'off' } })
  if (url.pathname === '/api/projects' && method === 'GET') return json(projects)
  if (url.pathname.startsWith('/api/projects/') && method === 'PUT') {
    if (rejectProjectWrite) { rejectProjectWrite = false; return error(503, '暂时无法保存项目，请重试') }
    const project = projects.find(project => project.id === url.pathname.split('/').at(-1))
    if (!project) return error(404, '项目不存在')
    Object.assign(project, body, { updatedAt: now }); return json(project)
  }
  if (url.pathname === '/api/projects' && method === 'POST') {
    if (rejectProjectWrite) { rejectProjectWrite = false; return error(503, '暂时无法创建项目，请重试') }
    const project = { id: `project-${++projectSequence}`, name: body.name, note: body.note, status: 'active', kind: body.kind || 'other', narrative: false, createdAt: now, updatedAt: now }
    projects.push(project); return json(project)
  }
  if (url.pathname === '/api/todos/overview') return failRead ? error(500, '暂时不可读取') : json(overview(url.searchParams.get('projectId')))
  if (url.pathname === '/api/todos/review') {
    const project = url.searchParams.get('projectId'), value = review(project, url.searchParams.get('month'))
    return json(value)
  }
  if (url.pathname === '/api/todos/projects') return json([...projects, { id: 'unassigned', name: '未分类', status: 'active' }].map(p => {
    const all = items.filter(t => matches(t, p.id))
    return { ...p, openCount: all.filter(t => !['done', 'dropped'].includes(t.state)).length, doingCount: all.filter(t => t.state === 'doing').length, completedCount: all.filter(t => t.state === 'done').length, droppedCount: all.filter(t => t.state === 'dropped').length, spentMillis: all.reduce((s, t) => s + t.spentMillis, 0) }
  }))
  if (url.pathname === '/api/todos/day') {
    const day = url.searchParams.get('day') || '2026-10-16', start = Date.parse(day + 'T00:00:00+08:00'), end = start + 86400000
    const sessions = focus.filter(f => matches(f, url.searchParams.get('projectId')) && f.startedAt < end && (f.endedAt ?? now) >= start)
    const worked = new Set(sessions.map(f => f.todoId))
    return json({ day, zone: 'Asia/Shanghai', now, rangeStart: start, rangeEnd: end, hours: Array.from({ length: 24 }, (_, i) => ({ label: `${String(i).padStart(2, '0')}:00 – ${String(i + 1).padStart(2, '0')}:00`, startedAt: start + i * 3600000, endedAt: start + (i + 1) * 3600000 })), focus: sessions, items: items.filter(t => matches(t, url.searchParams.get('projectId')) && (worked.has(t.id) || (t.closedAt >= start && t.closedAt < end))) })
  }
  if (url.pathname.startsWith('/api/day-notes/')) { note = { day: url.pathname.split('/').at(-1), body: body.body, version: note.version + 1 }; return json(note) }
  if (url.pathname === '/api/todos' && method === 'POST') { const item = make(`new-${++sequence}`, body.title, { ...body, state: body.plannedOn ? 'ready' : 'idea', version: 0 }); items.unshift(item); return json(item) }
  const match = /^\/api\/todos\/([^/]+)(?:\/(state|start))?$/.exec(url.pathname)
  if (match) {
    const item = find(match[1]); if (!item) return error(404, '事项不存在')
    if (method === 'GET') return json({ item, focus: focus.filter(f => f.todoId === item.id), events: [{ id: 1, kind: 'created', detail: '记下想法', occurredAt: item.createdAt }] })
    if (rejectWrite) { rejectWrite = false; return error(409, '记录已在其他页面更新，请刷新后重试') }
    if (method === 'PUT') { Object.assign(item, body, { version: item.version + 1 }); if (item.state === 'idea' && item.plannedOn) item.state = 'ready'; return json(item) }
    if (match[2] === 'state') { item.state = body.action === 'complete' ? 'done' : body.action === 'drop' ? 'dropped' : 'ready'; item.closedAt = item.state === 'ready' ? null : now; item.completedAt = item.state === 'done' ? now : null; item.version++; focus.filter(f => f.todoId === item.id && f.endedAt === null).forEach(f => { f.endedAt = now }); return json(item) }
    if (match[2] === 'start') { focus.filter(f => f.endedAt === null).forEach(f => { f.endedAt = now }); const f = { id: `f-${++sequence}`, todoId: item.id, title: item.title, projectId: item.projectId, projectName: item.projectName, startedAt: now, endedAt: null, source: 'timer', note: '', version: 0 }; focus.push(f); item.state = 'doing'; item.version++; return json(f) }
  }
  const fm = /^\/api\/focus-sessions\/([^/]+)(?:\/(stop))?$/.exec(url.pathname)
  if (fm) {
    const f = focus.find(f => f.id === fm[1]); if (!f) return error(404, '投入不存在')
    if (method === 'DELETE') { focus = focus.filter(entry => entry.id !== f.id); return json({ deleted: true }) }
    if (fm[2] === 'stop') { f.endedAt = now; f.version++; return json(f) }
    Object.assign(f, body, { version: f.version + 1 }); return json(f)
  }
  if (url.pathname === '/api/focus-sessions' && method === 'POST') { const t = find(body.todoId); const f = { ...body, id: `manual-${++sequence}`, title: t.title, projectId: t.projectId, projectName: t.projectName, source: 'manual', version: 0 }; focus.push(f); return json(f) }
  return json([])
})
const page = await context.newPage(); page.setDefaultTimeout(10000); page.on('pageerror', e => errors.push(e.message))
await page.clock.setFixedTime(now)
const clearFilter = async () => {
  await page.getByRole('combobox', { name: '筛选项目', exact: true }).click()
  await page.getByRole('option', { name: '全部项目', exact: true }).click()
  await loaded()
}
const loaded = async () => { await page.locator('.todo-capture input').waitFor(); await page.waitForFunction(() => !document.querySelector('.load-state__loading,.load-state__refresh')) }
try {
  await openTab(page, 'http://todo.test/#/todos/tasks'); await loaded()
  assert.equal(await page.locator('.personal-todo-page nav').count(), 0, 'module must not create another shell')
  assert.equal(requested.find(r => r.path === '/api/todos/overview').query.zone, 'Asia/Shanghai')
  await page.screenshot({ path: path.join(output, 'today.png'), fullPage: true })
  await page.locator('#todo-quick-input').focus()
  assert.equal(await page.locator('#todo-quick-input').evaluate(el => getComputedStyle(el).outlineStyle), 'none', 'capture uses the outer focus border')
  assert.equal(await page.locator('.personal-todo-page select').count(), 0, 'all dropdowns use the shared Tailwind component')
  const requestCount = path => requested.filter(r => r.path === path).length
  const captureNode = await page.locator('#todo-quick-input').elementHandle()
  const noteNode = await page.locator('.todo-day-note textarea').elementHandle()
  await page.locator('#todo-quick-input').fill('筛选切换时保留这个草稿')
  await page.locator('.todo-day-note textarea').fill('回顾草稿也要保留')
  const beforeDropdown = requestCount('/api/todos/overview')
  await page.getByRole('combobox', { name: '筛选项目', exact: true }).scrollIntoViewIfNeeded()
  const captureY = await page.locator('#todo-quick-input').evaluate(el => el.getBoundingClientRect().top)
  await page.getByRole('combobox', { name: '筛选项目', exact: true }).click()
  await page.getByRole('combobox', { name: '搜索筛选项目', exact: true }).fill('Mini')
  await page.getByRole('combobox', { name: '搜索筛选项目', exact: true }).press('Escape')
  assert.equal(requestCount('/api/todos/overview'), beforeDropdown, 'opening, searching and closing a dropdown must not refetch the page')
  assert.equal(await page.locator('#todo-quick-input').evaluate(el => el.getBoundingClientRect().top), captureY, 'dropdown focus must not scroll the surrounding page')
  await page.getByRole('combobox', { name: '筛选项目', exact: true }).click()
  await page.getByRole('option', { name: 'Rukksh', exact: true }).click(); await loaded()
  assert.equal(requestCount('/api/todos/overview'), beforeDropdown, 'current-item project filtering is local')
  assert.equal(await captureNode.evaluate(el => el.isConnected), true, 'capture stays mounted while filtering')
  assert.equal(await noteNode.evaluate(el => el.isConnected), true, 'day note stays mounted while filtering')
  assert.equal(await page.locator('#todo-quick-input').inputValue(), '筛选切换时保留这个草稿')
  assert.equal(await page.locator('.todo-day-note textarea').inputValue(), '回顾草稿也要保留')
  assert.equal(await page.getByRole('button', { name: '傍晚去河边走走', exact: true }).count(), 0)
  await page.getByRole('tab', { name: '时间分配', exact: true }).click()
  await page.locator('.todo-timeline-table').waitFor()
  assert.equal(requested.filter(r => r.path === '/api/todos/day').at(-1).query.projectId ?? '', 'p')
  await page.getByRole('tab', { name: '月度回顾', exact: true }).click()
  await page.locator('.todo-review-stats').waitFor()
  assert.equal(requested.filter(r => r.path === '/api/todos/review').at(-1).query.projectId ?? '', 'p')
  await page.getByRole('tab', { name: /^今天/ }).click(); await loaded()
  assert.match(await page.getByRole('combobox', { name: '筛选项目', exact: true }).innerText(), /Rukksh/, 'task filter is preserved between task views')
  await clearFilter()
  await page.locator('#todo-quick-input').fill('')
  await page.locator('.todo-day-note textarea').fill('')
  checks.push('local filters preserve drafts and scope the timeline and monthly review')
  const original = page.locator('.todo-item').filter({ has: page.getByRole('button', { name: '设计个人待办模块', exact: true }) })
  await original.getByRole('button', { name: '暂停', exact: true }).click(); await loaded()
  await page.locator('#todo-quick-input').fill('把评估意见落成正式设计')
  await page.locator('.todo-capture').getByRole('button', { name: '添加', exact: true }).click(); await loaded()
  await page.getByRole('button', { name: '把评估意见落成正式设计', exact: true }).click()
  const dialog = page.getByRole('dialog')
  await dialog.getByRole('button', { name: '开始投入', exact: true }).click()
  await dialog.getByRole('button', { name: '正在计时', exact: true }).waitFor()
  assert.equal(requested.filter(r => r.path.endsWith('/start')).at(-1).body.expectedActiveId, null)
  assert.equal(find('new-1').plannedOn, null, 'effort is independent of the planned date')
  await dialog.getByRole('button', { name: '标记完成', exact: true }).click()
  await dialog.getByRole('button', { name: '重新打开', exact: true }).waitFor()
  await dialog.getByRole('button', { name: '重新打开', exact: true }).click()
  await dialog.getByRole('button', { name: '决定放下', exact: true }).waitFor()
  await dialog.getByRole('button', { name: '决定放下', exact: true }).click()
  await dialog.getByRole('button', { name: '重新打开', exact: true }).waitFor()
  await dialog.getByRole('button', { name: '关闭', exact: true }).click()
  checks.push('capture; start without scheduling; completion; reopen; drop')
  await page.getByRole('tab', { name: /^今天/ }).click(); await loaded()
  await page.locator('.todo-day-note textarea').fill('今天把一个想法，变成了真实可用的功能。')
  await page.getByRole('button', { name: '保存记录', exact: true }).click()
  await page.locator('.todo-day-note').getByText('已保存', { exact: true }).waitFor()
  assert.equal(await page.locator('.todo-day-note textarea').inputValue(), note.body)
  await page.getByRole('combobox', { name: '筛选项目', exact: true }).click()
  await page.getByRole('option', { name: 'Rukksh', exact: true }).click(); await loaded()
  assert.equal(await page.getByRole('button', { name: '傍晚去河边走走', exact: true }).count(), 0)
  await clearFilter()
  await page.getByRole('button', { name: '补记', exact: true }).click()
  await dialog.getByRole('combobox', { name: '关联待办', exact: true }).click()
  await page.getByRole('option', { name: '设计个人待办模块', exact: true }).click()
  await dialog.getByRole('textbox').last().fill('把需求梳理清楚')
  await dialog.getByRole('button', { name: '保存记录', exact: true }).click(); await loaded()
  await page.getByRole('button', { name: '设计个人待办模块', exact: true }).first().click()
  await dialog.getByRole('button', { name: '修正', exact: true }).last().click()
  const top = page.getByRole('dialog').last()
  await top.getByRole('button', { name: '删除记录', exact: true }).click()
  assert.equal(requested.filter(r => r.method === 'DELETE').length, 0)
  await page.getByRole('button', { name: '确认删除', exact: true }).click()
  await page.waitForFunction(() => document.querySelectorAll('.ui-float-window').length === 1)
  await page.getByRole('dialog').getByRole('button', { name: '关闭', exact: true }).click()
  checks.push('day note persistence; project filter; manual entry; focus correction and explicit deletion')
  failRead = true; await page.getByRole('button', { name: '刷新待办', exact: true }).click()
  await page.getByRole('alert').first().waitFor(); assert.ok(await page.locator('.todo-item').count() > 0)
  failRead = false; await page.getByRole('button', { name: '重试读取', exact: true }).click(); await loaded()
  rejectWrite = true
  await page.locator('.todo-item').filter({ has: page.getByRole('button', { name: '验证记忆隔离', exact: true }) }).getByRole('button', { name: '开始', exact: true }).click()
  await page.getByRole('alert').filter({ hasText: '记录已在其他页面更新' }).waitFor()
  await page.getByRole('button', { name: '重新读取', exact: true }).click(); await loaded()
  checks.push('read failure retains data; explicit retry; mutation conflict message')
  await page.getByRole('button', { name: '新建待办', exact: true }).click()
  await dialog.getByLabel('标题', { exact: true }).fill('整理迭代路线')
  await page.getByRole('button', { name: '新建项目', exact: true }).click()
  const projectEditor = page.getByRole('dialog', { name: '新建项目', exact: true })
  await projectEditor.getByLabel('项目名称', { exact: true }).fill('个人助手迭代')
  rejectProjectWrite = true
  await projectEditor.getByRole('button', { name: '创建项目', exact: true }).click()
  await projectEditor.getByRole('alert').filter({ hasText: '暂时无法创建项目' }).waitFor()
  assert.equal(await projectEditor.getByLabel('项目名称', { exact: true }).inputValue(), '个人助手迭代', 'failed creation retains the draft')
  await projectEditor.getByRole('button', { name: '创建项目', exact: true }).click()
  await projectEditor.waitFor({ state: 'hidden' })
  await dialog.getByRole('combobox', { name: '所属项目', exact: true }).filter({ hasText: '个人助手迭代' }).waitFor()
  await dialog.getByRole('button', { name: '创建待办', exact: true }).click()
  await page.getByRole('button', { name: '整理迭代路线', exact: true }).click()
  await dialog.getByLabel('标题', { exact: true }).fill('整理下一阶段迭代路线')
  await dialog.getByRole('button', { name: '新建项目', exact: true }).click()
  await projectEditor.getByLabel('项目名称', { exact: true }).fill('下一阶段')
  await projectEditor.getByRole('button', { name: '创建项目', exact: true }).click()
  await page.waitForFunction(() => document.querySelectorAll('.ui-float-window').length === 1)
  assert.equal(await dialog.getByLabel('标题', { exact: true }).inputValue(), '整理下一阶段迭代路线', 'inline project creation preserves unsaved todo fields')
  assert.match(await dialog.getByRole('combobox', { name: '所属项目', exact: true }).innerText(), /下一阶段/)
  await dialog.getByRole('button', { name: '保存修改', exact: true }).click()
  await page.waitForFunction(() => document.querySelector('.ui-float-window input')?.value === '整理下一阶段迭代路线' && ![...document.querySelectorAll('.ui-float-window button')].find(b => b.textContent === '保存修改')?.disabled)
  assert.equal(items.find(t => t.title === '整理下一阶段迭代路线').projectId, 'project-2')
  await dialog.getByRole('button', { name: '关闭', exact: true }).click()
  await clearFilter()
  checks.push('create project, retry retains draft, auto-select for new todo, inline project creation preserves todo edits')
  await page.getByRole('tab', { name: '时间分配', exact: true }).click()
  await page.locator('.todo-timeline-table').waitFor()
  assert.equal(await page.locator('.todo-timeline-tick').count(), 25)
  assert.match(await page.locator('.todo-timeline-tick').last().innerText(), /24:00/)
  assert.equal(await page.locator('.todo-timeline-table tr[data-todo-id="design"]').count(), 1)
  assert.equal(await page.locator('tr[data-todo-id="design"] .todo-timeline-bar').count(), 3, 'one task keeps three distinct effort bars')
  assert.ok(await page.locator('.todo-timeline-completed').count() > 0)
  assert.ok(await page.locator('.todo-timeline-future').count() > 0)
  const geometry = await page.locator('tr[data-todo-id="done"] .todo-timeline-bar').evaluate(el => ({ left: parseFloat(el.style.left), width: parseFloat(el.style.width) }))
  assert.ok(Math.abs(geometry.left - (9 + 25 / 60) / 24 * 100) < 0.001)
  assert.ok(Math.abs(geometry.width - 75 / 1440 * 100) < 0.001)
  await page.locator('tr[data-todo-id="design"] .todo-timeline-bar').first().click()
  await page.getByRole('article', { name: '选中投入记录' }).waitFor()
  await page.getByRole('article', { name: '选中投入记录' }).getByRole('button', { name: '修正投入', exact: true }).click()
  await dialog.getByRole('textbox').last().fill('把设计细节梳理清楚')
  await dialog.getByRole('button', { name: '保存记录', exact: true }).click()
  await page.waitForFunction(() => !document.querySelector('.ui-float-window'))
  await page.getByRole('article', { name: '选中投入记录' }).getByText('把设计细节梳理清楚', { exact: true }).waitFor()
  await page.getByRole('group', { name: '时间轴缩放' }).getByRole('button', { name: '2×', exact: true }).click()
  assert.ok(await page.locator('.todo-timeline-scroll').evaluate(el => el.scrollWidth > el.clientWidth), 'zoom increases timeline resolution')
  await page.locator('.todo-timeline-scroll').evaluate(el => { el.scrollLeft = 350 })
  assert.ok(await page.locator('.todo-timeline-scroll').evaluate(el => Math.abs(el.querySelector('tbody th').getBoundingClientRect().left - el.getBoundingClientRect().left) <= 2), 'task labels remain frozen while scrolling time')
  await page.getByRole('group', { name: '时间轴缩放' }).getByRole('button', { name: '全天', exact: true }).click()
  await page.locator('.todo-timeline-scroll').evaluate(el => { el.scrollLeft = 0 })
  await page.locator('.todo-time-allocation').screenshot({ path: path.join(output, 'time-allocation.png') })
  await page.getByRole('button', { name: '前一天', exact: true }).click()
  await page.waitForFunction(() => document.querySelector('.todo-time-allocation header p')?.textContent.includes('2026-10-15'))
  assert.equal(await page.locator('.todo-timeline-future').count(), 0)
  await page.getByRole('button', { name: '今天', exact: true }).click()
  await page.waitForFunction(() => document.querySelector('.todo-time-allocation header p')?.textContent.includes('2026-10-16'))
  checks.push('task rows and top time axis; exact bar geometry; separate sessions in one row; completion markers; bar inspection and editing; zoom and frozen task labels; date navigation')
  await page.getByRole('tab', { name: '月度回顾', exact: true }).click()
  await page.locator('.todo-review-stats').waitFor()
  await page.screenshot({ path: path.join(output, 'review.png'), fullPage: true })
  await Promise.all([
    page.waitForResponse(r => r.url().includes('/api/todos/review?') && r.url().includes('2026-09')),
    page.getByRole('button', { name: '上个月', exact: true }).click(),
  ])
  checks.push('history, footprints and month navigation')
  for (const scheme of ['light', 'dark']) {
    await page.evaluate(mode => localStorage.setItem('rukksh.appearance', mode), scheme)
    await reloadTab(page, '#/todos/tasks'); await loaded()
    assert.equal(await page.locator('html').getAttribute('data-scheme'), scheme)
    const tiny = await page.locator('.personal-todo-page').evaluate(root => [...root.querySelectorAll('*')].filter(el => [...el.childNodes].some(n => n.nodeType === Node.TEXT_NODE && n.textContent.trim()) && parseFloat(getComputedStyle(el).fontSize) < 12).map(el => el.tagName + ':' + el.textContent.slice(0, 25)))
    assert.deepEqual(tiny, [], `${scheme}: no routine text below 12px`)
    for (const width of [1440, 850, 390, 320]) {
      await page.setViewportSize({ width, height: 1050 })
      await page.locator('.todo-item-title').first().waitFor()
      if (scheme === 'light' && (width === 1440 || width === 390)) await page.locator('.todo-daily-effort').screenshot({ path: path.join(output, `daily-summary-${width}.png`) })
      const overflow = await page.locator('.personal-todo-page').evaluate(el => ({ width: el.clientWidth, scroll: el.scrollWidth }))
      if (overflow.scroll > overflow.width + 1) {
        await page.screenshot({ path: path.join(output, 'overflow.png'), fullPage: true })
        console.log(await page.locator('.personal-todo-page').evaluate(root => [...root.querySelectorAll('*')].filter(el => el.getBoundingClientRect().right > root.getBoundingClientRect().right + 1).map(el => ({ tag: el.tagName, class: el.className, text: el.textContent.slice(0, 30), width: el.getBoundingClientRect().width, right: el.getBoundingClientRect().right })).slice(0, 12)))
      }
      assert.ok(overflow.scroll <= overflow.width + 1, `${scheme}/${width}: ${JSON.stringify(overflow)}`)
      await page.getByRole('tab', { name: '时间分配', exact: true }).click()
      await page.locator('.todo-timeline-table').waitFor()
      if (!await page.locator('.personal-todo-page').evaluate(el => el.scrollWidth <= el.clientWidth + 1)) {
        await page.screenshot({ path: path.join(output, 'time-overflow.png'), fullPage: true })
        console.log(await page.locator('.personal-todo-page').evaluate(root => [...root.querySelectorAll('*')].filter(el => el.getBoundingClientRect().right > root.getBoundingClientRect().right + 1).map(el => ({ tag: el.tagName, class: el.className, text: el.textContent.slice(0, 30), width: el.getBoundingClientRect().width })).slice(0, 15)))
      }
      assert.equal(await page.locator('.personal-todo-page').evaluate(el => el.scrollWidth <= el.clientWidth + 1), true, `${scheme}/${width}: time table reflow`)
      await page.getByRole('tab', { name: /^今天/ }).click(); await loaded()
      if (width === 1440) await page.screenshot({ path: path.join(output, `${scheme}.png`), fullPage: true })
    }
  }
  await page.setViewportSize({ width: 1024, height: 1000 })
  await reloadTab(page, '#/todos/tasks'); await loaded()
  await page.locator('.personal-todo-page').evaluate(root => {
    const values = [...root.querySelectorAll('*')].map(el => [el, parseFloat(getComputedStyle(el).fontSize)])
    values.forEach(([el, size]) => { el.style.fontSize = size * 2 + 'px' })
  })
  assert.equal(await page.locator('.personal-todo-page').evaluate(el => el.scrollWidth <= el.clientWidth + 1), true, '200% text reflow')
  items = []; focus = []; note = { day: '2026-10-16', body: '', version: -1 }
  await reloadTab(page, '#/todos/tasks'); await loaded()
  await page.getByText('今天还没有安排。', { exact: true }).waitFor()
  await page.getByRole('button', { name: '新建待办', exact: true }).click()
  await page.getByRole('dialog').getByLabel('标题', { exact: true }).fill('从空白开始的新想法')
  await page.getByRole('dialog').getByRole('button', { name: '创建待办', exact: true }).click()
  await page.getByRole('tab', { name: /^全部待办/ }).click(); await loaded()
  await page.getByRole('button', { name: '从空白开始的新想法', exact: true }).waitFor()
  checks.push('empty data onboarding, light and dark at four widths, 320px and 200% text reflow')
  assert.deepEqual(errors, [])
  console.log(JSON.stringify({ checks, schemes: 2, widths: [1440, 850, 390, 320], errors, output }, null, 2))
} finally { await browser.close() }
