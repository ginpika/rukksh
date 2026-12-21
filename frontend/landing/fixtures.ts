import { events, group, groupHistory, groups, history, notes, peers, session, sessions, stop, stream } from './conversations'

const now = Date.now()
const today = new Date().toISOString().slice(0, 10)
const settings = {
  models: [{ id: 'demo', name: 'Demo', model: 'demo', baseUrl: 'https://example.invalid/v1', apiKey: '', builtin: false }],
  defaultModelId: 'demo', embedding: { mode: 'llm', model: '', llmModelId: 'demo' }, rerank: { mode: 'off', model: '' },
}
const projects = [{ id: 'orbit', name: 'Orbit', kind: 'software', status: 'active', note: '离线阅读器', createdAt: now, updatedAt: now }]
const tasks = ['建立全文索引', '验证离线检索', '起草发布说明'].map((title, i) => ({
  id: 't' + i, title, state: ['doing', 'ready', 'idea'][i], note: '', projectId: 'orbit', projectName: 'Orbit',
  projectStatus: 'active', version: 1, spentMillis: 0, plannedOn: today, dueAt: null, createdAt: now, updatedAt: now,
}))
const articles = ['离线优先的设计', '全文搜索方案', 'Orbit 发布计划'].map((title, i) => ({
  url: 'article-' + i, title, summary: notes[i], markdown: '## ' + title + '\n\n' + notes[i], createdAt: now, updatedAt: now,
}))
const nodes = ['Orbit', 'SQLite', 'FTS5', '离线阅读', '全文搜索', 'Kai', 'Pip', '阅读笔记', '发布计划'].map((name, i) => ({
  id: String(i), name, type: ['PROJECT','TOOL','TOOL','CONCEPT','CONCEPT','ANCHOR','ANCHOR','CONCEPT','CONCEPT'][i],
  namespace: 'knowledge', props: [], createdAt: now, updatedAt: now,
}))
const edges = ['0 使用 1', '1 扩展 2', '0 支持 3', '2 支持 4', '5 开发 4', '6 跟进 8', '0 包含 7', '0 计划 8', '5 协作 6']
  .map((line, i) => {
    const [from, predicate, to] = line.split(' ')
    return { id: 'e' + i, from, predicate, to, props: [] }
  })
const work = tasks.map((item, i) => ({ id: i + 1, title: item.title, body: item.title, status: 'open',
  sessionId: 'orbit', agentId: peers[i + 2].id, kind: 'progress', createdAt: now, updatedAt: now }))
function memories() {
  return notes.map((body, i) => ({ id: i + 1, title: body.slice(0, 28), body, active: true, status: 'active', layer: 'L1',
    agentId: null, sessionId: 'orbit', scope: 'fact', scopeLabel: '事实', owner: 'USER', domain: 'USER_PROFILE',
    confidence: 1, identity: 'REAL', version: 1, createdAt: now + i, updatedAt: now + i }))
}

const json = (data: unknown) => Response.json(data)
const unavailable = () => Response.json({ message: '此操作需要本地部署的 Rukksh，演示数据仅保留在当前页面。' }, { status: 501 })

