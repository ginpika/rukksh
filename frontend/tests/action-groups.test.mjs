import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import ts from 'typescript'

const source = readFileSync(new URL('../src/pages/agent/actionGroups.ts', import.meta.url), 'utf8')
const { outputText } = ts.transpileModule(source, {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ES2022 },
})
const { actionTimeline, actionLabel, formatActionDuration } = await import(
  'data:text/javascript;base64,' + Buffer.from(outputText).toString('base64')
)

const update = content => ({ role: 'assistant', kind: 'progress', content })
const reply = trace => ({ role: 'assistant', content: '答复', trace })
const tool = (name, args = {}, round = 0, outcome = 'done', extra = {}) => ({
  type: 'tool', name, args: JSON.stringify(args), round, outcome, ...extra,
})
const speak = (text, purpose) => tool('speak', { text, ...(purpose ? { purpose } : {}) })

test('formatActionDuration formats seconds and minutes clearly', () => {
  assert.equal(formatActionDuration(undefined), '')
  assert.equal(formatActionDuration(400, true), '0 秒')
  assert.equal(formatActionDuration(400, false), '不足 1 秒')
  assert.equal(formatActionDuration(8400), '8 秒')
  assert.equal(formatActionDuration(60_000), '1 分')
  assert.equal(formatActionDuration(72_000), '1 分 12 秒')
})

test('tool purpose decouples grouping from speak and merges continuations across rounds and tools', () => {
  const progress = update('正在排查')
  const answer = reply([
    tool('run_command', { command: 'cd /repo && git status' }, 0, 'done', { purpose: '检查本地工作目录', startedAtMs: 1000, durationMs: 2000 }),
    speak('正在排查'),
    tool('read_file', { path: '/repo/README.md' }, 1, 'done', { purpose: '继续', startedAtMs: 3500, durationMs: 1500 }),
    tool('run_command', { command: 'git fetch origin' }, 2, 'done', { purpose: '拉取远程仓库', startedAtMs: 6000, durationMs: 84_000 }),
    tool('run_command', { command: 'git log -n 5' }, 3, 'done', { purpose: '验证分支和提交记录', startedAtMs: 90_000, durationMs: 8000 }),
  ])
  const { before, groups } = actionTimeline([progress, answer])
  assert.equal(before.has(progress), false)
  assert.deepEqual(before.get(answer), groups)
  assert.deepEqual(groups.map(group => actionLabel(group)), [
    '检查本地工作目录 · 4 秒',
    '拉取远程仓库 · 1 分 24 秒',
    '验证分支和提交记录 · 8 秒',
  ])
  assert.equal(groups[0].steps[0].command, 'cd /repo && git status')
  assert.equal(groups[0].steps[0].target, 'cd /repo && git status')
})

test('parallel calls use wall-clock union duration and stay in request order', () => {
  const answer = reply([
    tool('read_file', { path: '/repo/a.ts' }, 0, 'done', { purpose: '核对模块实现', startedAtMs: 1000, durationMs: 5000 }),
    tool('read_file', { path: '/repo/b.ts' }, 0, 'done', { purpose: '继续', startedAtMs: 1020, durationMs: 3000 }),
  ])
  const { groups } = actionTimeline([answer])
  assert.equal(groups.length, 1)
  assert.equal(actionLabel(groups[0]), '核对模块实现 · 5 秒')
  assert.deepEqual(groups[0].steps.map(step => step.target), ['a.ts', 'b.ts'])
})

