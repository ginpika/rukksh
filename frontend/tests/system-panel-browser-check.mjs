import { openTab } from './dashboardFixture.mjs'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const frontend = fileURLToPath(new URL('../', import.meta.url))
const dist = path.resolve(process.env.RUKKSH_FRONTEND_DIST || path.join(frontend, 'dist'))
const screenshotDir = process.env.RUKKSH_SCREENSHOT_DIR || ''
if (screenshotDir) fs.mkdirSync(screenshotDir, { recursive: true })
const require = createRequire(path.join(process.env.RUKKSH_PLAYWRIGHT_DIR || frontend, 'package.json'))
const { chromium } = require('playwright')
const browser = await chromium.launch({ channel: 'chrome', headless: true, ignoreDefaultArgs: ['--hide-scrollbars'] })

const now = Date.parse('2026-12-29T02:55:00.000Z')

const pulseFixture = {
  heartbeats: [
    { agentId: 'core', name: '主控体', enabled: true, tickMs: 60_000, lastBeatAt: now - 18_000, running: true },
    { agentId: 'researcher', name: '情报研究员', enabled: true, tickMs: 300_000, lastBeatAt: now - 140_000, running: false },
  ],
  recentRuns: [
    {
      run: {
        id: 'run-101',
        agentId: 'core',
        beat: 42,
        trigger: 'heartbeat',
        status: 'done',
        agentCount: 2,
        note: '完成本拍巡检并汇总待办提醒',
        startedAt: now - 25_000,
        finishedAt: now - 19_000,
      },
      execs: [
        {
          id: 501,
          runId: 'run-101',
          kind: 'heartbeat',
          planId: null,
          title: '心跳主会话调度',
          status: 'done',
          context: null,
          output: '本拍已分派情报巡检，所有任务均完成。',
          reasoning: '检查当前活跃项目和待办，派发一次轻量巡检。',
          trace: [{ type: 'tool', name: 'list_todos', args: '{"status":"open"}' }],
          edits: [],
          error: null,
          startedAt: now - 25_000,
          finishedAt: now - 22_000,
          taskId: null,
        },
        {
          id: 502,
          runId: 'run-101',
          kind: 'plan',
          planId: 'plan-1',
          title: '每日项目状态巡检',
          status: 'done',
          context: null,
          output: '已更新 1 条记忆条目并记录巡检结果。',
          reasoning: null,
          trace: [],
          edits: [{ id: 1, tool: 'upsert_memory', args: '{"title":"巡检汇总"}', summary: '写入今日巡检结论', createdAt: now - 20_000 }],
          error: null,
          startedAt: now - 22_000,
          finishedAt: now - 19_000,
          taskId: null,
        },
      ],
    },
    {
      run: {
        id: 'run-100',
        agentId: 'researcher',
        beat: 15,
        trigger: 'manual',
        status: 'failed',
        agentCount: 1,
        note: '外部资料拉取超时',
        startedAt: now - 180_000,
        finishedAt: now - 165_000,
      },
      execs: [
        {
          id: 499,
          runId: 'run-100',
          kind: 'agent',
          planId: null,
          title: '网页正文抓取',
          status: 'failed',
          context: null,
          output: null,
          reasoning: null,
          trace: [],
          edits: [],
          error: '上游接口连接超时（15s）',
          startedAt: now - 180_000,
          finishedAt: now - 165_000,
          taskId: null,
        },
      ],
    },
  ],
}

const fullExec501 = {
  ...pulseFixture.recentRuns[0].execs[0],
  context: JSON.stringify([{ role: 'system', content: 'Heartbeat scheduler prompt' }, { role: 'user', content: 'Beat #42' }]),
  edits: [{ id: 9, tool: 'record_note', args: '{"key":"beat-42"}', summary: '记录心跳巡检摘要', createdAt: now - 21_000 }],
}