export async function demoApi(req: Request): Promise<Response> {
  const url = new URL(req.url)
  const path = url.pathname.slice(4)
  const [, category, id, action] = path.split('/')
  const { method, signal } = req
  if (['/events/stream', '/system/dashboard/stream', '/web/browser/stream'].includes(path) || path.endsWith('/events')) return events(signal, path === '/system/dashboard/stream')
  if (req.headers.get('content-type')?.includes('multipart')) return unavailable()
  const body = req.body ? await req.json() : {}
  if (path === '/agents/peers' && method === 'POST') {
    const peer = { ...peers[1], ...body, id: crypto.randomUUID(), builtin: false, sort: peers.length }
    peers.push(peer)
    return json(peer)
  }
  if (path === '/sessions' && method === 'POST') {
    const created = session(crypto.randomUUID(), '', null, [])
    created.projectId = body.projectId
    created.memoryOff = body.memoryOff
    return json(created)
  }
  if (path === '/sessions' && method === 'DELETE') {
    const deletedIds = sessions.filter(s => (s.agentId || 'builtin') === url.searchParams.get('agentId')).map(s => s.id)
    const removedMessages = deletedIds.reduce((n, key) => n + history.get(key)!.length, 0)
    sessions.splice(0, sessions.length, ...sessions.filter(s => !deletedIds.includes(s.id)))
    return json({ deletedIds, deletedSessions: deletedIds.length, removedMessages, skippedRunning: 0 })
  }
  if (path === '/sessions/previews') return json(Object.fromEntries(sessions.map(s => [s.id, history.get(s.id)?.at(-1)?.content ?? ''])))
  if (path === '/chat/stop') return json(stop(body.sessionId))
  if (path === '/chat/stream') {
    const row = sessions.find(s => s.id === body.sessionId)
    return row ? stream(row, body.input, signal) : unavailable()
  }
  if (path === '/groups' && method === 'POST') {
    const created = group(crypto.randomUUID(), body.title || '新建群聊', body.memberIds)
    return json(Object.assign(created, body))
  }
  if ((category === 'groups' || category === 'sessions') && id) {
    const isGroup = category === 'groups'
    const list = isGroup ? groups : sessions
    const row = list.find(s => s.id === id)
    const messages = (isGroup ? groupHistory : history).get(id)
    if (!row || !messages) return unavailable()
    if (!action && method === 'DELETE') {
      list.splice(list.findIndex(s => s.id === id), 1)
      return json({ sessionId: id, removed: messages.length })
    }
    if (action === 'messages' && !path.includes('/messages/')) return json(messages)
    if (action === 'stream') return stream(row, body.input, signal)
    if (action === 'stop') return json(stop(id))
    if (action === 'live') return json({ sessionId: id, running: false, content: '', trace: [] })
    if (action === 'raw-context') return json({
      body: { model: 'demo', messages: messages.map(({ role, content }) => ({ role, content })) },
      turns: messages.flatMap((m, i) => m.role === 'user' ? [{
        from: i, to: Math.min(i + 2, messages.length), source: 'chat', replyMessageId: messages[i + 1]?.id ?? null,
      }] : []),
    })
    if (action === 'turns') return json({ replyMessageId: Number(path.split('/')[4]), calls: [] })
    if (action === 'context-usage') return json({
      windowTokens: 128000, systemTokens: 1100, dialogueTokens: messages.length * 90, contextTokens: 380,
      toolTokens: 840, overheadTokens: 80, reservedOutputTokens: 4096, safetyTokens: 256,
    })
    if (action === 'scenes' && method === 'GET') return json({ active: null, resumable: [] })
    if (action === 'branch' && !isGroup) {
      const end = messages.findIndex(m => m.id === body.messageId)
      if (end < 0) return unavailable()
      const copy = session(crypto.randomUUID(), row.title + ' · 副本', sessions.find(s => s.id === id)!.agentId, [])
      history.set(copy.id, history.get(id)!.slice(0, end + 1))
      return json(copy)
    }
    if (action === 'rewind') {
      const index = messages.findIndex(m => m.id === body.messageId)
      const removed = messages.splice(index >= 0 ? index : body.keep ?? messages.length)
      return json({ sessionId: id, removed: removed.length })
    }
    if (action === 'config' || action === 'project' || !action) {
      if (method === 'PUT') Object.assign(row, Object.fromEntries(Object.entries(body).filter(([,value]) => value != null)))
      return json(row)
    }
    if (action === 'todos' && method === 'GET') return json(id === 'orbit' ? tasks : [])
  }
  if (path === '/search') {
    return json({ query: body.query, graph: { nodes, edges }, hits: articles.map(a => ({
      kind: 'doc', source: 'doc', title: a.title, snippet: a.summary, url: a.url, sourceRef: a.url, matched: [],
    })), web: { enabled: false, results: [] } })
  }
  if (path === '/todos/' + id + '/state') {
    const task = tasks.find(t => t.id === id)
    if (!task) return unavailable()
    task.state = body.action === 'complete' ? 'done' : body.action === 'drop' ? 'dropped' : 'ready'
    task.version++
    return json(task)
  }
  if (method !== 'GET') return unavailable()
  switch (path) {
    case '/stats': {
      const model = { provider: 'Demo', model: 'demo' }
      const bucket = { ...model, key: 'chat', promptTokens: 1440, completionTokens: 630, totalTokens: 2070,
        calls: 6, unpricedCalls: 6, costs: [] }
      return json({ total: { ...bucket, reportedCalls: 6, estimatedCalls: 0, partialCalls: 0, unsuccessfulCalls: 0, cachedTokens: 0, reasoningTokens: 0 },
        bySource: [bucket], byModel: [bucket], daily: [{ ...bucket, key: today }], from: today, to: today, days: 1,
        timeZone: 'UTC', today, generatedAt: now, sources: ['chat'], models: [model], prices: [], recentCalls: [], recordingFailures: 0 })
    }
    case '/auth/me': return json({ id: 'visitor', username: 'demo', nickname: '访客', role: 'user' })
    case '/health': return json({ status: 'ok' })
    case '/settings': return json(settings)
    case '/settings/tts': return json({ profiles: [], endpoints: [], defaultProfileId: null })
    case '/prompts': return json({ categories: [] })
    case '/agents/peers': return json(peers)
    case '/sessions': return json(sessions)
    case '/groups': return json(groups)
    case '/projects': return json(projects)
    case '/todos/projects': return json(projects.map(p => ({ ...p, openCount: tasks.length, doingCount: 1, completedCount: 0, droppedCount: 0, spentMillis: 0 })))
    case '/todos/overview': return json({ today, zone: 'UTC', now, items: tasks, projects, active: null, todayFocus: [], dayNote: { day: today, body: '', version: 0 } })
    case '/todos/review': return json({ month: today.slice(0,7), now, allocations: [], closed: [], notes: [], footprints: [], activeDays: 0, spentMillis: 0, completedCount: 0, droppedCount: 0 })
    case '/todos/day': return json({ day: today, zone: 'UTC', now, focus: [], hours: [], items: tasks })
    case '/articles': return json({ total: articles.length, items: articles })
    case '/graph/entities': return json(nodes.filter(n => n.name.toLowerCase().includes((url.searchParams.get('q') || '').toLowerCase())))
    case '/graph/anchors':
    case '/graph/neighbors':
    case '/memory/graph/topology': return json({ nodes, edges })
    case '/memory/items': return json(memories())
    case '/memory/working-set':
    case '/memory/observation/working': return json(work)
    case '/memory/health': return json({ grade: 'ok', pollution: { alerts: [] }, crowding: { alerts: [], domains: [] }, drift: { alerts: [], recent: [] } })
    case '/memory/summary': return json({ pendingCandidates: 0, active: notes.length, total: notes.length })
    case '/memory/catalog': return json({ counts: { remembered: notes.length, history: 0, recent: notes.length, attention: 0 },
      attention: [], entries: memories().map(item => ({ item })), total: notes.length, checkedAt: now })
    case '/coding/capabilities': return json({ enabled: true, maxRunMinutes: 30, agent: peers[0] })
    case '/terminal': return json({ targets: [] })
  }
  if (category === 'articles') return json(articles.find(a => a.url === id) ?? null)
  if (category === 'todos') return json({ item: tasks.find(t => t.id === id), focus: [], events: [] })
  if (path.endsWith('/heartbeat')) return json({ enabled: false, content: '', tickMs: 60000 })
  if (path.endsWith('/pulse')) return json({ heartbeats: [], recentRuns: [] })
  if (path.endsWith('/resources')) return json({ planUsage: [] })
  if (path.endsWith('/anchor')) return json({ anchor: null, graph: { nodes: [], edges: [] } })
  if (path.startsWith('/memory/autonomy/')) return json({ policy: { mode: 'review', dailyLimit: 12, dailyTokens: 100000, dailyCost: 5 }, lessons: [], beats: [], excluded: [], available: true, uncertain: [] })
  return json([])
}
