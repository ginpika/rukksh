const { test } = require('node:test')
const assert = require('node:assert/strict')
const { readFileSync } = require('node:fs')
const { join } = require('node:path')
const ts = require('typescript')
const source = readFileSync(join(__dirname, '../src/components/settledChat.ts'), 'utf8')
const compiled = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 } })
const loaded = { exports: {} }
new Function('exports', compiled.outputText)(loaded.exports)
const { backfillSettledReply, mergeLiveChat, positionStopNotices } = loaded.exports
const live = { sessionId: 's', userText: 'question', userMessageId: 10, content: 'answer', reasoning: '', trace: [], steers: [], interims: [], running: false, error: null }
const history = () => [{ id: 10, role: 'user', content: 'question' }, { role: 'assistant', content: 'answer', streaming: false }]
const row = (id, role, content, extra = {}) => ({ id, role, content, reasoning: null, trace: null, kind: null, subagent: null, createdAt: null, ...extra })

test('stopping without text keeps the question and never creates a blank assistant message', () => {
  const user = row(10, 'user', 'question')
  for (const content of ['', '  \n']) {
    const stopped = { ...live, stopped: true, content, trace: [{ type: 'reasoning', text: 'thinking' }] }
    const merged = mergeLiveChat([user], stopped)
    assert.deepEqual(merged, [{ ...user, stopped: true }])
    assert.equal(user.stopped, undefined)
    const restored = backfillSettledReply([user], live, [{ ...user, stopped: true }])
    assert.deepEqual(restored, merged)
  }
})

test('stopping after a follow-up places one notice after the last turn message, ignoring background deliveries', () => {
  const stopped = { ...live, content: '', stopped: true, steers: [{ messageId: 12, input: 'follow-up' }] }
  const messages = mergeLiveChat([row(10, 'user', 'question'), row(11, 'assistant', 'report', {kind: 'subagent'})], stopped)
  const view = positionStopNotices([...messages, row(13, 'user', 'next'), row(14, 'assistant', 'done')])
  assert.deepEqual(view.filter(m => m.stopped).map(m => m.id), [12])
  assert.equal(messages[0].stopped, true)
})

test('partial answers retain the stop notice through backfill without changing the text', () => {
  const stopped = { ...live, stopped: true }
  const rows = [row(10, 'user', 'question'), row(11, 'assistant', 'answer', { stopped: true })]
  const messages = backfillSettledReply(mergeLiveChat([], stopped), stopped, rows)
  assert.equal(messages[1].content, 'answer')
  assert.equal(messages[1].stopped, true)
  assert.equal(messages[1].id, 11)
  assert.ok(!mergeLiveChat([], { ...live, stopping: true, stopped: false })[1].stopped)
})

test('attachment uploads show in the transcript only after the server accepts the message', () => {
  const userAttachments = [{ name: 'report.pdf', image: false }]
  const before = history()
  const rejected = { ...live, userMessageId: null, userAttachments, error: 'Invalid attachment' }
  assert.equal(mergeLiveChat(before, rejected), before)
  assert.deepEqual(mergeLiveChat([], { ...live, userAttachments })[0].attachments, userAttachments)
})

