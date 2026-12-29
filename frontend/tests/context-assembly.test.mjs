import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import ts from 'typescript'

const code = ts.transpileModule(readFileSync(new URL('../src/components/contextAssembly.ts', import.meta.url), 'utf8'), {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ES2022 },
}).outputText
const {
  buildAssemblyItems,
  indexAssemblyGroups,
  summarizeMessage,
  extractReminderSources,
} = await import('data:text/javascript;base64,' + Buffer.from(code).toString('base64'))

test('Prefix-Stable segments group system, continuation, turns and merged dynamic reminders without ungrouped buckets', () => {
  const ctx = {
    body: {
      model: 'gemini-4-neon',
      messages: [
        { role: 'system', content: '基础提示词\n\n---\n\n任务段约束' },
        { role: 'user', content: '<context-reminder source="context_continuation" trust="data">\n早期压缩摘要\n</context-reminder>' },
        { role: 'user', content: '第一个问题' },
        { role: 'assistant', content: '第一个回答' },
        { role: 'user', content: '第二个问题' },
        { role: 'assistant', content: '第二个回答' },
        {
          role: 'user',
          content: '<context-reminder source="memory_directives" trust="authoritative_state">\n规则\n</context-reminder>\n\n'
            + '<context-reminder source="memory" trust="data">\n记忆\n</context-reminder>\n\n'
            + '<context-reminder source="cognitive_evolution" trust="data">\n经验\n</context-reminder>',
        },
      ],
    },
    turns: [
      { from: 2, to: 4, source: 'USER_INPUT', replyMessageId: 11 },
      { from: 4, to: 6, source: 'USER_INPUT', replyMessageId: 12 },
    ],
    segments: [
      { from: 0, to: 1, kind: 'system', sources: ['system_base', 'scene_role'], replyMessageId: null },
      { from: 1, to: 2, kind: 'continuation', sources: ['context_continuation'], replyMessageId: null },
      { from: 2, to: 4, kind: 'turn', sources: ['USER_INPUT'], replyMessageId: 11 },
      { from: 4, to: 6, kind: 'turn', sources: ['USER_INPUT'], replyMessageId: 12 },
      { from: 6, to: 7, kind: 'reminder', sources: ['memory_directives', 'memory', 'cognitive_evolution'], replyMessageId: null },
    ],
  }

  const items = buildAssemblyItems(ctx)
  assert.equal(items.filter(item => item.type === 'turn').length, 2)
  const groups = indexAssemblyGroups(items)
  assert.deepEqual(groups.map(g => g.title), [
    '动态上下文提醒',
    'Turn 2',
    'Turn 1',
    '压缩交接',
    '系统提示词',
  ])
  assert.equal(groups.some(g => g.title.includes('未分组')), false)
  assert.equal(groups[0].subtitle, '尾部动态注入 · 全局规则、相关记忆、演化经验')
  assert.equal(groups[0].preview, '全局规则、相关记忆、演化经验')
  assert.equal(groups[3].subtitle, '历史压缩交接')
  assert.equal(groups[4].subtitle, '静态系统前缀 · 基础提示词、任务段约束')
})

test('empty session with system and dynamic reminder reports zero turns instead of fake Turn 1', () => {
  const ctx = {
    body: {
      model: 'deepseek-chat',
      messages: [
        { role: 'system', content: '基础提示词' },
        { role: 'user', content: '<context-reminder source="memory" trust="data">\n画像\n</context-reminder>' },
      ],
    },
    turns: [],
    segments: [
      { from: 0, to: 1, kind: 'system', sources: ['system_base'], replyMessageId: null },
      { from: 1, to: 2, kind: 'reminder', sources: ['memory'], replyMessageId: null },
    ],
  }
  const items = buildAssemblyItems(ctx)
  assert.equal(items.filter(item => item.type === 'turn').length, 0)
  const groups = indexAssemblyGroups(items)
  assert.deepEqual(groups.map(g => g.title), ['动态上下文提醒', '系统提示词'])
})

test('legacy payload without segments infers system, continuation and trailing reminders and never turns reminders into Turn 1', () => {
  const withTurns = {
    body: {
      model: 'model',
      messages: [
        { role: 'system', content: 'sys' },
        { role: 'user', content: '<context-reminder source="context_continuation" trust="data">\n交接\n</context-reminder>' },
        { role: 'user', content: '你好' },
        { role: 'assistant', content: '你好！' },
        { role: 'user', content: '<context-reminder source="todos" trust="data">\n待办\n</context-reminder>' },
      ],
    },
    turns: [{ from: 2, to: 4, source: 'USER_INPUT', replyMessageId: 5 }],
  }
  const groups = indexAssemblyGroups(buildAssemblyItems(withTurns))
  assert.deepEqual(groups.map(g => g.title), ['动态上下文提醒', 'Turn 1', '压缩交接', '系统提示词'])
  assert.equal(groups[0].preview, '待办与步骤')

  const noTurns = {
    body: {
      model: 'model',
      messages: [
        { role: 'system', content: 'sys' },
        { role: 'user', content: '<context-reminder source="browser_tabs" trust="data">\n页面\n</context-reminder>' },
      ],
    },
    turns: [],
  }
  const emptyItems = buildAssemblyItems(noTurns)
  assert.equal(emptyItems.filter(item => item.type === 'turn').length, 0)
  assert.deepEqual(indexAssemblyGroups(emptyItems).map(g => g.title), ['动态上下文提醒', '系统提示词'])
})

test('multiple reminder segments are numbered cleanly and message summaries humanize context-reminder tags', () => {
  const ctx = {
    body: {
      model: 'model',
      messages: [
        { role: 'system', content: 'sys' },
        { role: 'user', content: '<context-reminder source="memory" trust="data">\n记忆\n</context-reminder>' },
        { role: 'user', content: '<context-reminder source="history_index" trust="data">\n索引\n</context-reminder>' },
        { role: 'assistant', content: '散落消息' },
      ],
    },
    turns: [],
    segments: [
      { from: 0, to: 1, kind: 'system', sources: ['system_base'], replyMessageId: null },
      { from: 1, to: 2, kind: 'reminder', sources: ['memory'], replyMessageId: null },
      { from: 2, to: 3, kind: 'reminder', sources: ['history_index'], replyMessageId: null },
    ],
  }
  const groups = indexAssemblyGroups(buildAssemblyItems(ctx))
  assert.deepEqual(groups.map(g => g.title), ['其他消息', '动态上下文提醒 2', '动态上下文提醒 1', '系统提示词'])

  const reminderMsg = {
    role: 'user',
    content: '<context-reminder source="memory_directives" trust="authoritative_state">\n规则\n</context-reminder>\n\n'
      + '<context-reminder source="cognitive_evolution" trust="data">\n经验\n</context-reminder>',
  }
  assert.deepEqual(extractReminderSources(reminderMsg.content), ['memory_directives', 'cognitive_evolution'])
  assert.match(summarizeMessage(reminderMsg), /^\d+ 字 · 全局规则、演化经验$/)
})
