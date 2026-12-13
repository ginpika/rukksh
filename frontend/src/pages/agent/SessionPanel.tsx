import { useEffect, useRef, useState } from 'react'
import { ClipboardList, Folder, Layers, Trash2, X } from 'lucide-react'
import {
  ApiError, bindSessionProject, compactSession, continueSessionProject, deleteSession, endScene,
  forkScene, listProjects, resumeScene, revokeSessionContinuation, sessionScenes, sessionTodos,
  setSceneBranching, settleScene, startScene,
  type Project, type SceneState, type SessionItem, type SessionTodo,
} from '../../api/client'
import { subscribeSessionEvents } from '../../components/sessionEvents'
import './sessionPanel.css'

type Props = {
  session?: SessionItem
  projectId: string
  temporary: boolean
  running: boolean
  onClose: () => void
  onProject: (id: string) => void
  onOpen: (id: string) => void
  onDeleted: () => void
}
const todoStatus: Record<string, string> = { done: '已完成', failed: '失败', pending: '待处理', in_progress: '进行中' }

export default function SessionPanel({ session, projectId, temporary, running, onClose, onProject, onOpen, onDeleted }: Props) {
  const dialog = useRef<HTMLDialogElement>(null)
  const id = session?.id
  const [project, setProject] = useState(projectId)
  const [projects, setProjects] = useState<Project[] | null>()
  const [todos, setTodos] = useState<SessionTodo[] | null>()
  const [scenes, setScenes] = useState<SceneState | null>()
  const [revision, setRevision] = useState(0)
  const [busy, setBusy] = useState(false)
  const [feedback, setFeedback] = useState('')
  const [confirmDelete, setConfirmDelete] = useState(false)
  const [fork, setFork] = useState(false)
  const active = scenes?.active
  const refresh = () => setRevision(n => n + 1)

  useEffect(() => {
    const node = dialog.current!
    node.showModal()
    return () => node.close()
  }, [])

  useEffect(() => {
    const ctl = new AbortController()
    if (!temporary) void listProjects(ctl.signal)
      .then(rows => { if (!ctl.signal.aborted) setProjects(rows) })
      .catch(() => { if (!ctl.signal.aborted) setProjects(null) })
    if (id) {
      void sessionScenes(id).then(state => {
        if (!ctl.signal.aborted) setScenes(Array.isArray(state?.resumable) ? state : null)
      }).catch(() => { if (!ctl.signal.aborted) setScenes(null) })
      void sessionTodos(id).then(rows => {
        if (!ctl.signal.aborted) setTodos(rows)
      }).catch(() => { if (!ctl.signal.aborted) setTodos(null) })
    }
    return () => ctl.abort()
  }, [id, temporary, revision])

  useEffect(() => subscribeSessionEvents(event => {
    if (event.sessionId === id && (event.kind === 'scene' || event.kind === 'todo')) refresh()
  }), [id])

  const run = async (action: () => Promise<string>) => {
    if (busy || running) return
    setBusy(true)
    setFeedback('')
    try {
      setFeedback(await action())
      refresh()
    } catch (e) {
      setFeedback(e instanceof ApiError && e.status === 409 ? '对话状态已变化，请核对后重试。'
        : e instanceof ApiError && e.status === 403 ? '没有执行此操作的权限。' : '操作未完成，请检查对话状态后重试。')
      refresh()
    } finally { setBusy(false) }
  }
  const retry = <button onClick={refresh}>读取失败，重试</button>
  return <dialog ref={dialog} className="session-panel" aria-labelledby="session-title"
    onCancel={e => { e.preventDefault(); if (!busy) onClose() }}
    onClick={e => { if (e.target === dialog.current && !busy) onClose() }}>
    <div>
      <header><div><h2 id="session-title">对话管理</h2><p>{session?.title || '新对话'}</p></div>
        <button disabled={busy} className="sl-chat__icon" aria-label="关闭对话管理" onClick={onClose}><X size={18} /></button>
      </header>
      <div className="session-scroll scrollbar-slim">
      <fieldset disabled={busy || running}>
        {!temporary && <section>
          <h3><Folder size={16} />所属项目</h3>
          {projects === null ? retry : !projects ? <p>正在读取项目…</p> : <>
            <div className="session-row">
              <select aria-label="所属项目" value={project} onChange={e => setProject(e.target.value)}>
                <option value="">不绑定项目</option>
                {projectId && !projects.some(p => p.id === projectId) && <option value={projectId}>{projectId}</option>}
                {projects.filter(p => p.id === projectId || !p.status || p.status === 'active').map(p => <option key={p.id} value={p.id}>{p.name}</option>)}
              </select>
              <button className="primary" disabled={project === projectId} onClick={() => void run(async () => {
                if (id) await bindSessionProject(id, project || null)
                onProject(project)
                return '项目已更新'
              })}>应用</button>
            </div>
            <p>{id ? '切换项目会改变可用记忆并重置续接设置，已有消息仍保留。' : '应用后，第一条消息就会使用所选项目的记忆范围。'}</p>
          </>}
          {id && <div className="session-row">
            <button onClick={() => void run(async () => {
              onOpen((await continueSessionProject(id)).id)
              return ''
            })}>在新对话中续接</button>
            <button onClick={() => void run(async () => {
              await revokeSessionContinuation(id)
              return '已停止从其他会话续接进度'
            })}>停止接收续接</button>
          </div>}
        </section>}
        {temporary && <section><h3>临时对话</h3><p>不使用个人记忆与经验，聊天记录仍会保存。</p></section>}
        {!id ? <section><p>发送首条消息后，可在这里查看待办、切换任务段或压缩上下文。</p></section> : <>
          <section>
            <h3><ClipboardList size={16} />会话待办{todos?.length ? ' · ' + todos.filter(t => t.status === 'done').length + '/' + todos.length : ''}</h3>
            {todos === null ? retry : !todos?.length ? <p>{todos ? '暂无待办' : '正在读取…'}</p> : todos.map(t =>
              <div className="session-task" key={t.seq}><span>{todoStatus[t.status] ?? t.status}</span><div>{t.content}{t.note && <p>{t.note}</p>}</div></div>)}
          </section>
          <section>
            <h3><Layers size={16} />任务段</h3>
            {scenes === null ? retry : !scenes ? <p>正在读取…</p> : <>
              {active ? <>
                <strong>{active.forked ? '副本' : '进行中'} · {active.name || '未命名任务'}</strong>
                {active.rolePrompt && <p>临时角色 · {active.rolePrompt}</p>}
                {active.constraints && <p>约束 · {active.constraints}</p>}
                {active.forked ? <div className="session-row">
                  <button onClick={() => void run(async () => {
                    const result = await settleScene(id, active.id, 'merge_summary')
                    onOpen(id)
                    return result.summary ?? ''
                  })}>合并摘要到主线</button>
                  <button className="danger" onClick={() => {
                    if (window.confirm('丢弃当前副本？副本内容不会合并到主线。')) void run(async () => {
                      await settleScene(id, active.id, 'discard')
                      return '已返回主线'
                    })
                  }}>丢弃副本</button>
                </div> : <button onClick={() => void run(async () => {
                  await endScene(id, active.id)
                  return '任务段已结束，可随时恢复'
                })}>结束任务段</button>}
              </> : <>
                <details><summary>新建任务段或副本</summary>
                  <form onSubmit={e => {
                    e.preventDefault()
                    const data = new FormData(e.currentTarget)
                    const field = (name: string) => String(data.get(name) || '').trim() || null
                    void run(async () => {
                      const args = [id, field('name'), field('role'), field('constraints')] as const
                      if (fork) await forkScene(...args, Number(data.get('turns')))
                      else await startScene(...args)
                      return fork ? '已进入副本' : '已开始任务段'
                    })
                  }}>
                    <input name="name" aria-label="任务名称" placeholder="任务名称" />
                    <textarea name="role" aria-label="临时角色" placeholder="临时角色（可选）" />
                    <textarea name="constraints" aria-label="任务约束" placeholder="任务约束（可选）" />
                    <label><input type="checkbox" checked={fork} onChange={e => setFork(e.target.checked)} /> 创建独立副本，结束时可选择合并摘要</label>
                    {fork && <label>继承主线最近轮数<input name="turns" type="number" min="0" max="12" defaultValue="4" required /></label>}
                    <button className="primary">{fork ? '进入副本' : '开始任务段'}</button>
                  </form>
                </details>
                {scenes.resumable.map(s => <div className="session-row" key={s.id}>
                  <span>{s.name || '未命名任务'} · #{s.id}</span>
                  <button onClick={() => void run(async () => { await resumeScene(id, s.id); return '已恢复任务段' })}>恢复</button>
                </div>)}
              </>}
              <label className="session-row">允许 Agent 自主创建副本
                <select value={String(scenes.forkOverride ?? 'auto')} onChange={e => {
                  const choice = e.target.value
                  void run(async () => {
                    await setSceneBranching(id, choice === 'auto' ? null : choice === 'true')
                    return '副本权限已更新'
                  })
                }}>
                  <option value="auto">跟随项目{scenes.forkOverride == null && (scenes.forkEnabled ? '（开）' : '（关）')}</option>
                  <option value="true">开启</option><option value="false">关闭</option>
                </select>
              </label>
            </>}
          </section>
          <section>
            <button onClick={() => void run(async () => {
              const result = await compactSession(id)
              return result.compacted ? '已压缩 ' + result.compactedCount + ' 条早期消息' : '暂无可压缩的消息'
            })}>压缩上下文</button>
            <p>保留最近两轮原文，将更早的上下文整理为摘要。聊天记录不变。</p>
          </section>
          <section>
            {!confirmDelete ? <button className="danger" onClick={() => { setFeedback(''); setConfirmDelete(true) }}><Trash2 size={14} />删除对话</button> : <>
              <p>此对话的所有消息和草稿都将删除，无法恢复。已执行的外部操作不会撤销。</p>
              <div className="session-row"><button onClick={() => setConfirmDelete(false)}>取消</button>
                <button className="danger" onClick={() => void run(async () => {
                  await deleteSession(id)
                  onDeleted()
                  return ''
                })}>确认删除对话</button></div>
            </>}
          </section>
        </>}
      </fieldset>
      </div>
      {(running || busy || feedback) && <footer role="status">{running ? '正在回复，结束后可修改对话。' : busy ? '正在处理…' : feedback}</footer>}
    </div>
  </dialog>
}