test('completed reply receives its persisted ID immediately without leaving the conversation', () => {
  const messages = history()
  assert.equal(messages[1].id, undefined)
  const trace = [{ type: 'reasoning', text: 'thought' }]
  const result = backfillSettledReply(messages, live, [row(10, 'user', 'question'), row(11, 'assistant', 'answer', { trace, agentId: 'writer' })])
  assert.equal(result[1].id, 11)
  assert.equal(result[1].agentId, 'writer')
  assert.equal(result[1].streaming, false)
  assert.deepEqual(result[1].trace, trace)
  assert.equal(result.length, 2)
  assert.equal(messages[1].id, undefined)
})
test('identical replies and asynchronous subagent messages do not select the wrong branch point', () => {
  const rows = [row(1, 'user', 'question'), row(2, 'assistant', 'answer'), row(10, 'user', 'question'), row(12, 'assistant', 'report', { kind: 'subagent' }), row(13, 'assistant', 'answer')]
  assert.deepEqual(backfillSettledReply(history(), live, rows).map(message => message.id), [10, 12, 13])
})
test('a subagent batch arriving before the reply remains separate during reconnect and settlement', () => {
  const subagent = { title: 'Findings', summary: 'Short excerpt', status: 'done', execId: 42 }
  const report = row(11, 'assistant', 'Full report', { kind: 'subagent', subagent })
  const batch = row(12, 'assistant', 'Batch summary', { kind: 'subagent_batch' })
  const user = row(10, 'user', 'question')
  const reconnected = mergeLiveChat([user, report, batch], live)
  assert.deepEqual(reconnected.map(message => message.content), ['question', 'Full report', 'Batch summary', 'answer'])

  const rows = [user, report, batch, row(13, 'assistant', 'answer')]
  assert.equal(mergeLiveChat(rows, live), rows)
  const settled = backfillSettledReply(history(), live, rows)
  assert.deepEqual(settled.map(message => message.id), [10, 11, 12, 13])
  assert.equal(settled[1].content, 'Full report')
  assert.deepEqual(settled[1].subagent, subagent)
  assert.equal(settled[2].kind, 'subagent_batch')
  assert.deepEqual(backfillSettledReply(reconnected, live, rows).map(message => message.id), [10, 11, 12, 13])
})
test('late synchronization does not resurrect a rewound reply or overwrite a replacement', () => {
  const rows = [row(10, 'user', 'question'), row(11, 'assistant', 'answer')]
  const rewound = []
  assert.equal(backfillSettledReply(rewound, live, rows), rewound)
  const replaced = [{ id: 10, role: 'user', content: 'question' }, { id: 22, role: 'assistant', content: 'answer' }]
  assert.equal(backfillSettledReply(replaced, live, rows), replaced)
})
test('running or not yet persisted replies stay unavailable for branching', () => {
  const messages = history()
  const rows = [row(10, 'user', 'question'), row(11, 'assistant', 'answer')]
  assert.equal(backfillSettledReply(messages, { ...live, running: true }, rows), messages)
  assert.equal(backfillSettledReply(messages, live, [row(10, 'user', 'question'), row(20, 'user', 'next'), row(21, 'assistant', 'answer')]), messages)
})
test('backfilling the old turn preserves newer messages', () => {
  const messages = [...history(), { id: 20, role: 'user', content: 'next' }, { role: 'assistant', content: 'partial', streaming: true }]
  const result = backfillSettledReply(messages, live, [row(10, 'user', 'question'), row(11, 'assistant', 'answer')])
  assert.equal(result[1].id, 11)
  assert.equal(result[2], messages[2])
  assert.equal(result[3], messages[3])
})

test('a project delivery does not finish a chat turn or replace the assistant reply', () => {
  const user = row(10, 'user', 'question')
  const card = row(11, 'assistant', '项目需要你决定', { kind: 'project_work' })
  const merged = mergeLiveChat([user, card], live)
  assert.equal(merged.at(-1).content, 'answer')
  const settled = backfillSettledReply(merged, live, [user, card, row(12, 'assistant', 'answer')])
  assert.deepEqual(settled.map(m => m.id), [10, 11, 12])
})

test('progress survives a new round, snapshot overlap, user steering and final backfill', () => {
  const first = row(11, 'assistant', '检查中', { kind: 'progress' })
  const steer = row(12, 'user', '也看一下配置', { kind: 'steer' })
  const second = row(13, 'assistant', '已找到配置', { kind: 'progress' })
  const active = { ...live, running: true, steers: [{ messageId: 12, input: steer.content }],
    interims: [first, second].map(m => ({ messageId: m.id, content: m.content, kind: m.kind })) }
  const start = history()[0]
  const merged = mergeLiveChat([start, first], active)
  assert.deepEqual(merged.map(m => m.content), ['question', first.content, steer.content, second.content, 'answer'])
  assert.equal(merged.at(-1).streaming, true)
  const done = backfillSettledReply(history(), live, [start, first, steer, second, row(14, 'assistant', 'answer')])
  assert.deepEqual(done.map(m => m.id), [10, 11, 12, 13, 14])
  assert.equal(done[3].kind, 'progress')
})

test('stopping after a progress update keeps it without creating a final answer', () => {
  const stopped = { ...live, stopped: true, content: '', interims: [{ messageId: 11, content: '正在查证', kind: 'progress' }] }
  const rows = [row(10, 'user', 'question', { stopped: true }), row(11, 'assistant', '正在查证', { kind: 'progress' })]
  for (const messages of [mergeLiveChat([], stopped), backfillSettledReply([history()[0]], stopped, rows)]) {
    const display = positionStopNotices(messages)
    assert.equal(display.length, 2)
    assert.equal(display[1].kind, 'progress')
    assert.equal(display[1].stopped, true)
    assert.equal(display[0].stopped, false)
  }
})