const toolsFixture = [
  {
    name: 'recall_memory',
    description: '按语义与时间条件检索长期记忆与知识图谱片段。',
    surfaces: ['CHAT', 'HEARTBEAT'],
    writes: false,
    agentsMayCall: true,
    parallelizable: true,
    parameters: {
      required: ['query'],
      properties: {
        query: { type: 'string', description: '检索关键词或自然语言问题' },
        topK: { type: 'integer', description: '返回条数上限，默认 6' },
      },
    },
  },
  {
    name: 'upsert_node',
    description: '在知识图谱中新建或更新实体节点及属性。',
    surfaces: ['CHAT', 'COMMIT'],
    writes: true,
    agentsMayCall: true,
    parallelizable: false,
    parameters: {
      required: ['name', 'type'],
      properties: {
        name: { type: 'string', description: '实体名称' },
        type: { type: 'string', description: '实体类型标识' },
      },
    },
  },
  {
    name: 'open_thread',
    description: '打开新的前台会话线程并向用户主动投递消息。',
    surfaces: ['THREAD', 'PEER'],
    writes: true,
    agentsMayCall: false,
    parallelizable: false,
    parameters: {
      required: ['message'],
      properties: {
        message: { type: 'string', description: '发送给用户的正文内容' },
      },
    },
  },
  ...Array.from({ length: 10 }, (_, idx) => ({
    name: `inspect_module_${idx + 1}`,
    description: `读取并核查系统运行模块 ${idx + 1} 的只读状态快照。`,
    surfaces: ['CHAT'],
    writes: false,
    agentsMayCall: true,
    parallelizable: true,
    parameters: {},
  })),
]

function buildPromptsFixture() {
  return {
    categories: [
      {
        key: 'dev',
        name: '开发者选项',
        description: '文档分析与知识图谱自动入库流水线提示词。',
        contexts: [
          {
            key: 'extract',
            name: '文档分析 · 三元组抽取',
            description: '从导入文档中识别核心实体与关系，输出结构化候选。',
            parts: [
              {
                key: 'extract.system',
                name: '抽取系统提示词',
                description: '定义抽取粒度、去重策略与 JSON 输出约束。',
                builtin: '你是知识图谱三元组抽取专家。',
                builtinSource: 'code',
                activeVersionId: null,
                versions: [
                  { id: 'ver-1', name: '高精度保守版', content: '仅抽取明确证据支撑的实体关系。', updatedAt: now - 3600_000 },
                ],
              },
              {
                key: 'extract.rules',
                name: '领域补充规则',
                description: '附加项目或领域相关的实体命名约定。',
                builtin: '实体命名保持简洁规范。',
                builtinSource: 'code',
                activeVersionId: 'ver-2',
                versions: [
                  { id: 'ver-2', name: '技术文档规则', content: '保留专有名词英文原名。', updatedAt: now - 1800_000 },
                ],
              },
            ],
            runtime: [
              { key: 'rt.doc', name: '文档分段内容', description: '代码按分块策略自动注入当前待分析正文。' },
            ],
          },
          {
            key: 'commit',
            name: '文档分析 · 入库校验',
            description: '将审阅通过的三元组与现有图谱实体对齐并合并。',
            parts: [
              {
                key: 'commit.system',
                name: '入库指令',
                description: '控制同名实体消歧与属性合并策略。',
                builtin: '合并实体时优先保留高置信度属性。',
                builtinSource: 'code',
                activeVersionId: null,
                versions: [],
              },
            ],
            runtime: [],
          },
        ],
      },
    ],
  }
}

