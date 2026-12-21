import type { MaPeer, SessionItem, SessionMessage } from '../src/api/client'
import type { GroupMessageView, GroupView } from '../src/api/groups'

let seq = 1
const now = Date.now()
export const peers: MaPeer[] = [
  ['builtin', 'Rukksh', '主控体', '#539bf5'],
  ['Pip-23', 'Pip', '项目助理', '#ab82ff'],
  ['Kai-116', 'Kai', '开发工程师', '#539bf5'],
  ['Nova-339', 'Nova', '研究员', '#eb72ac'],
  ['Mochi-789', 'Mochi', '文案编辑', '#e7a412'],
].map(([id, name, role, roleColor], sort) => ({
  id, name, role, roleColor, sort, builtin: !sort, terminals: [], avatar: null, note: role, modelId: null, executionKind: 'CHAT',
}))

export const sessions: SessionItem[] = []
export const history = new Map<string, SessionMessage[]>()
export const groups: GroupView[] = []
export const groupHistory = new Map<string, GroupMessageView[]>()

function message(role: string, content: string): SessionMessage {
  return { id: seq++, role, content, reasoning: null, trace: null, kind: null, subagent: null, createdAt: new Date().toISOString() }
}

export function session(id: string, title: string, agentId: string | null, transcript: string[]) {
  const time = now - sessions.length * 60000
  const row: SessionItem = { id, title, agentId, unread: false, generating: false, lastInteractionAt: time,
    updatedAt: new Date(time).toISOString(), projectId: null, modelId: null, promptId: null, showCot: null, showRounds: null }
  sessions.push(row)
  history.set(id, transcript.map((line, i) => message(i % 2 ? 'assistant' : 'user', line)))
  return row
}

session('orbit', 'Orbit 离线阅读器', 'Pip-23', [
  '还记得 Orbit 做到哪一步了吗？',
  '文章已经可以离线阅读了。下一步是让你**只凭记得的一句话，就能找回整篇文章**。\n\n1. **Kai** 给标题和正文建全文索引。\n2. **Nova** 用中英文文章验证搜索结果。\n3. **Mochi** 整理发布说明。\n\n你还没定发布日期。可以试试告诉我「记住，Orbit 周五发布」，再去问问 Kai。',
])
session('index', '给文章建全文索引', 'Kai-116', [
  '先给 Orbit 做一个最小的全文索引。', '可以先用 SQLite 的 FTS5 扩展做验证。\n\n```sql\nCREATE VIRTUAL TABLE articles_fts\nUSING fts5(title, body);\n```\n\n下一步要确认设备的 SQLite 版本是否包含 FTS5。',
])
session('reading', '整理阅读笔记', 'Nova-339', [
  '怎么评估离线搜索？', '我把测试集分成了三组。\n\n- 只记得标题中的一个词\n- 只记得正文中的一句话\n- 原文里同时有中文和英文\n\n先在飞行模式下测试，再对比前五条结果。',
])
session('release', '第一版发布说明', 'Mochi-789', [
  '帮我写一句 Orbit 的发布文案。', '只记得文章里的一句话？搜这句话，就能找回整篇文章。断网也行。',
])
session('home', '本周安排', null, [
  '帮我列一下本周计划。', '先完成 **Orbit 的离线搜索**，然后安排一次断网测试。项目里的三项待办已经分给了团队。',
])
session('notes', '书签导入方案', 'Pip-23', ['导入旧书签时怎么去重？', '先按标准化后的网址去重，再人工确认同名的文章。'])

function speech(sessionId: string, content: string, peer?: MaPeer): GroupMessageView {
  return { id: seq++, sessionId, role: peer ? 'peer' : 'user', content, createdAt: Date.now(),
    peerId: peer?.id ?? null, peerName: peer?.name ?? null, trace: null, reasoning: null, kind: null }
}

export function group(id: string, title: string, memberIds: string[]) {
  const row: GroupView = { id, title, memberIds, members: peers.filter(p => memberIds.includes(p.id)),
    modelId: null, projectId: null, routingMode: 'auto', running: false, messageCount: 0, compacted: false,
    lastInteractionAt: now - 90000, createdAt: now, updatedAt: now }
  groups.push(row)
  groupHistory.set(id, [])
  return row
}
const team = group('team', 'Orbit 开发组', peers.slice(1).map(p => p.id))
team.messageCount = groupHistory.get(team.id)!.push(
  speech(team.id, '断网测试准备好了吗？'),
  speech(team.id, '我准备了 12 篇文章，包含中英文混排和相似标题。', peers[3]),
  speech(team.id, '我来检查删除笔记之后，搜索结果会不会残留。', peers[2]),
)

