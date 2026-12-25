import assert from 'node:assert/strict'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const require = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))
const { chromium, webkit } = require('playwright')
const engine = process.env.RUKKSH_BROWSER || 'chromium'
assert.ok(['chromium', 'webkit'].includes(engine))
const browser = await (engine === 'webkit' ? webkit.launch({ headless: true }) : chromium.launch({ channel: 'chrome', headless: true }))
const dist = path.resolve(process.env.RUKKSH_FRONTEND_DIST || path.join(frontend, 'dist'))

try {
  for (const variant of ['light', 'dark', 'system']) {
    const context = await browser.newContext({ viewport: { width: 1800, height: 1033 }, deviceScaleFactor: 2 })
    await context.addInitScript(mode => {
      window.__RUKKSH_LOCAL_TOKEN__ = 'fixture-token'
      window.__TAURI_INTERNALS__ = {}
      localStorage.setItem('rukksh.appearance', mode)
    }, variant)
    const errors = []
    let failedAvatarRequests = 0
    const sessions = [{ id: 'home-session', title: '首页切换测试', generating: false }]
    let rows = [{ id: 1, role: 'user', content: '保留原来的会话' }, { id: 2, role: 'assistant', content: '历史回复' }]
    const page = await context.newPage()
    page.setDefaultTimeout(10000)
    page.on('pageerror', error => errors.push(error.message))
    await context.route('**/*', async route => {
      const request = route.request(), url = new URL(request.url()), p = url.pathname
      if (url.origin !== 'http://home-navigation.test') return route.abort()
      if (p === '/missing-avatar.png') {
        failedAvatarRequests++
        return route.fulfill({ status: 404, body: '' })
      }
      if (!p.startsWith('/api/')) {
        const file = path.resolve(dist, p === '/' ? 'index.html' : '.' + p)
        if (!file.startsWith(dist + path.sep)) return route.abort()
        try { return await route.fulfill({ path: file }) } catch { return route.fulfill({ status: 404, body: '' }) }
      }
      const json = data => route.fulfill({ json: data })
      if (p === '/api/auth/me') return json({
        id: 'fixture', username: 'fixture', nickname: '测试用户',
        avatarUrl: { light: '', dark: '  ', system: '/missing-avatar.png' }[variant],
      })
      if (p === '/api/events/stream') return route.fulfill({ contentType: 'text/event-stream', body: '' })
      if (p === '/api/settings') return json({ models: [], defaultModelId: 'env', embedding: { mode: 'llm' }, rerank: { mode: 'off' } })
      if (p === '/api/sessions/home-session/agent-messages/42/conversation') return json({
        agentA: { id: 'builtin', name: '主助手' }, agentB: { id: 'peer', name: '同伴' }, messages: [],
      })
      if (p === '/api/prompts') return json({ categories: [] })
      if (p === '/api/search') {
        const { query, scope } = request.postDataJSON()
        if (query === '故障演练') return route.fulfill({ status: 503, json: { message: '检索服务暂不可用' } })
        return json({
          query, graph: { nodes: [], edges: [] }, web: { enabled: false, results: [] },
          hits: [{ kind: scope === 'RAG' ? 'chunk' : 'doc', title: '本地搜索结果', snippet: query, source: 'doc',
            sourceRef: '1', chunkId: 1, url: null, score: 1, matched: [] }],
        })
      }
      if (p === '/api/sessions' && request.method() === 'POST') {
        const session = { id: `new-session-${sessions.length}`, title: '新会话', generating: false }
        sessions.push(session); rows = []
        return json(session)
      }
      if (p === '/api/sessions') return json(sessions)
      if (p.endsWith('/config')) return json(sessions.find(s => p.includes(s.id)) || sessions[0])
      if (p.endsWith('/messages')) return json(rows)
      if (p.endsWith('/live')) return json({ running: false, content: '', trace: [] })
      return json([])
    })
    await page.goto('http://home-navigation.test/#/')
    const current = page.locator('main.sl-chat__main')
    await current.waitFor()
    const account = page.getByRole('button', { name: '用户', exact: true })
    await account.locator('svg').waitFor()
    assert.equal(await account.textContent(), '')
    await account.click()
    const identity = page.locator('.sl-agents__account-identity')
    await identity.locator('svg').waitFor()
    assert.equal(await identity.textContent(), '测试用户')
    assert.equal(failedAvatarRequests, variant === 'system' ? 1 : 0)
    await account.click()
    const draft = current.locator('.sl-chat__composer textarea')
    const button = name => current.getByRole('button', { name, exact: true })
    const history = async () => {
      await button('历史对话').click()
      await current.getByRole('dialog').getByText(sessions[0].title,{ exact:true }).click()
      await current.getByText('历史回复',{exact:true}).waitFor()
    }
    const measureWelcomeLayout = () => current.evaluate(el => {
      const header = el.querySelector('.sl-chat__header')?.getBoundingClientRect()
      const body = el.querySelector('.sl-chat__body')?.getBoundingClientRect()
      const welcome = el.querySelector('.sl-chat__welcome')?.getBoundingClientRect()
      const composer = el.querySelector('.sl-chat__composearea')?.getBoundingClientRect()
      return {
        headerBottom: header?.bottom ?? 0,
        bodyTop: body?.top ?? 0,
        bodyHeight: body?.height ?? 0,
        welcomeTop: welcome?.top ?? 0,
        composerTop: composer?.top ?? 0,
      }
    })
    const assertTemporaryFloatsWithoutShift = async label => {
      const before = await measureWelcomeLayout()
      const checkbox = current.getByRole('checkbox',{name:'临时'})
      await checkbox.check()
      const banner = current.locator('.sl-chat__banner').filter({ hasText: /不使用个人记忆与经验/ })
      await banner.waitFor({ state: 'visible' })
      const after = await measureWelcomeLayout()
      assert.ok(Math.abs(after.bodyTop - before.bodyTop) <= 0.5, `${label}: bodyTop shifted (${before.bodyTop} -> ${after.bodyTop})`)
      assert.ok(Math.abs(after.bodyHeight - before.bodyHeight) <= 0.5, `${label}: bodyHeight shifted (${before.bodyHeight} -> ${after.bodyHeight})`)
      assert.ok(Math.abs(after.welcomeTop - before.welcomeTop) <= 0.5, `${label}: welcomeTop shifted (${before.welcomeTop} -> ${after.welcomeTop})`)
      assert.ok(Math.abs(after.composerTop - before.composerTop) <= 0.5, `${label}: composerTop shifted (${before.composerTop} -> ${after.composerTop})`)
      const overlay = await current.evaluate(el => {
        const stack = el.querySelector('.sl-chat__banners')
        const note = el.querySelector('.sl-chat__banner')
        if (!stack || !note) return null
        const stackStyle = getComputedStyle(stack)
        const noteRect = note.getBoundingClientRect()
        const mainRect = el.getBoundingClientRect()
        return {
          position: stackStyle.position,
          pointerEvents: stackStyle.pointerEvents,
          top: noteRect.top,
          left: noteRect.left,
          right: noteRect.right,
          mainLeft: mainRect.left,
          mainRight: mainRect.right,
        }
      })
      assert.ok(overlay, `${label}: floating banner wrapper missing`)
      assert.equal(overlay.position, 'absolute', `${label}: banner wrapper must be absolutely positioned`)
      assert.equal(overlay.pointerEvents, 'none', `${label}: banner wrapper should pass surrounding pointer events through`)
      assert.ok(overlay.top >= before.headerBottom - 8, `${label}: banner overlaps header`)
      assert.ok(overlay.left >= overlay.mainLeft - 1 && overlay.right <= overlay.mainRight + 1, `${label}: banner overflows main container`)
      assert.ok(await current.evaluate(el => el.scrollWidth <= el.clientWidth + 1), `${label}: horizontal overflow while banner is shown`)
    }
    await history()
    await draft.fill('保留会话草稿')
    await button('新对话').click()
    assert.equal(await draft.inputValue(),'')
    await assertTemporaryFloatsWithoutShift(`${variant}:desktop`)
    rows.push({ id:3, role:'assistant', content:'后台投递的新消息' })
    await history()
    await current.getByText('后台投递的新消息',{exact:true}).waitFor()
    assert.equal(await draft.inputValue(),'保留会话草稿')
    assert.equal(await button('回退重发').count(),1)
    assert.equal(await button('从这里分支').count(),2)
    assert.equal(await button('回答依据').count(),2)
    await page.setViewportSize({width:390,height:844})
    await button('新对话').click()
    await current.getByRole('checkbox',{name:'临时'}).waitFor()
    assert.equal(await current.getByRole('checkbox',{name:'临时'}).isChecked(),false)
    await assertTemporaryFloatsWithoutShift(`${variant}:narrow`)
    await current.getByRole('checkbox',{name:'临时'}).uncheck()
    await current.locator('.sl-chat__banner').waitFor({ state: 'hidden' })
    assert.ok(await current.evaluate(el=>el.scrollWidth <= el.clientWidth+1))
    rows.push({ id: 4, role: 'assistant', kind: 'agent_message_sent', content: JSON.stringify({ id: 42, recipientId: 'peer', recipientName: '同伴' }) })
    await history()
    assert.equal(await draft.inputValue(),'保留会话草稿')
    await button('展开会话列表').click()
    await page.getByRole('button', { name: '搜索', exact: true }).click()
    const search = page.locator('#rukksh-home-search')
    const input = search.getByLabel('搜索关键词')
    await input.fill('站内搜索')
    await search.getByRole('button', { name: '知识库', exact: true }).click()
    await search.getByText('本地搜索结果', { exact: true }).waitFor()
    await input.fill('故障演练')
    await input.press('Enter')
    await search.getByRole('alert').filter({ hasText: '搜索失败' }).waitFor()
    await search.getByRole('button', { name: '重试' }).click()
    await search.getByRole('alert').waitFor()
    await page.keyboard.press('Escape')
    await search.waitFor({ state: 'detached' })
    assert.equal(page.url(), 'http://home-navigation.test/#/')
    assert.equal(await draft.inputValue(), '保留会话草稿')
    await current.getByRole('link', { name: /查看 Agent 会话/ }).click()
    await page.getByRole('region', { name: 'Agent 通信记录' }).getByText('同伴').waitFor()
    assert.match(new URL(page.url()).hash, /^#\/agent-conversation\?/)
    await page.locator('.sl-page__back').click()
    await current.getByText('历史回复', { exact: true }).waitFor()
    assert.equal(page.url(), 'http://home-navigation.test/#/')
    assert.deepEqual(errors,[])
    await context.close()
    console.log(engine,variant,'AgentHome navigation, draft, controls, narrow layout and home search passed')
  }
} finally { await browser.close() }
