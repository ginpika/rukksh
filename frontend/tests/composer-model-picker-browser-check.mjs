import assert from 'node:assert/strict'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const dist = path.resolve(process.env.RUKKSH_FRONTEND_DIST || path.join(frontend, 'dist'))
const require = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))
const { chromium } = require('playwright')
const browser = await chromium.launch({ channel: 'chrome', headless: true })
const event = (name, data) => `event: ${name}\ndata: ${JSON.stringify(data)}\n\n`
const isTransparent = color => color === 'rgba(0, 0, 0, 0)' || color === 'transparent'

try {
  for (const { width, scheme } of [{ width: 1440, scheme: 'light' }, { width: 1440, scheme: 'dark' }, { width: 390, scheme: 'light' }, { width: 320, scheme: 'dark' }]) {
    const context = await browser.newContext({ viewport: { width, height: 1000 } })
    await context.addInitScript(mode => {
      localStorage.setItem('rukksh.appearance', mode)
    }, scheme)
    const page = await context.newPage()
    page.setDefaultTimeout(8000)
    const errors = [], submissions = [], usageQueries = []
    const sessions = [], messages = [], toolQueries = []
    const calls = [{ name: 'read_work_project', args: '{"projectId":"alpha"}' },
      { name: 'read_work_project', args: '{"projectId":"beta"}' }]
    const outputs = ['{"name":"工作台","progress":"第一阶段已完成"}', '<b>第二个项目</b>' + 'x'.repeat(280)]
    let rejectSetting = false
    page.on('pageerror', error => errors.push(error.message))
    await context.route('**/*', async route => {
      const request = route.request(), url = new URL(request.url()), p = url.pathname
      if (url.origin !== 'http://composer-model.test') return route.abort()
      if (!p.startsWith('/api/')) {
        const file = path.resolve(dist, p === '/' ? 'index.html' : '.' + p)
        if (!file.startsWith(dist + path.sep)) return route.abort()
        try { return await route.fulfill({ path: file }) }
        catch { return route.fulfill({ status: 404, body: '' }) }
      }
      const json = value => route.fulfill({ json: value })
      if (p === '/api/auth/me') return json({ id: 'fixture', username: 'fixture', nickname: '验收用户' })
      if (p.includes('/events')) return route.fulfill({ contentType: 'text/event-stream', body: '' })
      if (p === '/api/settings') return json({
        models: [
          { id: 'env', name: 'DeepSeek 官方', model: 'deepseek-flash', contextWindow: 100000, reasoningEfforts: ['low', 'high', 'max'] },
          { id: 'neon', name: 'Gemini 4 Neon', model: 'gemini-4-neon', reasoningEfforts: ['low', 'medium', 'high', 'xhigh'] },
          { id: 'plain', name: '标准对话端点', model: 'gpt-plain-v1', reasoningEfforts: [] },
        ],
        defaultModelId: 'env', embedding: { mode: 'llm' }, rerank: { mode: 'off' },
      })
      if (p === '/api/agents/peers') return json([{ id: 'builtin', name: '助手', builtin: true, modelId: null }])
      if (p.endsWith('/context-usage')) {
        usageQueries.push(url.search)
        return json({
          windowTokens: url.searchParams.get('modelId') === 'neon' ? 50000 : 100000,
          systemTokens: 4390, dialogueTokens: 24800, contextTokens: 3260, toolTokens: 7330,
          retainedTurns: 6, compactedMessages: 24, lastInputTokens: 37129,
          overheadTokens: 220, reservedOutputTokens: 4096, safetyTokens: 5000,
        })
      }
      if (p === '/api/sessions' && request.method() === 'POST') {
        sessions.push({ id: 'fixture-session', title: '高级模式验收', agentId: 'builtin', generating: false })
        return json(sessions[0])
      }
      if (p === '/api/sessions') return json(sessions)
      if (p === '/api/sessions/fixture-session/messages') return json(messages)
      if (p === '/api/sessions/fixture-session/messages/15/tools/0') return json({ result: null })
      if (p.startsWith('/api/sessions/fixture-session/messages/13/tools/')) {
        const index = Number(p.split('/').at(-1))
        toolQueries.push(index)
        return json({ result: outputs[index] })
      }
      if (p === '/api/sessions/fixture-session/config') {
        if (rejectSetting) return route.fulfill({ status: 409, json: { message: '保存冲突' } })
        for (const [key, value] of Object.entries(request.postDataJSON())) if (value !== null) sessions[0][key] = value
        return json(sessions[0])
      }
      if (p.endsWith('/live')) return json({ running: false, content: '', trace: [] })
      if (p === '/api/chat/stream') {
        submissions.push(request.postDataJSON())
        return route.fulfill({ contentType: 'text/event-stream', body:
          event('meta', { sessionId: 'fixture-session', messageId: 1 }) +
          event('done', { sessionId: 'fixture-session', messageId: 1, message: '收到', success: true }),
        })
      }
      return json([])
    })

    await page.goto('http://composer-model.test/#/')
    const trigger = page.getByRole('button', { name: /^选择推理强度/ })
    const slider = page.getByRole('slider', { name: '推理强度', exact: true })
    const composer = page.getByRole('textbox', { name: '给 助手 发消息', exact: true })
    const panel = page.locator('.sl-model__panel')
    const ring = page.getByRole('button', { name: /^上下文占用/ })
    const detail = page.locator('.sl-context__tip')
    const fill = panel.locator('.sl-model__track-fill')
    const runningEffects = () => fill.evaluate(el => [...new Set(el.getAnimations({ subtree: true })
      .filter(animation => animation instanceof CSSAnimation && animation.playState === 'running')
      .map(animation => animation.animationName))].sort())
    await trigger.waitFor()
    await ring.hover()
    await detail.waitFor()
    assert.match(await detail.innerText(), /0 \/ 100,000 Token/)
    assert.equal(usageQueries.length, 0)
    await page.mouse.move(10, 10)
    await detail.waitFor({ state: 'hidden' })

    // Endpoint name only + transparent rest trigger + hover capsule highlight.
    const restText = (await trigger.textContent()) ?? ''
    assert.match(restText, /DeepSeek 官方/)
    assert.equal(restText.includes('deepseek-flash'), false)
    await page.mouse.move(10, 10)
    await page.waitForTimeout(160)
    assert.equal(isTransparent(await trigger.evaluate(el => getComputedStyle(el).backgroundColor)), true)
    await trigger.hover()
    await page.waitForTimeout(160)
    assert.equal(isTransparent(await trigger.evaluate(el => getComputedStyle(el).backgroundColor)), false)

    // Panel fadeIn/fadeOut transition + playful Zap toggle.
    await trigger.click()
    await slider.waitFor()
    const openStyle = await panel.evaluate(el => ({ open: el.classList.contains('is-open'), trans: getComputedStyle(el).transitionProperty }))
    assert.equal(openStyle.open, true)
    assert.match(openStyle.trans, /opacity/)
    await page.getByRole('button', { name: '开启极速模式', exact: true }).click()
    assert.equal(await page.getByRole('button', { name: '关闭极速模式', exact: true }).getAttribute('aria-pressed'), 'true')
    assert.equal(await trigger.locator('.sl-model__trigger-zap').count(), 1)

    // WebKit ancestor focus + continuous dragging + exact detent snap.
    await page.evaluate(() => {
      document.addEventListener('mousedown', event => {
        if (event.target instanceof HTMLInputElement && event.target.type === 'range') {
          document.querySelector('.sl-chat__main').focus({ preventScroll: true })
        }
      })
    })
    const box = await slider.boundingBox()
    const left = box.x + 14, right = box.x + box.width - 14, y = box.y + box.height / 2, mid = left + (right - left) * 0.45
    await page.mouse.move(left, y)
    assert.equal(await slider.evaluate(el => el.closest('[title]')?.title ?? ''), '')
    await page.mouse.down()
    assert.equal(await slider.isVisible(), true)
    await page.mouse.move(mid, y, { steps: 8 })
    const midDrag = await page.locator('.sl-model__track-wrap').evaluate(el => ({ dragging: el.classList.contains('is-dragging'), ratio: Number(el.style.getPropertyValue('--slider-ratio')) }))
    assert.equal(midDrag.dragging, true)
    assert.ok(midDrag.ratio > 0.34 && midDrag.ratio < 0.66)
    assert.deepEqual(await runningEffects(), [])
    await page.mouse.move(right, y, { steps: 8 })
    assert.deepEqual(await runningEffects(), ['sl-model-drift', 'sl-model-flow'])
    await page.mouse.up()
    assert.equal(await slider.inputValue(), '3')
    assert.equal(await slider.getAttribute('aria-valuetext'), '最高')
    await page.mouse.down()
    await page.mouse.move(mid, y, { steps: 8 })
    await page.mouse.up()
    assert.equal(await slider.inputValue(), '1')
    assert.deepEqual(await runningEffects(), [])
    assert.ok(Math.abs(await page.locator('.sl-model__track-wrap').evaluate(el => Number(el.style.getPropertyValue('--slider-ratio'))) - 1 / 3) < 0.001)
    await page.mouse.down()
    await page.mouse.move(left, y, { steps: 8 })
    await page.mouse.up()
    assert.equal(await slider.inputValue(), '0')

    // Keyboard, simplified endpoint-only list, and reset back to Agent default from another endpoint.
    await slider.focus()
    await page.keyboard.press('ArrowRight')
    assert.equal(await slider.getAttribute('aria-valuetext'), '低')
    const resetButton = page.getByRole('button', { name: '恢复跟随 Agent 默认', exact: true })
    await resetButton.click()
    assert.equal(await slider.inputValue(), '0')
    assert.equal(await resetButton.isDisabled(), true)

    await page.locator('.sl-model__strength-copy').click()
    const listDialog = page.getByRole('dialog', { name: '选择模型', exact: true })
    const listText = (await listDialog.textContent()) ?? ''
    assert.match(listText, /DeepSeek 官方/)
    assert.match(listText, /Gemini 4 Neon/)
    assert.match(listText, /标准对话端点/)
    for (const forbidden of ['deepseek-flash', 'gemini-4-neon', 'gpt-plain-v1', '端点：']) assert.equal(listText.includes(forbidden), false)
    assert.equal(await listDialog.locator('.sl-model__search').count(), 0)

    // The last detent also activates on endpoints whose top level is xhigh.
    await listDialog.getByRole('radio', { name: 'Gemini 4 Neon', exact: true }).click()
    await slider.press('End')
    assert.equal(await slider.getAttribute('aria-valuetext'), '极高')
    assert.deepEqual(await runningEffects(), ['sl-model-drift', 'sl-model-flow'])
    await page.emulateMedia({ reducedMotion: 'reduce' })
    assert.deepEqual(await runningEffects(), [])
    assert.equal(await fill.evaluate(el => {
      const style = getComputedStyle(el, '::before')
      return style.opacity === '1' && style.backgroundImage.includes('linear-gradient')
    }), true)
    await page.emulateMedia({ reducedMotion: 'no-preference' })
    await page.locator('.sl-model__strength-copy').click()
    await listDialog.getByRole('radio', { name: '标准对话端点', exact: true }).click()
    assert.equal(await slider.isDisabled(), true)
    assert.equal(await fill.count(), 0)
    assert.match((await trigger.textContent()) ?? '', /标准对话端点/)
    assert.equal(await resetButton.isEnabled(), true)
    await resetButton.click()
    assert.match((await trigger.textContent()) ?? '', /DeepSeek 官方/)
    assert.equal(await resetButton.isDisabled(), true)

    // Focus dismissal, pointercancel recovery, Escape fadeOut + focus restore, and clean submit.
    await slider.focus()
    await composer.focus()
    await panel.waitFor({ state: 'hidden' })
    await trigger.click()
    await slider.waitFor()
    await slider.dispatchEvent('pointerdown', { pointerId: 1 })
    await slider.dispatchEvent('pointercancel', { pointerId: 1 })
    await composer.focus()
    await panel.waitFor({ state: 'hidden' })
    await trigger.click()
    await slider.waitFor()
    await slider.focus()
    await page.keyboard.press('End')
    await page.keyboard.press('Escape')
    await panel.waitFor({ state: 'hidden' })
    assert.deepEqual(await runningEffects(), [])
    assert.equal(await trigger.evaluate(el => el === document.activeElement), true)

    const controls = page.getByRole('button', { name: '对话设置', exact: true })
    const advanced = page.getByRole('switch', { name: '高级模式' })
    const autoCompact = page.getByRole('switch', { name: '自动压缩上下文' })
    assert.equal(await controls.textContent(), '')
    await controls.click()
    assert.equal(await advanced.isChecked(), false)
    assert.equal(await autoCompact.isChecked(), true)
    await autoCompact.click()
    assert.equal(await autoCompact.isChecked(), false)
    await advanced.click()
    assert.equal(await advanced.isChecked(), true)
    await page.keyboard.press('Escape')
    await advanced.waitFor({ state: 'hidden' })
    await composer.fill('验证本轮推理强度')
    await page.getByRole('button', { name: '发送消息', exact: true }).click()
    await page.getByText('收到', { exact: true }).waitFor()
    assert.equal(submissions.length, 1)
    assert.equal(submissions[0].reasoningEffort, 'max')
    assert.equal(sessions[0].autoCompact, false)
    assert.equal(sessions[0].showCot, true)
    assert.equal(await page.locator('.sl-emoji__trigger').count(), 1)
    await page.getByRole('button', { name: '上下文占用 40%', exact: true }).waitFor()
    const beforeHover = await trigger.boundingBox()
    await ring.hover()
    await detail.waitFor()
    const tip = await detail.boundingBox(), icon = await ring.boundingBox()
    const attach = await page.locator('.sl-chat__attach').boundingBox()
    assert.ok(Math.abs(icon.y - attach.y) < 1)
    assert.ok(tip.x >= 0 && tip.x + tip.width <= width && tip.y >= 0)
    assert.ok(icon.x + icon.width <= beforeHover.x && Math.abs(icon.y - beforeHover.y) < 1)
    assert.deepEqual(await trigger.boundingBox(), beforeHover)
    assert.match(await detail.innerText(), /40,000 \/ 100,000 Token/)
    assert.deepEqual(await detail.locator('dd').allTextContents(),
      ['24,800', '4,390', '7,330', '3,260', '220', '4,096', '5,000', '50,904', '37,129', '6 轮', '已覆盖 24 条消息'])
    if (process.env.RUKKSH_CONTEXT_SHOTS) {
      await page.waitForTimeout(250)
      await page.screenshot({ path: path.join(process.env.RUKKSH_CONTEXT_SHOTS, width + scheme + '.png'),
        clip: { x: Math.max(0, tip.x - 60), y: tip.y - 20, width: Math.min(width, 480), height: tip.height + 90 } })
    }
    await page.mouse.move(10, 10)
    await composer.fill('字'.repeat(1000))
    await trigger.focus()
    await page.keyboard.press('Shift+Tab')
    await detail.waitFor()
    assert.match(await detail.innerText(), /41,000 \/ 100,000 Token/)
    await page.keyboard.press('Escape')
    await detail.waitFor({ state: 'hidden' })
    await trigger.click()
    await page.locator('.sl-model__strength-copy').click()
    await listDialog.getByRole('radio', { name: 'Gemini 4 Neon', exact: true }).click()
    await page.keyboard.press('Escape')
    await page.getByRole('button', { name: '上下文占用 82%', exact: true }).waitFor()
    assert.deepEqual(usageQueries, ['?modelId=env', '?modelId=neon'])

    // Drive the live request one event at a time, including a second tool round.
    await page.evaluate(() => {
      const original = window.fetch
      window.fetch = (url, init) => {
        if (!String(url).endsWith('/api/chat/stream')) return original(url, init)
        const stream = new ReadableStream({ start(controller) {
          window.emitChat = (name, data) => {
            controller.enqueue(new TextEncoder().encode(`event: ${name}\ndata: ${JSON.stringify(data)}\n\n`))
            if (name === 'done') controller.close()
          }
          window.emitChat('meta', { sessionId: 'fixture-session', messageId: 12 })
          window.emitChat('reasoning', { delta: '正在整理' })
        } })
        return Promise.resolve(new Response(stream, { headers: { 'Content-Type': 'text/event-stream' } }))
      }
    })
    const emit = (name, data) => page.evaluate(([key, value]) => window.emitChat(key, value), [name, data])
    await composer.fill('整理昨天的项目进展')
    await page.getByRole('button', { name: '发送消息', exact: true }).click()
    const progress = page.locator('.sl-progress').last()
    await progress.getByText('正在整理', { exact: true }).waitFor()
    const primary = page.locator('.sl-agents__primary')
    const badge = primary.locator('.sl-agents__primary-picture .sl-agents__primary-badge')
    if (width === 1440) {
      assert.doesNotMatch(await primary.innerText(), /正在回复/)
      assert.equal(await badge.locator('svg').evaluate(el => getComputedStyle(el).animationName), 'spin')
    }
    await emit('reasoning', { delta: '项目记录。' })
    await progress.getByText('正在整理项目记录。', { exact: true }).waitFor()
    await controls.click()
    await advanced.click()
    await progress.waitFor({ state: 'detached' })
    await advanced.click()
    await progress.getByText('正在整理项目记录。', { exact: true }).waitFor()
    await page.keyboard.press('Escape')
    await advanced.waitFor({ state: 'hidden' })
    const phase = page.locator('.sl-actions__phase').first()
    const phaseButton = phase.locator(':scope > button')
    const steps = phase.locator('.sl-progress__tool')
    const firstTool = steps.first().getByRole('button')
    const secondTool = steps.last().getByRole('button')
    const activity = { name: 'read_work_project', callId: 'test' }
    await emit('tool', { ...calls[0], callId: 'test' })
    await emit('tool', { ...calls[1], callId: 'other' })
    await emit('activity', { ...activity, running: true })
    await steps.first().getByText('正在读取项目资料').waitFor()
    assert.equal(await firstTool.getAttribute('aria-expanded'), 'false')
    assert.equal(await phaseButton.innerText(), '正在核对项目信息')
    assert.doesNotMatch(await phase.innerText(), /alpha|beta/)
    await firstTool.focus()
    await page.keyboard.press('Enter')
    await steps.first().getByText('正在执行…').waitFor()
    assert.match(await steps.first().innerText(), /"projectId": "alpha"/)
    assert.equal(await secondTool.getAttribute('aria-expanded'), 'false')
    await emit('activity', { ...activity, running: false })
    await emit('tool_result', { callId: 'other', result: outputs[1] })
    await emit('tool_result', { callId: 'test', result: outputs[0] })
    await steps.first().getByText(/第一阶段已完成/).waitFor()
    await secondTool.click()
    await steps.last().getByText(/第二个项目/).waitFor()
    assert.equal(await steps.locator('b').count(), 0)
    assert.ok(await steps.last().evaluate(el => el.scrollWidth <= el.clientWidth))
    await firstTool.click()
    assert.equal(await secondTool.getAttribute('aria-expanded'), 'true')
    await secondTool.click()
    await emit('round', { round: 1 })
    await emit('reasoning', { delta: '\n---\n已核对项目里程碑。' })
    await progress.getByText('已核对项目里程碑。').waitFor()
    assert.doesNotMatch(await phase.innerText(), /alpha|beta|第一阶段已完成|第二个项目/)
    const summary = progress.locator(':scope > button')
    assert.equal(await summary.getAttribute('aria-expanded'), 'true')
    await emit('content', { delta: '昨天完成了', progressMs: 414320 })
    const answer = page.locator('.sl-chat__answer').last()
    await answer.getByText('昨天完成了', { exact: true }).waitFor()
    assert.equal(await summary.innerText(), '用时 6 分钟 54 秒')
    assert.equal(await summary.getAttribute('aria-expanded'), 'false')
    assert.equal(await progress.locator('.sl-progress__steps').count(), 0)
    await summary.click()
    await emit('content', { delta: '第一阶段' })
    await answer.getByText('昨天完成了第一阶段', { exact: true }).waitFor()
    assert.equal(await summary.getAttribute('aria-expanded'), 'true')
    assert.equal(await answer.evaluate(el => getComputedStyle(el).borderWidth), '0px')
    assert.ok(isTransparent(await answer.evaluate(el => getComputedStyle(el).backgroundColor)))
    const savedTrace = [
      { type: 'reasoning', text: '正在整理项目记录。', round: 0 },
      ...calls.map(call => ({ ...call, type: 'tool', round: 0 })),
      { type: 'reasoning', text: '已核对项目里程碑。', round: 1, progressMs: 414320 },
    ]
    messages.push({ id: 12, role: 'user', content: '整理昨天的项目进展' },
      { id: 13, role: 'assistant', content: '昨天完成了**第一阶段**。', trace: savedTrace })
    await emit('done', { sessionId: 'fixture-session', messageId: 12, message: messages[1].content, success: true })
    await answer.locator('strong').waitFor()
    await page.getByRole('button', { name: '从这里分支' }).last().waitFor()
    if (width === 1440) await badge.locator('.lucide-star').waitFor()
    assert.equal(await summary.getAttribute('aria-expanded'), 'true')
    assert.deepEqual(await progress.locator('.sl-progress__steps > div').allInnerTexts(),
      ['正在整理项目记录。', '已核对项目里程碑。'])
    assert.equal(await phaseButton.getAttribute('aria-expanded'), 'false')
    await phaseButton.click()
    assert.deepEqual(await steps.allInnerTexts(), ['读取项目资料', '读取项目资料'])
    assert.deepEqual(toolQueries, [])
    await firstTool.click()
    await steps.first().getByText(/第一阶段已完成/).waitFor()
    assert.deepEqual(toolQueries, [0])
    if (process.env.RUKKSH_CONTEXT_SHOTS) await page.screenshot({ path: path.join(process.env.RUKKSH_CONTEXT_SHOTS, 'tool-' + width + scheme + '.png') })
    await firstTool.click()
    if (process.env.RUKKSH_CONTEXT_SHOTS) {
      await page.locator('.sl-chat__activity-row').waitFor({ state: 'hidden' })
      await page.screenshot({ path: path.join(process.env.RUKKSH_CONTEXT_SHOTS, 'advanced-' + width + scheme + '.png') })
    }
    await summary.click()
    assert.equal(await progress.locator('.sl-progress__steps').count(), 0)
    if (process.env.RUKKSH_CONTEXT_SHOTS) await page.screenshot({ path: path.join(process.env.RUKKSH_CONTEXT_SHOTS, 'folded-' + width + scheme + '.png') })
    await summary.click()
    await controls.click()
    if (process.env.RUKKSH_CONTEXT_SHOTS) await page.screenshot({ path: path.join(process.env.RUKKSH_CONTEXT_SHOTS, 'control-' + width + scheme + '.png') })
    const settingsBox = await page.locator('.sl-controls__panel').boundingBox()
    assert.ok(settingsBox.y + settingsBox.height < (await composer.boundingBox()).y)
    assert.equal(await autoCompact.isChecked(), false)
    assert.ok(settingsBox.y >= 0 && settingsBox.x >= 0 && settingsBox.x + settingsBox.width <= width)
    rejectSetting = true
    await autoCompact.click()
    await page.getByText('自动压缩保存失败，请重试').waitFor()
    assert.equal(await autoCompact.isChecked(), false)
    await advanced.click()
    await page.getByText('高级模式保存失败，请重试').waitFor()
    assert.equal(await advanced.isChecked(), true)
    rejectSetting = false
    await advanced.click()
    await progress.waitFor({ state: 'detached' })
    await page.waitForFunction(() => !document.querySelector('.sl-controls input')?.disabled)
    assert.equal(sessions[0].showCot, false)
    await autoCompact.click()
    await page.waitForFunction(() => !document.querySelector('.sl-controls input')?.disabled)
    assert.equal(sessions[0].autoCompact, true)
    assert.equal(sessions[0].showCot, false)
    assert.equal(sessions[0].modelId, 'neon')
    await answer.locator('strong').waitFor()
    messages.push({ id: 14, role: 'user', content: '历史提问', createdAt: '2026-12-17T12:00:00Z' },
      { id: 15, role: 'assistant', reasoning: '历史过程', content: '历史结论',
        trace: [{ type: 'tool', name: 'read_file', args: 'legacy.txt' }], createdAt: '2026-12-17T12:00:28Z' })
    await page.reload()
    await page.getByText('历史结论').waitFor()
    assert.equal(await progress.count(), 0)
    await controls.click()
    assert.equal(await autoCompact.isChecked(), true)
    await advanced.click()
    const replay = page.getByRole('button', { name: '用时 6 分钟 54 秒' })
    await replay.waitFor()
    await page.keyboard.press('Escape')
    await replay.click()
    await phaseButton.click()
    await page.locator('.sl-progress__tool').last().getByRole('button').click()
    await page.locator('.sl-progress__tool').last().getByText(/第二个项目/).waitFor()
    assert.deepEqual(toolQueries, [0, 1])
    await replay.click()
    assert.equal(await summary.innerText(), '用时约 28 秒')
    assert.equal(await summary.getAttribute('aria-expanded'), 'false')
    await summary.click()
    await progress.getByText('历史过程').waitFor()
    const legacyPhase = page.locator('.sl-actions__phase').last()
    await legacyPhase.locator(':scope > button').click()
    await legacyPhase.getByRole('button', { name: '读取文件' }).click()
    await legacyPhase.getByText('legacy.txt').waitFor()
    await legacyPhase.getByText('没有保存执行结果').waitFor()
    await composer.click()
    await advanced.waitFor({ state: 'hidden' })
    await page.getByRole('button', { name: '新对话', exact: true }).first().click()
    await controls.click()
    assert.equal(await advanced.isChecked(), false)
    assert.deepEqual(errors, [])
    await context.close()
    console.log(`${width}px (${scheme}): passed`)
  }
} finally { await browser.close() }
