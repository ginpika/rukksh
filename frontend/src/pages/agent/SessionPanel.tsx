import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { ChevronDown, ChevronRight, X } from 'lucide-react'
import {
  ApiError, bindSessionProject, confirmSessionSource, listSessions, compactSession, continueSessionProject, deleteSession, endScene,
  forkScene, listProjects, organizeSessionProject, resumeScene, revokeSessionContinuation, sessionScenes,
  setSceneBranching, settleScene, startScene,
  type Project, type SceneState, type SessionItem,
} from '../../api/client'
import { Select } from '../../components/Select'
import { Switch } from '../../components/Switch'
import { workInbox, type WorkSummary } from '../../api/projectWork'
import SessionTasks from './SessionTasks'
import { workProjectsHref } from '../todo/workRoutes'
import { subscribeSessionEvents } from '../../components/sessionEvents'
import type { ConfirmChatAction } from './useChatConfirmation'
import './sessionPanel.css'

type Props = {
  occluded: boolean
  confirmAction: ConfirmChatAction
  session?: SessionItem
  projectId: string
  temporary: boolean
  running: boolean
  onClose: () => void
  onLookup: () => void
  onProject: (id: string, created?: Project) => void
  onOpen: (id: string) => void
  onDeleted: () => void
}

export default function SessionPanel({ occluded, confirmAction, session, projectId, temporary, running, onClose, onLookup, onProject, onOpen, onDeleted }: Props) {
  const dialog = useRef<HTMLDialogElement>(null)
  const backdropPress = useRef(false)
  const id = session?.id
  const [selection, setSelection] = useState<string>()
  const [sources, setSources] = useState<SessionItem[] | null>()
  const [sourceId, setSourceId] = useState('')
  const owner = session?.agentId || 'builtin'
  const eligible = Array.isArray(sources) ? sources.filter(s => s.id !== id && !s.memoryOff && !s.generating
    && (s.agentId || 'builtin') === owner && (s.projectId || '') === projectId) : []
  const source = eligible.find(s => s.id === sourceId)
  const [orgKind, setOrgKind] = useState('other')
  const project = selection ?? projectId
  const [projects, setProjects] = useState<Project[] | null>()
  const [scenes, setScenes] = useState<SceneState | null>()
  const [revision, setRevision] = useState(0)
  const [busy, setBusy] = useState(false)
  const [feedback, setFeedback] = useState('')
  const [goal, setGoal] = useState<WorkSummary>()
  const [fork, setFork] = useState(false)
  const active = scenes?.active
  const refresh = () => setRevision(n => n + 1)

  useLayoutEffect(() => {
    if (occluded) return
    const node = dialog.current!
    node.showModal()
    return () => node.close()
  }, [occluded])

  useEffect(() => {
    if (occluded) return
    const ctl = new AbortController()
    if (!temporary) void listProjects(ctl.signal)
      .then(rows => { if (!ctl.signal.aborted) setProjects(rows) })
      .catch(() => { if (!ctl.signal.aborted) setProjects(null) })
    if (id) {
      if (!temporary) void listSessions()
        .then(rows => { if (!ctl.signal.aborted) setSources(rows) })
        .catch(() => { if (!ctl.signal.aborted) setSources(null) })
      void sessionScenes(id).then(state => {
        if (!ctl.signal.aborted) setScenes(Array.isArray(state?.resumable) ? state : null)
      }).catch(() => { if (!ctl.signal.aborted) setScenes(null) })
    }
    return () => ctl.abort()
  }, [occluded, id, temporary, revision])

  const [wasOccluded, setWasOccluded] = useState(occluded)
  if (wasOccluded !== occluded) {
    setWasOccluded(occluded)
    if (!occluded) refresh()
  }

  useEffect(() => subscribeSessionEvents(event => {
    if (event.sessionId === id && (event.kind === 'scene' || event.kind === 'todo')) refresh()
  }), [id])

  useEffect(() => {
    if (temporary || occluded || !projectId) return
    const ctl = new AbortController()
    void workInbox(ctl.signal).then(rows => {
      if (!ctl.signal.aborted) setGoal(rows.find(r => r.projectId === projectId && r.phase !== 'done'))
    }).catch(() => { if (!ctl.signal.aborted) setGoal(undefined) })
    return () => ctl.abort()
  }, [projectId, temporary, occluded, revision])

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
  return <dialog ref={dialog} className="rukksh-surface session-panel" aria-labelledby="session-title"
    onCancel={e => { e.preventDefault(); if (!busy) onClose() }}
    onPointerDown={e => { backdropPress.current = e.target === dialog.current }}
    onClick={e => { if (backdropPress.current && e.target === dialog.current && !busy) onClose() }}>
    <div>
      <header>
        <div><h2 id="session-title">对话管理</h2><p title={session?.title ?? undefined}>{session?.title || '新对话'}</p></div>
        <button disabled={busy} className="sl-chat__icon" aria-label="关闭对话管理" onClick={onClose}><X size={18} /></button>
      </header>
      <div className="session-scroll scrollbar-slim">
      <fieldset disabled={busy || running}>
        {!temporary && <section>
          {projects === null ? retry : !projects ? <p>正在读取项目…</p> : <>
            <div className="session-row session-project">
              <span>所属项目</span>
              <Select
                label="所属项目"
                variant="ghost"
                size="sm"
                className="session-select"
                searchable={projects.length > 6}
                searchPlaceholder="搜索项目…"
                disabled={busy || running}
                value={project}
                onChange={setSelection}
                options={[
                  { value: '', label: '不绑定项目' },
                  ...(projectId && !projects.some(p => p.id === projectId) ? [{ value: projectId, label: projectId }] : []),
                  ...projects.filter(p => p.id === projectId || !p.status || p.status === 'active').map(p => ({ value: p.id, label: p.name })),
                ]}
              />
              {project !== projectId && <button className="primary" onClick={() => void run(async () => {
                if (id) await bindSessionProject(id, project || null)
                onProject(project)
                setSelection(undefined)
                return '项目已更新'
              })}>应用</button>}
            </div>
            {project !== projectId && <p>{id ? '切换后将更改记忆范围、重置续接授权，保留聊天记录。' : '首条消息起使用该项目的记忆。'}</p>}
            {projectId && <a className="session-work-link" href={workProjectsHref(projectId)}>
              {goal?.projectId === projectId ? (goal.phase === 'waiting' ? '等你决定 · ' : '项目目标 · ') + goal.title : '查看项目目标与进展'} ↗
            </a>}
          </>}
          {id && !projectId && projects && <details>
            <summary>将对话整理为项目<ChevronDown size={15} /></summary>
            <form onSubmit={event => {
              event.preventDefault()
              const fields = new FormData(event.currentTarget)
              const name = String(fields.get('projectName')).trim()
              if (!name) { setFeedback('请填写项目名称'); return }
              void run(async () => {
                const result = await organizeSessionProject(id, { name, kind: orgKind })
                setSelection(undefined)
                onProject(result.id, result)
                return '已绑定项目「' + result.name + '」'
              })
            }}>
              <input name="projectName" aria-label="项目名称" placeholder="项目名称" required maxLength={120} />
              <Select
                label="项目类型"
                size="sm"
                disabled={busy || running}
                value={orgKind}
                onChange={setOrgKind}
                options={[
                  { value: 'other', label: '通用项目' },
                  { value: 'software', label: '软件开发' },
                  { value: 'research', label: '研究与学习' },
                  { value: 'novel', label: '小说' },
                  { value: 'story', label: '剧本与故事' },
                  { value: 'rpg', label: '角色扮演' },
                ]}
              />
              <p>同名项目符合条件时会直接绑定，已有消息保留。</p>
              <button className="primary">创建或绑定项目</button>
            </form>
          </details>}
        </section>}
        {!temporary && <section>
          <button type="button" className="session-link" onClick={onLookup}>跨会话查阅<ChevronRight size={15} /></button>
          {id && <details>
            <summary>续接对话<ChevronDown size={15} /></summary>
            <div className="session-content">
              <p>持续读取同一项目内的来源对话。切换项目或开启临时模式会清除授权。</p>
              {sources === null ? retry : !sources ? <p>正在读取…</p> : eligible.length === 0
                ? <p>没有可用的来源对话</p> : <div className="session-row">
                <Select label="来源对话" className="session-select" size="sm" searchable disabled={busy || running}
                  value={source?.id ?? ''} onChange={setSourceId}
                  options={[{ value: '', label: '请选择来源对话' }, ...eligible.map(s => ({
                    value: s.id, label: (s.title || '未命名对话') + ' · ' + s.id.slice(0, 8),
                  }))]} />
                <button className="primary" disabled={!source || project !== projectId} onClick={async () => {
                  if (!source || !await confirmAction({
                    title: '授权读取来源对话', confirmLabel: '确认授权',
                    description: `允许「${session?.title || '当前对话'}」读取「${source.title || '未命名对话'}」的历史和后续消息？`,
                    note: `来源 ID ${source.id}。可通过「停止接收续接」撤销所有来源。`,
                  })) return
                  void run(async () => {
                    await confirmSessionSource(id, source.id, owner, projectId || null)
                    setSourceId('')
                    return '已授权所选来源，下轮对话生效'
                  })
                }}>授权续接</button>
              </div>}
              <div className="session-row">
                <button onClick={() => void run(async () => {
                  onOpen((await continueSessionProject(id)).id)
                  return ''
                })}>在新对话中续接</button>
                <button onClick={() => void run(async () => {
                  await revokeSessionContinuation(id)
                  return '已停止从其他会话续接进度'
                })}>停止接收续接</button>
              </div>
            </div>
          </details>}
        </section>}
        {temporary && <section><h3>临时对话</h3><p>不使用个人记忆与经验，聊天记录仍会保存。</p></section>}
        {!id ? <p className="session-hint">发送首条消息后可管理待办、任务段和上下文。</p> : <>
          <SessionTasks key={id + ':' + projectId} id={id} projectId={projectId} agentId={session?.agentId || 'builtin'}
            canDelegate={!!projectId && goal?.projectId !== projectId} temporary={temporary} revision={revision}
            confirmAction={confirmAction} run={run} />
          <details className="session-scenes">
            <summary>任务段<small>{active ? (active.forked ? '副本' : '进行中') + ' · ' + (active.name || '未命名任务')
              : scenes?.resumable.length ? scenes.resumable.length + ' 个可恢复' : ''}</small><ChevronDown size={15} /></summary>
            <div className="session-content">
              {scenes === null ? retry : !scenes ? <p>正在读取…</p> : <>
                {active ? <>
                  {active.rolePrompt && <p>临时角色 · {active.rolePrompt}</p>}
                  {active.constraints && <p>约束 · {active.constraints}</p>}
                  {active.forked ? <div className="session-row">
                    <button onClick={() => void run(async () => {
                      const result = await settleScene(id, active.id, 'merge_summary')
                      onOpen(id)
                      return result.summary ?? ''
                    })}>合并摘要到主线</button>
                    <button className="danger" onClick={async () => {
                      if (await confirmAction({ title: '丢弃副本', description: '丢弃当前副本？副本内容不会合并到主线。', confirmLabel: '确认丢弃' })) void run(async () => {
                        await settleScene(id, active.id, 'discard')
                        return '已返回主线'
                      })
                    }}>丢弃副本</button>
                  </div> : <button onClick={() => void run(async () => {
                    await endScene(id, active.id)
                    return '任务段已结束，可随时恢复'
                  })}>结束任务段</button>}
                </> : <>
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
                    <input name="name" aria-label="任务名称" placeholder="新任务段名称" />
                    <textarea name="role" aria-label="临时角色" placeholder="临时角色（可选）" />
                    <textarea name="constraints" aria-label="任务约束" placeholder="任务约束（可选）" />
                    <Switch size="sm" checked={fork} onChange={setFork} label="创建独立副本，可合并摘要" />
                    {fork && <label>继承主线最近轮数<input name="turns" type="number" min="0" max="12" defaultValue="4" required /></label>}
                    <button className="primary">{fork ? '进入副本' : '开始任务段'}</button>
                  </form>
                  {scenes.resumable.map(s => <div className="session-row" key={s.id}>
                    <span>{s.name || '未命名任务'} · #{s.id}</span>
                    <button onClick={() => void run(async () => { await resumeScene(id, s.id); return '已恢复任务段' })}>恢复</button>
                  </div>)}
                </>}
                <div className="session-row session-row--split">
                  <span className="session-row__label">智能体自主创建副本</span>
                  <Select
                    label="允许智能体自主创建副本"
                    size="xs"
                    align="end"
                    className="session-fork-select"
                    disabled={busy || running}
                    value={String(scenes.forkOverride ?? 'auto')}
                    onChange={choice => {
                      void run(async () => {
                        await setSceneBranching(id, choice === 'auto' ? null : choice === 'true')
                        return '副本权限已更新'
                      })
                    }}
                    options={[
                      { value: 'auto', label: `跟随项目${scenes.forkOverride == null ? (scenes.forkEnabled ? '（开）' : '（关）') : ''}` },
                      { value: 'true', label: '开启' },
                      { value: 'false', label: '关闭' },
                    ]}
                  />
                </div>
              </>}
            </div>
          </details>
          <section className="session-actions">
            <button title="保留最近两轮原文，汇总更早的消息。聊天记录不变。" onClick={() => void run(async () => {
              const result = await compactSession(id)
              return result.compacted ? '已压缩 ' + result.compactedCount + ' 条早期消息' : '暂无可压缩的消息'
            })}>压缩上下文</button>
            <button className="danger" onClick={async () => {
              if (!await confirmAction({
                title: '删除对话', description: `删除「${session?.title || '当前对话'}」的所有消息和草稿？已关联的待办会保留。此操作无法撤销。`,
                note: '已执行的外部操作不会撤销。', confirmLabel: '确认删除对话',
              })) return
              void run(async () => {
                await deleteSession(id)
                onDeleted()
                return ''
              })
            }}>删除对话</button>
          </section>
        </>}
      </fieldset>
      </div>
      {(running || busy || feedback) && <footer className="scrollbar-slim" role="status">{running ? '正在回复，结束后可修改对话。' : busy ? '正在处理…' : feedback}</footer>}
    </div>
  </dialog>
}