try {
  for (const [width, height, scheme, desktop] of [
    [1440, 900, 'light', true],
    [1280, 650, 'dark', true],
    [390, 844, 'dark', false],
    [320, 540, 'light', false],
  ]) {
    const page = await browser.newPage({ viewport: { width, height } })
    await page.addInitScript(schemeMode => {
      localStorage.setItem('rukksh.appearance', schemeMode)
    }, scheme)
    const errors = []
    let promptsState = buildPromptsFixture()
    let execDetailCalls = 0
    let pulseCalls = 0
    let streamCalls = 0
    let toolsCalls = 0
    let promptsCalls = 0
    page.on('pageerror', error => errors.push(error.message))
    page.on('dialog', d => { errors.push(`Unexpected native dialog: ${d.message()}`); void d.dismiss() })

    await page.route('**/*', async route => {
      const request = route.request()
      const url = new URL(request.url())
      if (url.origin !== 'http://system-panel.test') return route.abort()
      if (!url.pathname.startsWith('/api/')) {
        const file = path.resolve(dist, url.pathname === '/' ? 'index.html' : '.' + url.pathname)
        if (!file.startsWith(dist + path.sep)) return route.abort()
        try { return await route.fulfill({ path: file }) }
        catch { return route.fulfill({ status: 404, body: '' }) }
      }
      const json = value => route.fulfill({ json: value })
      if (url.pathname === '/api/auth/me') return json({ id: 'fixture', username: 'fixture', nickname: '验收用户' })
      if (url.pathname === '/api/health') return json({ status: 'ok' })
      if (url.pathname === '/api/events/stream') return route.fulfill({ contentType: 'text/event-stream', body: '' })
      if (url.pathname === '/api/settings') {
        return json({ models: [], defaultModelId: 'env', embedding: { mode: 'llm' }, rerank: { mode: 'off' } })
      }
      if (url.pathname === '/api/system/dashboard/pulse') {
        pulseCalls += 1
        return json(pulseFixture)
      }
      if (url.pathname === '/api/system/dashboard/stream') {
        streamCalls += 1
        return route.fulfill({
          contentType: 'text/event-stream',
          body: `event: pulse\ndata: ${JSON.stringify(pulseFixture)}\n\n`,
        })
      }
      if (url.pathname === '/api/agents/core/execs/501') {
        execDetailCalls += 1
        return json(fullExec501)
      }
      if (url.pathname === '/api/system/tools') {
        toolsCalls += 1
        return json(toolsFixture)
      }
      if (url.pathname === '/api/prompts') {
        promptsCalls += 1
        return json(promptsState)
      }
      if (url.pathname === '/api/prompts/slots/extract.system/binding' && request.method() === 'PUT') {
        const { versionId } = request.postDataJSON()
        promptsState.categories[0].contexts[0].parts[0].activeVersionId = versionId ?? null
        return json(promptsState)
      }
      return json([])
    })

    await openTab(page, 'http://system-panel.test/#/settings')
    const tabs = page.getByRole('tablist', { name: '设置分类' })
    const tab = name => tabs.getByRole('tab', { name, exact: true })
    const selector = page.getByRole('combobox', { name: '设置分类', exact: true })
    const selectPanel = async name => {
      if (desktop) { await tab(name).click(); return }
      await selector.click()
      await page.getByRole('listbox', { name: '设置分类', exact: true }).getByRole('option', { name, exact: true }).click()
    }

    await page.getByRole('tabpanel', { name: '大模型' }).waitFor()
    // Runtime & maintenance tabs must stay lazy until visited.
    assert.equal(pulseCalls, 0, 'observatory pulse should not fire before opening 观测台')
    assert.equal(streamCalls, 0, 'observatory SSE should not connect before opening 观测台')
    assert.equal(toolsCalls, 0, 'tools dictionary should not load before opening 工具')
    assert.equal(promptsCalls, 0, 'developer prompts should not load before opening 开发者选项')

    if (width === 1280) {
      await page.addStyleTag({ content: `
        .sl-settings__content { scrollbar-width: auto !important; scrollbar-color: auto !important; }
        .sl-settings__content::-webkit-scrollbar { width: 16px !important; }
      ` })
    }

    await page.evaluate(async () => {
      await document.fonts.ready
      await Promise.all(document.getAnimations().filter(a => a.effect.getTiming().iterations !== Infinity)
        .map(a => a.finished.catch(() => {})))
    })

    // Verify zero native <select> elements
    assert.equal(await page.locator('select').count(), 0, 'no native <select>')

    // Verify seamless Settings visual shell continuity with active Dashboard tab
    const contentArea = page.locator('.sl-settings__content')
    const positions = () => page.locator('.sl-settings__tabs button:visible, .sl-settings__mobile-select:visible')
      .evaluateAll(items => {
        const nav = document.querySelector('.sl-settings__navigation')
        const scrollTop = nav ? nav.scrollTop : 0
        return items.map(item => {
          const { x, y, width: w, height: h } = item.getBoundingClientRect()
          return [x, Math.round((y + scrollTop) * 10) / 10, w, h]
        })
      })
    const initialContentWidth = await contentArea.evaluate(el => el.clientWidth)
    const pageColor = await page.locator('.sl-settings').evaluate(el => getComputedStyle(el).backgroundColor)
    assert.equal(await page.locator('.dash-tab.is-active').evaluate(el =>
      getComputedStyle(el, '::before').backgroundColor), pageColor, 'active tab flows seamlessly into settings page')
    assert.ok(await page.locator('.sl-settings__navigation').evaluate((nav, bg) => {
      const style = getComputedStyle(nav)
      return style.borderInlineEndWidth === '0px' && [bg, 'rgba(0, 0, 0, 0)'].includes(style.backgroundColor)
    }, pageColor), 'no colored sidebar or vertical divider')
    assert.equal((await positions()).length, desktop ? 16 : 1)
    assert.equal(await page.getByRole('tabpanel').count(), 1)

    // Switch to Observatory (观测台) inside System Settings
    await selectPanel('观测台')
    await page.getByRole('tabpanel', { name: '观测台' }).waitFor()
    await page.getByText('主控体').first().waitFor()
    assert.ok(pulseCalls >= 1 && streamCalls >= 1, 'opening 观测台 loads pulse and connects SSE')
    const obsPositions = await positions()

    if (screenshotDir) {
      await page.screenshot({ path: path.join(screenshotDir, `settings-observatory-${width}-${scheme}.png`), animations: 'disabled' })
    }

    // Observatory: filter runs & open exec detail with full context hydration
    await page.getByRole('group', { name: '按执行状态筛选' }).getByRole('button', { name: '失败', exact: true }).click()
    assert.equal(await page.locator('.sl-sys__run').count(), 1)
    await page.getByRole('group', { name: '按执行状态筛选' }).getByRole('button', { name: '全部', exact: true }).click()
    assert.equal(await page.locator('.sl-sys__run').count(), 2)

    await page.locator('.sl-sys__exec', { hasText: '心跳主会话调度' }).click()
    const detailDialog = page.locator('.ui-float-window')
    await detailDialog.waitFor()
    await page.waitForFunction(() => document.querySelector('.ui-float-window')?.textContent?.includes('写库 1'))
    assert.equal(execDetailCalls, 1)
    await detailDialog.getByRole('button', { name: '上下文', exact: true }).click()
    await detailDialog.getByText('Heartbeat scheduler prompt').waitFor()
    await page.keyboard.press('Escape')
    await detailDialog.waitFor({ state: 'detached' })
    assert.equal(await page.locator('[data-internal-window]').isVisible(), true, 'Esc on ResultDetail keeps InternalWindow open')

    // Keyboard navigation on desktop, compact select on mobile
    if (desktop) {
      const sidebar = await tabs.boundingBox()
      const content = await page.getByRole('tabpanel').boundingBox()
      assert.ok(sidebar.x + sidebar.width <= content.x, 'sidebar sits to the left of panel')
      assert.equal(await tabs.getAttribute('aria-orientation'), 'vertical')
      await tab('观测台').press('ArrowDown')
      assert.equal(await tab('工具').getAttribute('aria-selected'), 'true')
    } else {
      assert.equal(await tabs.count(), 0)
      await selectPanel('工具')
    }

    assert.equal(await page.getByRole('tabpanel').getAttribute('id'), 'system-tools')
    await page.locator('.sl-sys__tool').first().waitFor()
    assert.equal(await page.locator('.sl-sys__tool').count(), toolsFixture.length)

    // Scroll stability & zero menu jitter when switching to long Tools list
    assert.equal(await contentArea.evaluate(el => el.clientWidth), initialContentWidth, 'scrollbar space stays stable')
    assert.ok(await contentArea.evaluate(el => {
      el.scrollTop = el.scrollHeight
      return el.scrollTop > 0
    }), 'long Tools list scrolls inside content pane')
    const toolsPositions = await positions()
    if (width === 1440) {
      assert.deepEqual(toolsPositions, obsPositions, 'sidebar item geometry stays stable when scrolling Tools')
    }

    // Re-selecting current tab retains scroll; switching tab resets scroll to top
    await selectPanel('工具')
    assert.ok(await contentArea.evaluate(el => el.scrollTop > 0), 'reselecting current category keeps scroll offset')
    await contentArea.evaluate(el => { el.scrollTop = 0 })

    if (screenshotDir) {
      await page.screenshot({ path: path.join(screenshotDir, `settings-tools-${width}-${scheme}.png`), animations: 'disabled' })
    }

    // Tools filtering: search + surface + capability + clear
    const toolSearch = page.getByLabel('筛选工具', { exact: true })
    await toolSearch.fill('长期记忆')
    assert.equal(await page.locator('.sl-sys__tool').count(), 1)
    await page.locator('.sl-sys__search button[aria-label="清空筛选"]').click()
    assert.equal(await page.locator('.sl-sys__tool').count(), toolsFixture.length)

    await page.getByRole('group', { name: '按工具属性筛选' }).getByRole('button', { name: '仅写库', exact: true }).click()
    assert.equal(await page.locator('.sl-sys__tool').count(), 2)
    await page.getByRole('group', { name: '按工具属性筛选' }).getByRole('button', { name: '子代理不可调', exact: true }).click()
    assert.equal(await page.locator('.sl-sys__tool').count(), 1)
    await page.getByRole('button', { name: '重置筛选', exact: true }).click()
    assert.equal(await page.locator('.sl-sys__tool').count(), toolsFixture.length)

    // Switch to Developer Options -> PromptsPanel in Settings variant
    await selectPanel('开发者选项')
    assert.equal(await contentArea.evaluate(el => el.scrollTop), 0, 'switching tab resets content scroll')
    assert.equal(await page.getByRole('tabpanel').getAttribute('id'), 'system-dev')
    await page.getByText('文档分析 · 三元组抽取').waitFor()
    if (width === 1440) {
      assert.deepEqual(await positions(), obsPositions, 'switching to Dev Options leaves navigation fixed')
    }

    // Verify drag grip stays inline with slot title even at 320px
    const gripBox = await page.locator('.prompt-slot .sl-sys-prompt__grip').first().boundingBox()
    const nameBox = await page.locator('.prompt-slot .sl-sys-prompt__name').first().boundingBox()
    assert.ok(gripBox && nameBox && gripBox.x + gripBox.width <= nameBox.x + 1 && Math.abs(gripBox.y - nameBox.y) < 10,
      `drag grip should sit inline beside slot title: grip=${JSON.stringify(gripBox)} name=${JSON.stringify(nameBox)}`)

    if (screenshotDir) {
      await page.screenshot({ path: path.join(screenshotDir, `settings-dev-${width}-${scheme}.png`), animations: 'disabled' })
    }

    // Open ellipsis menu, verify Esc isolation, then bind custom version
    const firstSlot = page.locator('.prompt-slot').first()
    await firstSlot.getByRole('button', { name: '更多', exact: true }).click()
    const menu = firstSlot.locator('.prompt-more__menu')
    await menu.waitFor()
    await page.keyboard.press('Escape')
    await menu.waitFor({ state: 'detached' })
    assert.equal(await page.locator('[data-internal-window]').isVisible(), true, 'Esc on prompt menu keeps InternalWindow open')

    await firstSlot.getByRole('button', { name: '更多', exact: true }).click()
    await firstSlot.getByRole('button', { name: '高精度保守版', exact: true }).click()
    await firstSlot.getByText('高精度保守版').waitFor()

    // Open PromptViewer FloatWindow & close with Esc
    await firstSlot.getByRole('button', { name: '查看提示词', exact: true }).click()
    await page.locator('.ui-float-window textarea').waitFor()
    await page.keyboard.press('Escape')
    await page.locator('.ui-float-window').waitFor({ state: 'detached' })
    assert.equal(await page.locator('[data-internal-window]').isVisible(), true)

    // Returning to Observatory reconnects SSE and refreshes snapshot without losing filter state
    const prevPulseCalls = pulseCalls
    await selectPanel('观测台')
    await page.waitForFunction(() => document.querySelector('#system-dashboard') && !document.querySelector('#system-dashboard').hidden)
    assert.ok(pulseCalls > prevPulseCalls, 're-entering 观测台 refreshes pulse snapshot')

    // Verify no horizontal page overflow
    assert.equal(await page.evaluate(() => document.body.scrollWidth <= innerWidth), true)

    if (width === 1440) {
      await page.getByRole('button', { name: '最大化窗口' }).click()
      const maximized = await positions()
      await selectPanel('工具')
      assert.deepEqual(await positions(), maximized)
      await page.getByRole('button', { name: '还原窗口大小' }).click()
      assert.deepEqual(await positions(), obsPositions)
    }

    if (width === 390) {
      await page.setViewportSize({ width: 703, height })
      await selector.waitFor()
      assert.equal((await positions()).length, 1)
      await page.setViewportSize({ width: 704, height })
      await tabs.waitFor()
      const atBreakpoint = await positions()
      assert.equal(atBreakpoint.length, 16)
      await tab('观测台').click()
      assert.deepEqual(await positions(), atBreakpoint)
    }

    assert.deepEqual(errors, [])
    await page.close()
    console.log(`${width}px (${scheme}): merged settings (observatory, tools, dev prompts) passed`)
  }
} finally {
  await browser.close()
}