test('missing purpose or leading continue falls back to plan step then concrete tool action', () => {
  const plan = content => tool('set_turn_steps', { steps: [{ content, status: 'in_progress' }] }, 0, 'done', { startedAtMs: 1000, durationMs: 500 })
  const answer = reply([
    tool('run_command', { command: 'ls -la' }, 0, 'done', { purpose: '继续', startedAtMs: 1000, durationMs: 2000 }),
  ])
  assert.deepEqual(actionTimeline([answer]).groups.map(group => actionLabel(group)), ['执行命令 · 2 秒'])

  const planned = reply([
    plan('核对构建脚本'),
    tool('read_file', { path: '/repo/build.gradle' }, 0, 'done', { startedAtMs: 2000, durationMs: 1000 }),
  ])
  assert.deepEqual(actionTimeline([planned]).groups.map(group => group.purpose), ['核对构建脚本'])
})

test('new user turn resets inherited purpose and running group ticks live duration', () => {
  const active = { name: 'read_file', callId: 'b' }
  const firstTurn = reply([
    tool('read_file', { path: '/repo/a.ts' }, 0, 'done', { purpose: '排查启动失败', startedAtMs: 1000, durationMs: 2000 }),
  ])
  const secondTurn = {
    ...reply([
      tool('search_web', {}, 0, null, { callId: 'a', startedAtMs: 10_000 }),
      tool('read_file', {}, 0, null, { callId: 'b', startedAtMs: 12_000 }),
    ]),
    streaming: true,
    content: '',
  }
  const { groups } = actionTimeline([{ role: 'user', content: 'q1' }, firstTurn, { role: 'user', content: 'q2' }, secondTurn], [active])
  assert.equal(groups.length, 2)
  assert.equal(actionLabel(groups[0]), '排查启动失败 · 2 秒')
  assert.equal(groups[1].purpose, '搜索网页')
  assert.equal(actionLabel(groups[1], 18_500), '正在搜索网页 · 8 秒')
})

test('legacy public updates still delimit phases and omit done prefix', () => {
  const first = update('进度'), second = update('进度')
  const answer = reply([
    speak('进度', '核对数据'), tool('express'), tool('read_file'), { type: 'reasoning', text: '私密' },
    tool('read_document', { doc_id: 22 }, 1), speak('进度', '运行测试'), tool('run_command', {}, 2, 'failed'),
  ])
  const { before, groups } = actionTimeline([first, { role: 'user', kind: 'steer', content: '继续' }, second, answer])
  assert.equal(before.has(first), false)
  assert.deepEqual(before.get(second), [groups[0]])
  assert.deepEqual(before.get(answer), [groups[1]])
  assert.deepEqual(groups.map(group => actionLabel(group)), ['核对数据', '有步骤失败 · 运行测试'])
  assert.deepEqual(groups.map(group => group.steps.map(step => step.ordinal)), [[1, 2], [4]])
})

test('legacy records expose command previews for run_command and keep safe targets for other tools', () => {
  const answer = reply([
    { ...speak('未发送', '未公开'), outcome: 'denied' },
    tool('run_command', { command: 'cd /app && git status\n--short' }, 0, null),
    tool('read_file', { path: '/private/name.ts' }, 1, null),
    tool('fetch_web', { url: 'https://example.com/private?q=private' }, 2, null),
    { ...tool('web_browser', {}, 3, null), args: 'invalid' },
  ])
  const { groups } = actionTimeline([answer])
  assert.deepEqual(groups.map(group => actionLabel(group)), ['执行工作区命令', '检查工作区与代码', '查找并核对网页资料'])
  assert.deepEqual(groups.flatMap(group => group.steps.map(step => step.target)), [
    'cd /app && git status --short', 'name.ts', 'example.com', undefined,
  ])
  assert.equal(groups[0].steps[0].command, 'cd /app && git status\n--short')
})

test('failed or denied phases retain problems even after later successes', () => {
  for (const outcome of ['denied', 'failed', 'uncertain', 'cancelled']) {
    const answer = reply([tool('read_file', {}, 0, outcome), tool('read_file', {}, 1)])
    assert.equal(actionTimeline([answer]).groups[0].status, outcome)
  }
  assert.equal(actionTimeline([reply([speak('结束', '不产生空组'), tool('express')])]).groups.length, 0)
})
