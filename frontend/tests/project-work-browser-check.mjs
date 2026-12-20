import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const root = fileURLToPath(new URL('../', import.meta.url))
const dist = path.resolve(root, 'dist')
const output = path.resolve(root, '../backend/target/project-work-browser-check')
await fs.mkdir(output, { recursive: true })
const require = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || root, 'package.json'))
const { chromium } = require('playwright')
const browser = await chromium.launch({ channel: 'chrome', headless: true })
const project = { id: 'p', name: '跨会话工作', status: 'active', kind: 'software', note: '验证项目持续推进', updatedAt: Date.now() }
const errors = []
try {
  for (const width of [1440,390]) {
    const page = await browser.newPage({ viewport: { width, height: 920 } })
    page.setDefaultTimeout(6500)
    page.on('pageerror', e => errors.push(e.message))
    await page.addInitScript(dark => localStorage.setItem('rukksh.theme.v4', JSON.stringify({
      v: 4, themeId: 'old', schemeMode: dark ? 'dark' : 'light', override: { seed: {} }, mono: {},
    })), width < 400)
    let board, last
    const task = { id:'t1', title:'开发任务恢复功能', version:4, projectId:'p', projectName:project.name, projectStatus:'active',
      state:'ready', plannedOn:'2026-12-15', dueAt:null, note:'验收恢复结果', createdAt:1, updatedAt:1, spentMillis:0 }
    let projectManaged = true
    let deleteAttempts = 0, deleted = false
    await page.route('**/*', async route => {
      const r = route.request(), url = new URL(r.url()), p = url.pathname
      if (url.origin !== 'http://work.test') return route.abort()
      if (!p.startsWith('/api/')) {
        const file = path.resolve(dist, p === '/' ? 'index.html' : '.' + p)
        if (!file.startsWith(dist + path.sep)) return route.abort()
        return route.fulfill({ path: file })
      }
      const json = data => route.fulfill({ json: data })
      if (p === '/api/auth/me') return json({ id: 'me', role: 'admin' })
      if (p === '/api/settings') return json({ models: [], embedding: { mode: 'llm' }, rerank: { mode: 'off' } })
      if (p.endsWith('/stream')) return route.fulfill({ contentType: 'text/event-stream', body: '' })
      if (p === '/api/agents/peers') return json([{ id: 'builtin', builtin: true, name: 'Atlas', terminals: [], sort: 0 }])
      if (p === '/api/sessions') return json([
        { id: 's', projectId: 'p', title: '项目讨论', agentId: 'builtin', updatedAt: new Date().toISOString() },
        { id: 'off', projectId: 'p', title: '临时讨论', memoryOff: true },
        { id: 'outside', projectId: 'q', title: '其他项目讨论' },
        { id: 'wrong', projectId: 'p', title: '其他成员讨论', agentId: 'someone-else' },
      ])
      if (p === '/api/sessions/s/messages') return json([{ id: 1, role: 'assistant', content: '已打开指定会话' }])
      if (p === '/api/sessions/s/config') return json({ id: 's', projectId: 'p' })
      if (p === '/api/projects/workspace-bindings') return json([{ projectId: 'p', repositoryId: 'repo', workspaceId: 'docker', workspaceName: 'Docker', directory: 'app', enabled: true }])
      if (p === '/api/coding/projects') return json([{ id: 'repo', name: 'app', workspaceId: 'docker', workspaceName: 'Docker', directory: 'app', enabled: true, validationCommand: 'npm test' }])
      if (p === '/api/coding/capabilities') return json({ enabled: true, maxRunMinutes: 30, agent: { id: 'builtin', name: 'Atlas' } })
      const run = { id: 'run1', repositoryId: 'repo', prompt: '开发任务恢复功能', mode: 'EXECUTE', runner: 'WORKSPACE', status: 'REVIEWABLE',
        attempt: 1, round: 4, validationStatus: 'PASSED', artifactHash: 'ab'.repeat(32), answer: '已补测试。', createdAt: Date.now(), updatedAt: Date.now() }
      if (p === '/api/coding/runs') return json([run])
      if (p === '/api/coding/runs/run1') return json(run)
      if (p === '/api/coding/runs/run1/permissions') return json({ autoReview: true, projectManaged })
      if (p === '/api/coding/projects/repo/files') return json({ path: '.', entries: [] })
      if (p === '/api/coding/runs/run1/diff') return json({ artifactHash: run.artifactHash, changes: [{ path: 'restore.ts', kind: 'modified' }], patch: '+restoreTasks()', truncated: false })
      if (p === '/api/projects/p' && r.method() === 'DELETE') {
        deleteAttempts++
        if (deleteAttempts === 1) return route.fulfill({ status: 409, json: { error: '关联群聊正在更新，请稍后重试' } })
        deleted = true
        return json({ changed: 1 })
      }
      if (p === '/api/projects') return json(deleted ? [] : [project])
      if (p === '/api/todos/projects') return json(deleted
        ? [{ ...project, status: 'deleted', openCount: 1, doingCount: 1, completedCount: 0, droppedCount: 0, spentMillis: 60000 }] : [])
      if (p === '/api/todos/overview') return json({ items: [task], projects: [project], today:'2026-12-15',
        now:Date.now(),dayStart:Date.now(),dayEnd:Date.now()+86400000,todayFocus:[],active:null,dayNote:{body:'',version:-1} })
      if (p === '/api/todos/t1') return json({ item:task, events:[], focus:[], sessions:[{ id:'s', title:'项目讨论' }] })
      if (p === '/api/project-work' && r.method() === 'GET') return json(board ? [board] : [])
      if (p === '/api/project-work/inbox') return json(board ? [{ ...board.goal, project: project.name,
        agent: board.agent, title: board.decisions[0]?.question ?? board.goal.objective }] : [])
      if (p === '/api/project-work') {
        board = { goal: { ...r.postDataJSON(), id: 'g', phase: 'discover', version: 0 }, agent: 'Atlas', project: project.name,
          decisions: [], attempts: [], items: [], automatic: '负责人心跳未开启' }
        if (board.goal.reportSession === 's') board.channel = { sessionId: 's', title: '项目讨论', valid: true }
        board.coding = board.goal.coding
        if (board.goal.todoId) task.activeGoalId = board.goal.id
        return json(board.goal)
      }
      if (p === '/api/project-work/g') {
        last = r.postDataJSON()
        if (last.action === 'run') {
          board.goal.phase = 'waiting'
          board.items = [{ id: 1, title: '检查任务恢复', reason: '关闭会话后进度可能丢失', status: 'done', plan: '检查持久化\n核对跨会话行为',
            criteria: '可追踪阶段状态', report: '建议将项目事项与临时清单分离，按事项保存执行记录。', evidence: '项目 · 验证项目持续推进', review: '验收通过' }]
          board.decisions = [{ id: 9, kind: 'next', question: '下一步是否评估自动提醒？', recommendation: '建议先分析提醒频率。' }]
          if (board.coding) {
            board.runs = [{ itemId: 1, runId: 'run1', artifactHash: 'ab'.repeat(32), validation: 'PASSED', verdict: 'pass' }]
            Object.assign(board.items[0], { todoId:board.goal.todoId, status: 'review', report: '修复跨会话恢复并补充回归测试。', evidence: '测试 PASSED · 2 个文件 · ' + board.runs[0].artifactHash })
            board.decisions = [{ id: 12, kind: 'apply', question: '是否应用该版本？', recommendation: '检查差异' }]
          }
        } else if (last.action === 'redirect') {
          board.goal.phase = 'discover'
          board.goal.direction = last.note
          board.decisions[0].answer = 'redirect'
        } else board.goal.paused = last.action === 'pause'
        board.goal.version++
        return json(board.goal)
      }
      return json([])
    })
    await page.goto('http://work.test/#/todos/projects?project=p')
    const section = page.locator('.pw-section')
    const click = name => section.getByRole('button', { name, exact: true }).click()
    await click('设立目标')
    await section.getByLabel('项目目标').fill('评估跨会话项目进度')
    await section.getByRole('combobox', { name: '汇报会话' }).click()
    await page.getByRole('option', { name: /项目讨论/ }).waitFor()
    assert.equal(await page.getByRole('option', { name: /临时讨论|其他项目讨论|其他成员讨论/ }).count(), 0)
    await page.getByRole('option', { name: /项目讨论/ }).click()
    await section.getByRole('combobox', { name: '自主等级' }).click()
    await page.getByRole('option', { name: /D · 持续推进/ }).click()
    await section.locator('form').getByRole('button', { name: '设立目标' }).click()
    await click('暂停')
    await click('恢复')
    await click('立即推进')
    assert.equal(board.goal.mode, 'D')
    assert.equal(board.goal.reportSession, 's')
    await section.getByText('下一步是否评估自动提醒？').waitFor()
    await page.goto('http://work.test/#/todos')
    const shortcuts = page.getByRole('navigation', { name: '工作入口' })
    await shortcuts.waitFor()
    assert.deepEqual(await shortcuts.getByRole('link').evaluateAll(links =>
      links.map(a => [a.innerText, a.getAttribute('href')])), [['项目', '#/todos/projects'], ['待办', '#/todos/tasks']])
    await page.locator('.pw-inbox a').waitFor()
    await page.screenshot({ path: path.join(output, 'work-home-' + width + '.png'), animations: 'disabled' })
    await page.locator('.pw-inbox a').click()
    await section.getByText('验收通过').waitFor()
    assert.ok(await section.evaluate(el => el.scrollWidth <= el.clientWidth + 1))
    await section.screenshot({ path: path.join(output, width + '.png') })
    await section.getByLabel('调整方向').fill('改为评估恢复耗时')
    await click('调整方向')
    await section.getByText(/当前方向/).waitFor()
    assert.deepEqual(last, { action: 'redirect', decisionId: 9, version: 3, note: '改为评估恢复耗时' })
    await section.getByRole('link', { name: /汇报会话/ }).click()
    await page.getByText('已打开指定会话', { exact: true }).waitFor()
    await page.goto('http://work.test/#/todos/projects?project=p')
    board = undefined
    await click('刷新进展')
    await click('设立目标')
    await section.getByRole('combobox', { name: '目标来源' }).click()
    await page.getByRole('option', { name: /开发任务恢复功能/ }).click()
    await section.getByRole('combobox', { name: '自主等级' }).click()
    await page.getByRole('option', { name: /D · 持续推进/ }).click()
    await section.getByText('委托 Coding Agent 开发与测试').click()
    const test = section.getByLabel('固定测试命令')
    assert.equal(await test.inputValue(), 'npm test')
    assert.equal(await test.isEditable(), false)
    const auto = section.getByRole('checkbox', { name: /允许将/ })
    assert.equal(await auto.isChecked(), false)
    await section.getByText(/允许将通过/).click()
    assert.equal(await auto.isChecked(), true)
    await section.getByRole('combobox', { name: '自主等级' }).click()
    await page.getByRole('option', { name: /C · 执行交审/ }).click()
    await section.getByText('委托 Coding Agent 开发与测试').click()
    assert.equal(await auto.count(), 0)
    await section.locator('form').getByRole('button', { name: '设立目标' }).click()
    await click('立即推进')
    assert.equal(board.goal.reportSession, 'new')
    assert.equal(board.goal.todoId,task.id)
    assert.equal(board.goal.todoVersion,task.version)
    assert.equal(board.goal.objective,task.title)
    assert.equal(await section.getByRole('link',{name:'查看待办'}).getAttribute('href'),'#/todos/tasks?project=p&todo=t1')
    assert.deepEqual(board.coding, { repositoryId: 'repo', command: 'npm test', autoApply: false })
    const link = section.getByRole('link', { name: /在 IDE 查看变更/ }).first()
    assert.equal(await link.getAttribute('href'), '#/coding?project=repo&run=run1&globalProject=p')
    assert.match(await link.innerText(), /测试通过.*审查通过/)
    assert.ok(await section.evaluate(el => el.scrollWidth <= el.clientWidth + 1))
    await section.screenshot({ path: path.join(output, 'coding-' + width + '.png') })
    await link.click()
    const back = page.getByRole('link', { name: /返回项目看板/ })
    await back.waitFor()
    await page.getByRole('button', { name: '查看代码差异', exact: true }).click()
    await page.locator('.coding-patch').getByText('+restoreTasks()').waitFor()
    assert.equal(await page.getByRole('button', { name: /审阅并应用|查看变更并应用/, includeHidden: true }).count(), 0)
    if (!await back.isVisible()) await page.getByRole('button', { name: 'Agent 对话', exact: true }).click()
    await back.click()
    await Promise.all([page.waitForResponse(r => r.url().endsWith('/api/project-work/g')), click('批准应用此版本')])
    assert.deepEqual(last, { action: 'approve', version: 1, decisionId: 12 })
    // The standard IDE remains interactive when the same kind of task is launched outside project work.
    projectManaged = false
    await page.goto('http://work.test/#/coding?project=repo&run=run1')
    await page.getByRole('button', { name: /查看变更并应用/ }).waitFor()
    assert.equal(await page.getByRole('link', { name: /返回项目看板/ }).count(), 0)
    await page.getByLabel('编程任务或补充指令').waitFor()
    await page.goto('http://work.test/#/todos/tasks?project=p&todo=t1')
    await page.getByRole('link',{name:/项目推进中.*查看进展/}).waitFor()
    assert.equal(await page.getByRole('button',{name:'标记完成'}).count(),0)
    assert.equal(await page.getByRole('link',{name:/项目讨论/}).getAttribute('href'),'#/?workChat=s')
    assert.ok(await page.locator('.todo-form').evaluate(el=>el.scrollWidth<=el.clientWidth+1))
    await page.screenshot({path:path.join(output,'shared-detail-'+width+'.png')})
    assert.equal(await page.locator('.todo-form input').first().isEditable(),false)
    await page.getByRole('link',{name:/项目推进中.*查看进展/}).click()
    await section.getByRole('link',{name:'查看待办'}).click()
    await page.getByRole('link',{name:/项目推进中.*查看进展/}).waitFor()
    await page.goto('http://work.test/#/todos/projects?project=p')
    const remove = page.getByRole('button', { name: '删除项目', exact: true })
    await remove.click()
    const dialog = page.getByRole('alertdialog')
    await dialog.getByText(/跨会话工作.*知识文档/).waitFor()
    assert.equal(await dialog.getByRole('button', { name: '取消' }).evaluate(b => b === document.activeElement), true)
    await page.keyboard.press('Escape')
    await dialog.waitFor({ state: 'hidden' })
    assert.equal(deleteAttempts, 0)
    await remove.click()
    await dialog.getByRole('button', { name: '确认删除' }).click()
    await dialog.getByRole('alert').filter({ hasText: '关联群聊正在更新' }).waitFor()
    assert.equal(deleteAttempts, 1)
    assert.equal(await dialog.evaluate(el => el.scrollWidth <= el.clientWidth + 1), true)
    await page.screenshot({ path: path.join(output, 'delete-' + width + '.png') })
    await dialog.getByRole('button', { name: '重试删除' }).click()
    await page.getByText('还没有项目。').waitFor()
    assert.equal(deleteAttempts, 2)
    assert.equal(await page.locator('.work-projects__row').count(), 0)
    await page.getByRole('combobox', { name: '项目状态' }).click()
    await page.getByRole('option', { name: '已删除' }).click()
    await page.locator('.work-projects__row').filter({ hasText: '跨会话工作' }).click()
    await page.getByText('项目已删除，仍可查看关联的待办和投入记录。').waitFor()
    assert.equal(await remove.count(), 0)
    assert.equal(await section.count(), 0)
    await page.close()
  }
  assert.deepEqual(errors, [])
  console.log('Project goal, pause/resume, report, inbox, IDE permissions, review, decision, deletion and history passed (1440px, 390px)')
} finally { await browser.close() }