export const notes = ['阅读和搜索需要支持离线使用', '使用 SQLite 存储文章', '使用 FTS5 建立全文索引']
function respond(text: string, agent: string, temporary = false) {
  const saved = text.match(/^(?:remember\s+(?:that\s+)?|(?:请|帮我)?记住[，,:： ]*)(.+)/i)?.[1]?.trim()
  if (saved && !text.endsWith('？') && !text.endsWith('?')) {
    if (temporary) return '这次是临时对话，我不会把它保存到记忆里。'
    notes.push(saved)
    return '记住了。你可以切换到其他智能体，问问它「你记住了什么？」。'
  }
  if (/remember|recall|launch|发布|记忆|记得|记住|回忆|什么时候/i.test(text)) {
    if (temporary) return '当前是临时对话，没有读取之前的记忆。'
    // Quote as plain text, never interpret a saved note as Markdown or HTML.
    return '我最近记下的是\n\n    ' + notes.at(-1)!.replace(/\n/g, '\n    ')
  }
  if (/SQLite|FTS5|离线/i.test(text)) return 'SQLite 能把书库保存在设备上。配合 FTS5，断网时也能根据正文查找文章。'
  if (/你好|hello|hi\b/i.test(text)) return '你好，我是 ' + agent + '。要不要一起看看 Orbit 的发布计划？'
  return '我在这个演示里负责 Orbit 项目。试试问我「为什么选 SQLite？」或者告诉我「记住，Orbit 周五发布」。'
}

const running = new Map<string, AbortController>()
export function stop(id: string) {
  const active = running.get(id)
  active?.abort()
  return { stopped: !!active }
}
const headers = { 'Content-Type': 'text/event-stream' }
export function events(signal: AbortSignal, pulse: boolean) {
  return new Response(new ReadableStream({ start(c) {
    if (pulse) c.enqueue(new TextEncoder().encode('event: pulse\ndata: {"heartbeats":[],"recentRuns":[]}\n\n'))
    signal.addEventListener('abort', () => c.close(), { once: true })
  } }), { headers })
}

// Exercise the normal SSE parser, streaming state, expressions and stop button.
export function stream(row: SessionItem | GroupView, input: string, signal: AbortSignal) {
  const sessionId = row.id
  const isGroup = 'memberIds' in row
  const speaker = isGroup ? row.members.find(p => input.includes('@' + p.name)) ?? row.members[0] :
    peers.find(p => p.id === row.agentId) ?? peers[0]
  if (!speaker || running.has(sessionId)) return Response.json({ message: '当前无法发言' }, { status: 409 })
  const agentId = speaker.id
  const peerId = agentId
  const turn = new AbortController()
  running.set(sessionId, turn)
  signal.addEventListener('abort', () => turn.abort(), { once: true })
  const encoder = new TextEncoder()
  return new Response(new ReadableStream({
    async start(c) {
      const send = (name: string, data: unknown) => c.enqueue(encoder.encode(
        'event: ' + name + '\ndata: ' + JSON.stringify(data) + '\n\n'))
      const user = isGroup ? speech(sessionId, input) : message('user', input)
      row.lastInteractionAt = Date.now()
      if (isGroup) {
        groupHistory.get(sessionId)!.push(user as GroupMessageView)
        send('user_message', user)
        send('speaker_start', { peerId, peerName: speaker.name, avatar: speaker.avatar, role: speaker.role })
      } else {
        row.title ||= input.slice(0, 24)
        history.get(sessionId)!.push(user as SessionMessage)
        send('meta', { sessionId, messageId: user.id })
      }
      await new Promise(resolve => setTimeout(resolve, 700))
      let content = ''
      if (!turn.signal.aborted) {
        const answer = respond(input, speaker.name, row.memoryOff)
        send('expression', { agentId, peerId, expression: 'happy' })
        for (const delta of answer.match(/.{1,4}/gsu) ?? []) {
          if (turn.signal.aborted) break
          send('content', { peerId, delta })
          content += delta
          await new Promise(resolve => setTimeout(resolve, 55))
        }
      }
      const stopped = turn.signal.aborted
      if (isGroup) {
        const reply = speech(sessionId, content, peers.find(p => p.id === peerId))
        row.messageCount = groupHistory.get(sessionId)!.push(reply)
        send('speaker_end', reply)
      } else {
        history.get(sessionId)!.push({ ...message('assistant', content), stopped })
      }
      running.delete(sessionId)
      send('done', { sessionId, userMessageId: user.id, speakers: [peerId], speeches: 1, stopped, message: content, success: true })
      c.close()
    },
  }), { headers })
}
