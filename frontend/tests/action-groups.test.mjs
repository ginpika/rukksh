import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import ts from 'typescript'

const source = readFileSync(new URL('../src/pages/agent/actionGroups.ts', import.meta.url), 'utf8')
const { outputText } = ts.transpileModule(source, {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ES2022 },
})
const { actionTimeline, actionLabel } = await import('data:text/javascript;base64,' + Buffer.from(outputText).toString('base64'))

const update = content => ({ role:'assistant', kind:'progress', content })
const reply = trace => ({ role:'assistant', content:'答复', trace })
const tool = (name, args = {}, round = 0, outcome = 'done') => ({ type:'tool', name, args:JSON.stringify(args), round, outcome })
const speak = (text, purpose) => tool('speak', { text, purpose })

test('public updates delimit phases across rounds and retain original tool detail ordinals', () => {
  const first = update('进度'), second = update('进度')
  const answer = reply([
    speak('进度', '核对数据'), tool('express'), tool('read_file'), { type:'reasoning', text:'私密' },
    tool('read_document', { doc_id:22 }, 1), speak('进度', '运行测试'), tool('run_command', {}, 2, 'failed'),
  ])
  const { before, groups } = actionTimeline([first, { role:'user', kind:'steer', content:'继续' }, second, answer])
  assert.equal(before.has(first), false)
  assert.deepEqual(before.get(second), [groups[0]])
  assert.deepEqual(before.get(answer), [groups[1]])
  assert.deepEqual(groups.map(actionLabel), ['已完成 · 核对数据', '有步骤失败 · 运行测试'])
  assert.deepEqual(groups.map(group => group.steps.map(step => step.ordinal)), [[1, 2], [4]])
})

test('legacy records group by tool purpose without inventing success or leaking raw input', () => {
  const answer = reply([
    { ...speak('未发送', '未公开'), outcome:'denied' },
    tool('run_command', { command:'git status --private' }, 0, null),
    tool('read_file', { path:'/private/name.ts' }, 1, null),
    tool('fetch_web', { url:'https://example.com/private?q=private' }, 2, null),
    { ...tool('web_browser', {}, 3, null), args:'invalid' },
  ])
  const { groups } = actionTimeline([answer])
  assert.deepEqual(groups.map(actionLabel), ['检查工作区与代码', '查找并核对网页资料'])
  assert.deepEqual(groups.flatMap(group => group.steps.map(step => step.target)), ['git status', 'name.ts', 'example.com', undefined])
})

test('a current plan supplies the title until a new step starts', () => {
  const plan = content => tool('set_turn_steps', { steps:[{ content, status:'in_progress' }] })
  const { groups } = actionTimeline([reply([plan('找出入口'), tool('read_file'), plan('修复问题'), tool('apply_patch')])])
  assert.deepEqual(groups.map(group => group.purpose), ['找出入口', '修复问题'])
  assert.deepEqual(groups.map(group => group.steps.length), [2, 2])
})

test('live parallel calls match by id and stopping leaves prior groups intact', () => {
  const active = { name:'read_file', callId:'b' }
  const answer = { ...reply([
    tool('search_web'), speak('准备读取', '检查文件'),
    ...['a', 'b'].map(callId => ({ ...tool('read_file'), callId, outcome:null })),
  ]), streaming:true, content:'' }
  const progress = update('准备读取')
  const { groups } = actionTimeline([progress, answer], [active])
  assert.deepEqual(groups.map(actionLabel), ['已完成 · 查找并核对网页资料', '正在检查文件'])
  assert.equal(groups[1].steps[0].active, undefined)
  assert.equal(groups[1].steps[1].active, active)
  const stopped = actionTimeline([progress, { ...answer, streaming:false, stopped:true }])
  assert.deepEqual(stopped.groups.map(group => group.status), ['done', 'cancelled'])
})

test('failed or denied phases retain problems even after later successes', () => {
  for (const outcome of ['denied', 'failed', 'uncertain', 'cancelled']) {
    const answer = reply([tool('read_file', {}, 0, outcome), tool('read_file', {}, 1)])
    assert.equal(actionTimeline([answer]).groups[0].status, outcome)
  }
  assert.equal(actionTimeline([reply([speak('结束', '不产生空组'), tool('express')])]).groups.length, 0)
})
