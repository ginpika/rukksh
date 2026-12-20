import { AppIcon } from '../../components/AppIcon'
import { memo, useCallback, useEffect, useId, useLayoutEffect, useRef, useState } from 'react'
import Markdown from 'react-markdown'
import remarkGfm from 'remark-gfm'
import type { ModelView, WorkspaceDirView, WorkspaceFileView } from '../../api/client'
import { listProjectWorkspaceBindings, type ProjectWorkspaceBinding } from '../../api/groups'
import { acceptCodingChanges, cancelCodingRun, codingDiff, codingError, codingProjectFile, codingProjectFiles, resumeCodingRun, startCodingRun, steerCodingRun, type CodingAgent, type CodingCapabilities, type CodingDiff, type CodingEvent, type CodingProject, type CodingRun } from '../../api/coding'
import { Button } from '../../components/ui'
import { Select } from '../../components/Select'
import PeerAvatar from '../../components/PeerAvatar'
import { ModelBrandIcon } from '../../components/ModelBrandIcon'
import CodingIcon from './CodingIcon'
import { currentAttemptText, ACTIVE, codingStatus } from './state'
import CodingAgentProfileLink from './CodingAgentProfileLink'
import CodingTimeline from './CodingTimeline'
import { type TranscriptView } from './CodingTimeline'
import CodingChildren from './CodingChildren'
import type { CodingSession } from '../../api/coding'
import { useCodingDraft } from './useCodingDraft'
import { useCodingFeed } from './useCodingFeed'
import { eventData, pendingCommand } from './timeline'
import { codingPermissions, decideCodingCommand } from '../../api/coding'
import CodingTerminalPanel from './CodingTerminalPanel'
import CodingRunSettings from './CodingRunSettings'
import CodingDiffPanel from './CodingDiffPanel'
import CodingReview from './CodingReview'
import CodingProjectTab, { CodingProjectTabPanel, type ProjectPickerContent } from './CodingProjectTab'
import CodingToolbar from './CodingToolbar'
import CodingGitStatus from './CodingGitStatus'
import CodingContextStatus from './CodingContextStatus'
import { readTerminalLayout, saveTerminalLayout } from './terminalLayout'
import { workProjectsHref, workTasksHref } from '../todo/workRoutes'

const RESUME = new Set(['REVIEWABLE', 'PAUSED', 'INTERRUPTED', 'FAILED', 'CANCELLED'])
const GREETINGS = [
  'Hello，world！',
  '先让它跑起来，再让它跑得快。',
  '代码是写给人读的，顺便给机器运行。',
  '在我机器上是好的。',
  '递归的第一步：先理解递归。',
  '世界上有 10 种人，懂二进制的和不懂的。',
  '删掉一行代码，也算今天的进度。',
  '写代码五分钟，取名两小时。',
  '昨天的我，为什么要这么写？',
  'TODO：明天处理。写于三年前。',
]

function randomGreeting(previous?: string) {
  const choices = GREETINGS.filter(line => line !== previous)
  return choices[Math.floor(Math.random() * choices.length)]
}

const VALIDATION: Record<string, string> = { NOT_RUN: '尚未验证', PASSED: '验证通过', FAILED: '验证失败', BLOCKED: '验证受阻', STALE: '验证版本已变化' }
function data(event: CodingEvent): Record<string, unknown> { try { return JSON.parse(event.payload) as Record<string, unknown> } catch { return {} } }
type Draft = { input: string }
type Props = {
  project: CodingProject
  home: boolean
  draftKey: string
  paused: boolean
  chatSessionId?: string
  members: CodingAgent[]
  requestedAgent: string
  onChooseAgent: (agentId: string) => void
  requestedGlobalProject?: string
  models: ModelView[]
  caps: CodingCapabilities
  runs: CodingRun[]
  sessions: CodingSession[]
  runId: string
  onRunChanged: (run: CodingRun) => void
  onSelectRun: (id: string, draft?: Draft, agentId?: string) => void
  initialDraft?: Draft
  loadError?: string
  onReload?: () => Promise<void>
  onChooseProject: () => void
  onCloseProjectPicker: () => void
  projectPicker?: ProjectPickerContent
}

const FileTree = memo(function ProjectFileTree({ projectId, path = '.', runId, revision, active, onOpen, depth = 0 }: { projectId: string; path?: string; runId?: string; revision: number | string; active: string; onOpen: (path: string) => void; depth?: number }) {
  const [view, setView] = useState<WorkspaceDirView | null>(null)
  const [expanded, setExpanded] = useState<Set<string>>(new Set())
  const [error, setError] = useState('')
  useEffect(() => {
    let stopped = false; setError('')
    void codingProjectFiles(projectId, path, runId).then(result => { if (!stopped) setView(result) }).catch(e => { if (!stopped) setError(codingError(e)) })
    return () => { stopped = true }
  }, [projectId, path, runId, revision])
  if (error) return <p className="coding-tree-note" role="alert">{error}</p>
  if (!view) return <p className="coding-tree-note">读取文件…</p>
  if (!view.entries.length) return depth === 0 ? <p className="coding-tree-note">项目目录为空。从右侧描述你想创建的内容。</p> : <p className="coding-tree-note" style={{ paddingLeft: depth * 14 + 24 }}>空目录</p>
  return <>{view.entries.map(entry => {
    const full = path === '.' ? entry.name : `${path}/${entry.name}`
    const open = expanded.has(entry.name)
    return <div key={full}><button className={`coding-tree-row ${active === full ? 'is-active' : ''}`} style={{ paddingLeft: depth * 14 + 12 }} onClick={() => { if (entry.dir) setExpanded(previous => { const next = new Set(previous); if (open) next.delete(entry.name); else next.add(entry.name); return next }); else onOpen(full) }} title={full} aria-expanded={entry.dir ? open : undefined}><span className="coding-tree-caret">{entry.dir && <CodingIcon name={open ? 'down' : 'chevron'} />}</span><span className={entry.dir ? 'coding-folder' : 'coding-file-glyph'}><CodingIcon name={entry.dir ? 'folder' : 'file'} /></span><span className="coding-tree-name">{entry.name}</span></button>{entry.dir && open && depth < 12 && <FileTree projectId={projectId} path={full} runId={runId} revision={revision} active={active} onOpen={onOpen} depth={depth + 1} />}</div>
  })}</>
})

export default function CodingStudio({ home, draftKey, paused, chatSessionId, members, requestedAgent, onChooseAgent, project, requestedGlobalProject = '', models, caps, runs, sessions, runId, onRunChanged, onSelectRun, initialDraft, loadError, onReload, onChooseProject, onCloseProjectPicker, projectPicker }: Props) {
  const [workspaceBindings, setWorkspaceBindings] = useState<ProjectWorkspaceBinding[]>([])
  useEffect(() => {
    const controller = new AbortController()
    void listProjectWorkspaceBindings(controller.signal).then(bindings => {
      if (!controller.signal.aborted) setWorkspaceBindings(bindings)
    }).catch(() => undefined)
    return () => controller.abort()
  }, [project.id, project.workspaceId])
  const { run, events, children, childError, session, history, sessionError, pollError, update,
    refreshChildren } = useCodingFeed(runId, project.id, home ? requestedAgent : undefined, paused, onRunChanged)
  const memberId = run?.agentId || runs.find(item => item.id === runId)?.agentId || requestedAgent
  const member = members.find(item => item.id === memberId)
  const [greeting, setGreeting] = useState(() => randomGreeting())
  const memberHintId = useId()
  const [transcript, setTranscript] = useState<TranscriptView>(() => { const saved = localStorage.getItem('rukksh.coding.transcript'); return saved === 'normal' || saved === 'verbose' ? saved : 'thinking' })
  const [diff, setDiff] = useState<CodingDiff | null>(null)
  const [diffError, setDiffError] = useState('')
  const [diffLoading, setDiffLoading] = useState(false)
  const [view, setView] = useState<'code' | 'diff'>('code')
  const [projectTabActive, setProjectTabActive] = useState(false)
  const showProjectPicker = !!projectPicker && projectTabActive
  const projectTabId = useId()
  const fileViewButton = useRef<HTMLButtonElement>(null)
  const [fullscreen, setFullscreen] = useState(false)
  const studio = useRef<HTMLDivElement>(null), fullscreenButton = useRef<HTMLButtonElement>(null)
  useEffect(() => {
    if (!fullscreen || !studio.current) return
    const outside: { element: HTMLElement; inert: boolean }[] = []
    // 全屏保留原 DOM 与终端连接，并暂停被覆盖的导航区域的键盘交互。
    for (let current: HTMLElement = studio.current; current.parentElement; current = current.parentElement) {
      for (const sibling of current.parentElement.children) {
        if (sibling !== current && sibling instanceof HTMLElement) { outside.push({ element: sibling, inert: sibling.inert }); sibling.inert = true }
      }
    }
    const exit = (event: KeyboardEvent) => {
      if (event.key !== 'Escape' || event.defaultPrevented || document.querySelector('dialog[open]') || studio.current?.querySelector('[aria-modal="true"], [role="combobox"][aria-expanded="true"]') || (event.target instanceof Element && event.target.closest('.xterm'))) return
      event.preventDefault(); setFullscreen(false); fullscreenButton.current?.focus()
    }
    window.addEventListener('keydown', exit)
    return () => { window.removeEventListener('keydown', exit); outside.forEach(({ element, inert }) => { element.inert = inert }) }
  }, [fullscreen])
  const [terminalLayout, setTerminalLayout] = useState(() => readTerminalLayout(project.id))
  const { inEditor: terminalInEditor, view: terminalView, open: terminalOpen } = terminalLayout
  const setTerminalView = useCallback((view: boolean) => setTerminalLayout(previous => ({ ...previous, view })), [])
  const setTerminalOpen = useCallback((open: boolean) => setTerminalLayout(previous => ({ ...previous, open })), [])
  const toggleTerminalLayout = () => {
    if (!terminalInEditor) setProjectTabActive(false)
    setTerminalLayout(previous => ({ ...previous, inEditor: !previous.inEditor, view: !previous.inEditor }))
  }
  const [terminalTabsHost, setTerminalTabsHost] = useState<HTMLDivElement | null>(null)
  const activateTerminal = useCallback(() => {
    setProjectTabActive(false)
    setTerminalView(true)
  }, [setTerminalView])
  const leaveTerminal = useCallback(() => setTerminalView(false), [setTerminalView])
  const showTerminal = !showProjectPicker && terminalInEditor && terminalView
  useEffect(() => { saveTerminalLayout(project.id, terminalLayout) }, [project.id, terminalLayout])
  const [filePath, setFilePath] = useState('')
  const [tabs, setTabs] = useState<string[]>([])
  const [file, setFile] = useState<WorkspaceFileView | null>(null)
  const [fileError, setFileError] = useState('')
  const [fileLoading, setFileLoading] = useState(false)
  const [source, setSource] = useState<'origin' | 'copy'>('origin')
  const [revision, setRevision] = useState(0)
  const { input, model, reviewChoice, edit, requestId, started } = useCodingDraft(draftKey, initialDraft, home ? created => {
    if (created.agentId !== requestedAgent || created.repositoryId !== project.id) return
    onRunChanged(created)
    onSelectRun(created.id, undefined, requestedAgent)
  } : undefined)
  const setInput = (input: string) => edit({ input })
  const setModel = (model: string) => edit({ model })
  const [settings, setSettings] = useState(false)
  const [savedReview, setAutoReview] = useState(() => localStorage.getItem('rukksh.coding.autoReview') !== 'false')
  const autoReview = reviewChoice?.attempt === (run?.attempt ?? 0) ? reviewChoice.enabled : savedReview
  const [managedId, setManagedId] = useState('')
  const managed = !!runId && managedId === runId
  const [permissionLoading, setPermissionLoading] = useState(!!runId), [permissionError, setPermissionError] = useState(''), [permissionRevision, setPermissionRevision] = useState(0)
  const [acknowledge, setAcknowledge] = useState(false)
  const [reviewedDiff, setReviewedDiff] = useState<CodingDiff | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [side, setSide] = useState<'files' | 'agent'>('agent')
  useLayoutEffect(() => {
    if (showProjectPicker && side === 'files') document.getElementById(projectTabId)?.focus()
  }, [showProjectPicker, projectTabId, side])
  const [explorerTab, setExplorerTab] = useState<'files' | 'sessions'>('files')
  const explorerId = useId()
  const [following, setFollowing] = useState(true)
  const selected = useRef(runId)
  useEffect(() => { selected.current = runId }, [runId])
  const composer = useRef<HTMLTextAreaElement>(null)
  const scroll = useRef<HTMLDivElement>(null)
  const confirmElement = useRef<HTMLElement>(null)
  const working = !!run && ACTIVE.has(run.status)
  const [answered, setAnswered] = useState('')
  const pending = run?.status === 'RUNNING' && !managed && !paused ? pendingCommand(events, run.attempt) : null
  const decide = (allow: boolean) => void action(async () => {
    if (!pending) return
    await decideCodingCommand(runId, pending.requestId, allow)
    setAnswered(pending.requestId)
  })
  const copyId = source === 'copy' && runId ? runId : undefined
  const selectRun = (id: string) => { if (id !== runId || !id) { if (!id) setInput(''); onSelectRun(id) } }
  const action = async (work: () => Promise<void>) => { if (busy) return; const task = runId; setBusy(true); setError(''); try { await work() } catch (e) { if (selected.current === task) setError(codingError(e)) } finally { setBusy(false) } }
  useEffect(() => {
    if (paused) return
    setPermissionError(''); setPermissionLoading(!!runId)
    if (!runId) { setAutoReview(localStorage.getItem('rukksh.coding.autoReview') !== 'false'); return }
    let stopped = false
    void codingPermissions(runId).then(policy => { if (!stopped) { setAutoReview(policy.autoReview); setManagedId(policy.projectManaged ? runId : '') } }).catch(e => { if (!stopped) setPermissionError(codingError(e)) }).finally(() => { if (!stopped) setPermissionLoading(false) })
    return () => { stopped = true }
  }, [runId, permissionRevision, paused, run?.attempt])
  useEffect(() => {
    setDiff(null); setDiffError(''); setDiffLoading(false); setReviewedDiff(null)
    setError(''); setAcknowledge(false); setFollowing(true)
    if (home) { setSide('agent'); setView('code') }
    if (!runId) setSource('origin')
  }, [runId, home])
  useEffect(() => {
    if (run?.id) edit({ model: run.modelId || '', attempt: run.attempt })
  }, [run?.id, run?.attempt, run?.modelId, edit])
  const artifact = run?.artifactHash
  const fileRevision = copyId ? `${revision}:${artifact || ''}` : revision
  useEffect(() => {
    if (paused || view !== 'diff' || !runId) return
    let stopped = false; setDiffError(''); setDiffLoading(true); setDiff(null)
    void codingDiff(runId).then(result => { if (!stopped) setDiff(result) }).catch(e => { if (!stopped) setDiffError(codingError(e)) }).finally(() => { if (!stopped) setDiffLoading(false) })
    return () => { stopped = true }
  }, [view, runId, artifact, revision, paused])
  useEffect(() => {
    setFile(null); setFileError(''); setFileLoading(false); if (!filePath) return
    let stopped = false; setFileLoading(true)
    void codingProjectFile(project.id, filePath, copyId).then(result => { if (!stopped) setFile(result) }).catch(e => { if (!stopped) setFileError(codingError(e)) }).finally(() => { if (!stopped) setFileLoading(false) })
    return () => { stopped = true }
  }, [project.id, filePath, copyId, fileRevision])
  useLayoutEffect(() => {
    const log = scroll.current
    if (!runId || !following || !log) return
    // 输入框随文本增高时，保持最新回复可见，不打断向上翻阅。
    const observer = new ResizeObserver(() => { log.scrollTop = log.scrollHeight })
    observer.observe(log)
    return () => observer.disconnect()
  }, [following, runId])
  useEffect(() => { if (runId && following && scroll.current) scroll.current.scrollTop = scroll.current.scrollHeight }, [events.length, run?.answer, following, runId])
  useEffect(() => {
    if (!reviewedDiff) return
    const previous = document.activeElement instanceof HTMLElement ? document.activeElement : null
    confirmElement.current?.focus()
    const handle = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.preventDefault()
        event.stopPropagation()
        if (!busy) setReviewedDiff(null)
        return
      }
      if (event.key !== 'Tab') return
      const buttons = [...(confirmElement.current?.querySelectorAll<HTMLButtonElement>('button:not(:disabled)') || [])]
      const first = buttons[0], last = buttons[buttons.length - 1]
      if (!first) { event.preventDefault(); return }
      if (event.shiftKey && (document.activeElement === first || document.activeElement === confirmElement.current)) { event.preventDefault(); last.focus() }
      else if (!event.shiftKey && (document.activeElement === last || document.activeElement === confirmElement.current)) { event.preventDefault(); first.focus() }
    }
    document.addEventListener('keydown', handle)
    return () => { document.removeEventListener('keydown', handle); if (previous?.isConnected) previous.focus() }
  }, [reviewedDiff, busy])
  const selectEditorView = useCallback((next: 'code' | 'diff') => {
    setProjectTabActive(false)
    setView(next)
    setTerminalView(false)
  }, [setTerminalView])
  const openFile = useCallback((path: string) => {
    setFilePath(path)
    setTabs(previous => previous.includes(path) ? previous : [...previous, path].slice(-8))
    selectEditorView('code')
  }, [selectEditorView])
  const closeFile = (path: string) => { const next = tabs.filter(tab => tab !== path); setTabs(next); if (filePath === path) setFilePath(next[next.length - 1] || '') }
  const finished = run?.status === 'COMPLETED' || run?.status === 'REVERTED'
  const send = () => void action(async () => {
    if (run && !finished) {
      if (working) update(await steerCodingRun(run.id, input))
      else update(await resumeCodingRun(run.id, input, acknowledge, autoReview))
      if (selected.current !== runId) return
      setInput(''); setAcknowledge(false)
    } else {
      const body = { repositoryId: project.id, agentId: memberId,
        ...(!run && chatSessionId ? { chatSessionId } : {}), prompt: input, modelId: model || null, runner: 'WORKSPACE' as const, autoReview, ...(finished && session ? { sessionId: session.id } : {}) }
      const created = await startCodingRun(body, requestId(body))
      if (!home) started(created)
      onRunChanged(created)
      if (!studio.current || selected.current !== runId) return
      onSelectRun(created.id, undefined, memberId)
    }
    setFollowing(true)
  })
  const openAccept = () => void action(async () => {
    if (!run || !canReview) return
    const fresh = await codingDiff(run.id)
    if (selected.current !== run.id) return
    setDiff(fresh); setDiffError(''); selectEditorView('diff'); setSide('files')
    if (view === 'diff' && !showProjectPicker) {
      if (!diff || diff.artifactHash !== fresh.artifactHash) {
        setError('差异已更新，请重新审阅后再应用')
        return
      }
      setReviewedDiff(fresh)
    }
  })
  const text = currentAttemptText(events, run?.attempt || 1)
  const budget = [...events].reverse().find(event => event.type === 'budget.updated' && Number(data(event).attempt) === run?.attempt)
  const budgetData = budget ? data(budget) : null
  const historical = !!session?.lastRunId && session.lastRunId !== runId
  const sendLabel = working ? '发送' : run ? '继续' : '开始'
  const selectedModel = run && !finished ? run.modelId || '' : model
  const agentModel = models.find(item => item.id === member?.modelId)?.name || member?.modelId
  const modelTitle = selectedModel ? models.find(item => item.id === selectedModel)?.name || selectedModel
    : agentModel ? `跟随 Agent · ${agentModel}` : '跟随成员配置'
  const newTask = () => {
    setGreeting(randomGreeting(greeting))
    if (!runId) edit({ input: '', model: '' })
    onSelectRun('', undefined, memberId)
    setSide('agent')
    requestAnimationFrame(() => composer.current?.focus())
  }
  const taskActions = <div className="coding-task-actions">
    {!home && !runId ? (
      <div className="coding-agent-picker" title={member ? `切换 Agent · ${member.name}` : '选择 Agent'}>
        <Select label="编程成员" ariaDescribedBy={memberHintId} size="sm" variant="ghost" value={memberId} placeholder="?"
          searchable searchPlaceholder="搜索 Agent…" menuMinWidth={220} disabled={busy || !members.length}
          onChange={onChooseAgent} options={members.map(item => ({
            value: item.id,
            label: item.name,
            icon: <span aria-hidden="true"><PeerAvatar agentId={item.id} name={item.name} avatar={item.avatar} size="h-6 w-6" textClass="text-xs" /></span>,
          }))} />
      </div>
    ) : <CodingAgentProfileLink agent={member ?? { id: memberId, name: '成员不可用', modelId: null }} working={working} />}
    <button type="button" className="coding-composer-icon" aria-label="新任务" title="新任务" onClick={newTask}><AppIcon name="new-chat" size={17} /></button>
  </div>
  const startsTurn = !run || finished
  const disabledSend = managed || busy || permissionLoading || !!permissionError || historical
    || !project.enabled || !caps.enabled || (!!runId && !run) || (startsTurn && !member)
    || (!!run && ['CANCELLING', 'ACCEPTING'].includes(run.status))
    || (!!run && !working && !startsTurn && !RESUME.has(run.status))
    || ((working || startsTurn) && !input.trim()) || (finished && !session)
  const lines = (file?.content || '').split('\n')
  const previousTurns = history.slice(0, Math.max(0, history.findIndex(item => item.id === runId)))
  const standaloneRuns = runs.filter(item => !item.sessionId && !sessions.some(s => s.lastRunId === item.id || s.id === item.id))
  const globalProjects = workspaceBindings.filter(binding =>
    binding.enabled && binding.repositoryId === project.id && binding.workspaceId === project.workspaceId,
  )
  const linkedProject = globalProjects.find(binding => binding.projectId === requestedGlobalProject)?.projectId
  const globalProject = linkedProject || (globalProjects.length === 1 ? globalProjects[0].projectId : undefined)
  const globalProjectLabel = globalProject ? '项目详情' : '项目目录'
  const canReview = !managed && !permissionLoading && !permissionError && run?.status === 'REVIEWABLE' && run.mode !== 'PLAN'
  const diffPanel = <CodingDiffPanel diff={diff} error={diffError} loading={diffLoading} busy={busy}
    onRetry={() => setRevision(value => value + 1)}
    onReview={canReview ? openAccept : undefined}
    onFile={home ? undefined : path => { setSource('copy'); openFile(path) }} />
  return <div ref={studio} className={`coding-studio ${home ? 'home-code-studio' : 'coding-mobile-' + side}${fullscreen ? ' is-fullscreen' : ''}${showProjectPicker ? ' is-choosing-project' : ''}`}>
    {!home && <>
    <CodingToolbar backHref={linkedProject ? workProjectsHref(linkedProject) : undefined}
      backLabel={linkedProject ? '返回项目详情' : undefined} onChooseProject={() => {
      setSide('files')
      setProjectTabActive(true)
      onChooseProject()
      if (showProjectPicker && side === 'files') document.getElementById(projectTabId)?.focus()
    }} projectTabId={projectPicker ? projectTabId : undefined} actions={<>
      {run && member && <a className="coding-toolbar-icon" aria-label="在首页继续编程" title="在首页继续编程"
        href={run.chatSessionId ? `#/?workChat=${encodeURIComponent(run.chatSessionId)}`
          : `#/?codingRun=${encodeURIComponent(run.id)}&project=${encodeURIComponent(project.id)}&agent=${encodeURIComponent(memberId)}`}>
        <AppIcon name="chat" />
      </a>}
      <a className="coding-toolbar-icon" href={`#/workspace?target=${encodeURIComponent(project.workspaceId)}`} aria-label="工作空间" title="工作空间">
        <AppIcon name="workspace" />
      </a>
      {!linkedProject && globalProjects.length > 0 && <a className="coding-toolbar-icon" href={workProjectsHref(globalProject)} aria-label={globalProjectLabel} title={globalProjectLabel}>
        <AppIcon name="folder-open" />
      </a>}
      {globalProject && <a className="coding-toolbar-link" href={workTasksHref(globalProject)} aria-label="项目待办" title="项目待办">
        <AppIcon name="todo" /><span className="coding-toolbar-link-label">项目待办</span>
      </a>}
      <button ref={fullscreenButton} type="button" className="coding-toolbar-icon" aria-label={fullscreen ? '退出全屏' : '全屏 IDE'} title={fullscreen ? '退出全屏' : '全屏 IDE'} aria-pressed={fullscreen} onClick={() => setFullscreen(value => !value)}><AppIcon name={fullscreen ? 'exit-fullscreen' : 'fullscreen'} /></button>
    </>}>
      <div className="coding-toolbar-project">
        <h1 data-tauri-drag-region title={project.name}>{project.name}</h1>
        {project.rootPath && <span title={project.rootPath}>{project.rootPath}</span>}
      </div>
    </CodingToolbar>
    <div className="coding-mobile-tabs" role="group" aria-label="工作区视图">
      <button type="button" onClick={() => setSide('files')} aria-pressed={side === 'files'}><AppIcon name="code" size={16} />文件与代码</button>
      <button type="button" onClick={() => { setSide('agent'); setProjectTabActive(false) }} aria-pressed={side === 'agent'}><AppIcon name="chat" size={16} />Agent 对话</button>
    </div>
    </>}
    <div className="coding-studio-body">
      {!home && <>
      <aside className="coding-explorer">
        <div className="coding-explorer-bar">
          <div className="coding-explorer-tabs" role="tablist" aria-label="项目导航" onKeyDown={event => {
            if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return
            event.preventDefault()
            const next = event.key === 'Home' ? 'files' : event.key === 'End' ? 'sessions' : explorerTab === 'files' ? 'sessions' : 'files'
            setExplorerTab(next)
            event.currentTarget.querySelector<HTMLButtonElement>(`[data-section="${next}"]`)?.focus()
          }}>
            {(['files', 'sessions'] as const).map(tab => (
              <button key={tab} id={`${explorerId}-${tab}-tab`} data-section={tab} role="tab"
                aria-label={tab === 'files' ? '项目文件' : '编程会话'} aria-selected={explorerTab === tab}
                aria-controls={`${explorerId}-${tab}-panel`} tabIndex={explorerTab === tab ? 0 : -1} onClick={() => setExplorerTab(tab)}>
                <CodingIcon name={tab === 'files' ? 'folder' : 'chat'} />
                {tab === 'files' ? '文件' : '会话'}
              </button>
            ))}
          </div>
          {explorerTab === 'files' ? <>
            <Select className="coding-source-select" menuClassName="coding-select-menu" size="xs" variant="ghost"
              label="文件查看来源" value={source} onChange={value => setSource(value as 'origin' | 'copy')}
              options={[
                { value: 'origin', label: '项目目录' },
                { value: 'copy', label: '任务副本', disabled: !run || ['QUEUED', 'PREPARING'].includes(run.status) },
              ]} />
            <button type="button" onClick={() => setRevision(value => value + 1)} title="刷新文件" aria-label="刷新文件">
              <CodingIcon name="refresh" />
            </button>
          </> : (
            <button type="button" onClick={newTask} title="新建编程会话" aria-label="新建编程会话">
              <CodingIcon name="plus" />
            </button>
          )}
        </div>
        <div className="coding-sidebar-panel" role="tabpanel" id={`${explorerId}-files-panel`} aria-labelledby={`${explorerId}-files-tab`} hidden={explorerTab !== 'files'}>
          <div className="coding-tree scrollbar-slim">
            <FileTree key={project.id} projectId={project.id} runId={copyId} revision={fileRevision} active={filePath} onOpen={openFile} />
          </div>
        </div>
        <div className="coding-sidebar-panel" role="tabpanel" id={`${explorerId}-sessions-panel`} aria-labelledby={`${explorerId}-sessions-tab`} hidden={explorerTab !== 'sessions'}>
          <div className="coding-task-list scrollbar-slim">
            {!sessions.length && !standaloneRuns.length && <p className="coding-tree-note">暂无编程会话</p>}
            {sessions.map(item => {
              const latest = runs.find(r => r.id === item.lastRunId)
              return <button key={item.id} title={item.title} onClick={() => selectRun(item.lastRunId || '')}
                className={`coding-task ${session?.id === item.id || run?.sessionId === item.id ? 'is-active' : ''}`}>
                <span>{item.title}</span><small>{latest ? codingStatus(latest) : '继续会话'}</small>
              </button>
            })}
            {standaloneRuns.map(item => (
              <button key={item.id} title={item.prompt} onClick={() => selectRun(item.id)} className={`coding-task ${runId === item.id ? 'is-active' : ''}`}>
                <span>{item.prompt}</span><small>{codingStatus(item)}</small>
              </button>
            ))}
          </div>
        </div>
      </aside>
      <main className="coding-editor">
        <div className="coding-editor-tabs" role="group" aria-label="编辑器标签">
          <button ref={fileViewButton} className={!showProjectPicker && !showTerminal && view === 'code' ? 'is-active' : ''} onClick={() => selectEditorView('code')}>文件</button>
          <button className={!showProjectPicker && !showTerminal && view === 'diff' ? 'is-active' : ''} disabled={!run} onClick={() => selectEditorView('diff')}>变更{diff?.changes.length ? <> <span className="coding-change-badge">{diff.changes.length}</span></> : ''}</button>
          <div className="coding-file-tabs scrollbar-slim">
            {projectPicker && <CodingProjectTab id={projectTabId} active={showProjectPicker} onSelect={() => setProjectTabActive(true)} onClose={() => {
              setProjectTabActive(false)
              onCloseProjectPicker()
              fileViewButton.current?.focus()
            }} />}
            {tabs.map(path => <div key={path} className={!showProjectPicker && !showTerminal && view === 'code' && filePath === path ? 'coding-file-tab is-active' : 'coding-file-tab'}><button onClick={() => openFile(path)} title={path}>{path.split('/').pop()}</button><button className="coding-close-tab" onClick={() => closeFile(path)} aria-label={`关闭 ${path}`}><CodingIcon name="close" /></button></div>)}
          </div>
          <div className="coding-editor-terminal-host" ref={setTerminalTabsHost} hidden={!terminalInEditor} />
          <button className="coding-terminal-layout" aria-label="切换终端布局" aria-pressed={terminalInEditor} title={terminalInEditor ? '恢复底部终端' : '在主视图中显示终端标签'} onClick={toggleTerminalLayout}><AppIcon name={terminalInEditor ? 'terminal-bottom' : 'terminal-layout'} /></button>
        </div>
        {projectPicker && <CodingProjectTabPanel id={projectTabId} hidden={!showProjectPicker}>{projectPicker}</CodingProjectTabPanel>}
        <div className="coding-editor-document" hidden={showProjectPicker || showTerminal}>
        {view === 'code' ? <>
          {filePath && <div className="coding-editor-breadcrumb"><span>{project.name} / {filePath}</span><span>{source === 'copy' ? '任务副本' : '项目目录'} · 只读预览</span></div>}
          <div className="coding-editor-content scrollbar-slim">
            {fileLoading ? <div className="coding-center-note">正在读取代码…</div> : fileError ? <div className="coding-center-note" role="alert">{fileError}</div> : file?.binary ? <div className="coding-center-note">该文件为二进制文件，不提供文本预览。</div> : file ? <><div className="coding-code-view"><pre className="coding-line-numbers" aria-hidden="true">{lines.slice(0, 5000).map((_, i) => i + 1).join('\n')}</pre><pre className="coding-code-text"><code>{lines.slice(0, 5000).join('\n')}</code></pre></div>{(file.truncated || lines.length > 5000) && <div className="coding-preview-note">文件预览已截断。</div>}</> : <div className="coding-editor-welcome"><div className="coding-welcome-symbol"><AppIcon name="code" size={24} /></div><h2>{project.name}</h2><p>选择项目文件查看代码，或从以下任务开始。</p><div className="coding-quick-actions">{['梳理项目结构与启动方式', '检查潜在问题并给出修复建议', '为项目实现一个新功能'].map((prompt, i) => <button key={prompt} onClick={() => { if (run) onSelectRun('', { input: prompt }); else setInput(prompt); setSide('agent'); composer.current?.focus() }}><span><CodingIcon name={i === 0 ? 'search' : i === 1 ? 'review' : 'plus'} /></span>{prompt}<span><CodingIcon name="arrow" /></span></button>)}</div></div>}
          </div>
        </> : diffPanel}
        </div>
        <CodingTerminalPanel key={project.id} project={project} events={events} hasRun={!!runId} embedded={terminalInEditor} visible={showTerminal} open={terminalOpen} onOpenChange={setTerminalOpen} tabsHost={terminalTabsHost} onActivate={activateTerminal} onEmpty={leaveTerminal} />
      </main>
      </>}
      {home && view === 'diff' && <div className="home-code-diff">
        <button className="home-code-return" onClick={() => setView('code')}>← 返回编程会话</button>
        {error && <div role="alert" className="coding-inline-error">{error}</div>}
        {diffPanel}
      </div>}
      <section hidden={home && view === 'diff'} className="coding-agent" aria-label="Agent 对话">
        <div key={runId} className="coding-agent-scroll scrollbar-slim" ref={scroll} onScroll={() => { const el = scroll.current; if (el) setFollowing(el.scrollHeight - el.scrollTop - el.clientHeight < 80) }}>
          {!run ? <div className="coding-agent-empty">
            <h3>{runId ? (pollError ? '无法读取编程会话' : '正在读取编程会话…') : greeting}</h3>
            {!runId && <p id={memberHintId}>让 {member?.name || 'Agent'} 帮你读代码、修复问题或实现功能。</p>}
          </div> : <>
            {previousTurns.map(item => <details className="coding-history sl-disclosure" key={item.id}><summary><AppIcon name="chevron-right" size={14} className="sl-disclosure__chevron" /><span>{item.prompt}</span></summary><div className="coding-markdown"><Markdown remarkPlugins={[remarkGfm]}>{item.answer || item.error || codingStatus(item)}</Markdown></div><button onClick={() => selectRun(item.id)}>查看本轮完整过程 ↗</button></details>)}
            {historical && <div className="coding-notice">这是历史轮次。<button onClick={() => selectRun(session!.lastRunId!)}>回到会话最新轮次 ↗</button></div>}
            <div className="coding-user-message"><span>你</span><p>{run.prompt}</p></div>
            <div className="coding-agent-state">
              {working && <i className="coding-agent-pulse" />}
              <span>{pending ? '等待命令确认' : codingStatus(run)}</span>
              <small>第 {run.attempt} 次 · {run.round + 1} 轮</small>
              <Select menuClassName="coding-select-menu" size="xs" variant="ghost" align="end" label="过程展示" value={transcript} onChange={value => { const next = value as TranscriptView; setTranscript(next); localStorage.setItem('rukksh.coding.transcript', next) }} options={[{ value: 'normal', label: 'Normal · 摘要' }, { value: 'thinking', label: 'Thinking · 思考' }, { value: 'verbose', label: 'Verbose · 详细' }]} />
            </div>
            <CodingTimeline events={events.filter(event => !eventData(event).executionId)} working={working} attempt={run.attempt} directory={project.directory} view={transcript} />
            <CodingChildren runId={run.id} executions={children} events={events} directory={project.directory} parentWorking={working} view={transcript} error={childError} refresh={refreshChildren} />
            {budgetData && Number(budgetData.limit) > 0 && <p className="coding-budget-note">本次累计{budgetData.estimated !== false ? '估算' : '使用'} {Number(budgetData.totalTokens ?? budgetData.estimatedTokens).toLocaleString()} / {Number(budgetData.limit).toLocaleString()} Token</p>}
            {run.answer ? <div className="coding-markdown coding-agent-answer"><Markdown remarkPlugins={[remarkGfm]}>{run.answer}</Markdown></div> : text ? <div className="coding-agent-stream">{text}</div> : working ? <div className="coding-thinking"><span /><span /><span /><small>正在处理项目上下文</small></div> : null}
            {run.error && <div role="alert" className="coding-notice coding-notice--error">{run.error}</div>}
            <CodingReview events={events} attempt={run.attempt} hash={run.artifactHash} working={working} />
            {run.error?.includes('截断') && <a className="coding-preview-note" href="#/settings">调整模型的单次输出上限 ↗</a>}
            {canReview && <div className="coding-delivery"><strong>修改已准备好</strong><p>{VALIDATION[run.validationStatus]}。审阅差异后，可以应用到项目目录。</p><Button size="sm" variant="primary" disabled={busy} onClick={openAccept}>查看变更并应用 →</Button></div>}
          </>}
        </div>
        <div className="coding-composer-area">
          {!member && <div role="alert" className="coding-inline-error">成员已移除或名册加载失败，无法以此身份发起新任务。</div>}
          {(error || pollError) && <div role="alert" className="coding-inline-error">{error || pollError}</div>}
          {permissionError && <div role="alert" className="coding-inline-error">权限配置读取失败：{permissionError}<Button size="sm" variant="quiet" onClick={() => setPermissionRevision(value => value + 1)}>重试</Button></div>}
          {sessionError && <div role="alert" className="coding-inline-error">会话历史加载失败：{sessionError}</div>}
          {loadError && <div role="alert" className="coding-inline-error">{loadError}{onReload && <Button size="sm" variant="quiet" disabled={busy} onClick={() => void action(onReload)}>重新加载项目配置</Button>}</div>}
          {!project.enabled && <div className="coding-inline-error">项目工作空间不可用，请先检查工作空间连接与启用状态。</div>}
          {managed ? <div className="coding-delivery">
            <div className="coding-managed-heading">
              <strong>项目委托 · {run && VALIDATION[run.validationStatus]}</strong>
              {taskActions}
            </div>
            <p>由项目看板管理开发、验收和应用权限。</p>
            {run && run.mode !== 'PLAN' && <Button size="sm" onClick={() => { selectEditorView('diff'); setSide('files') }}>查看代码差异</Button>}
            <a href={workProjectsHref(globalProject)}>返回项目看板 →</a>
          </div> : <>
          {pending && pending.requestId !== answered && <section className="coding-command" aria-label="命令确认" aria-live="polite">
            <strong>允许运行这条命令吗？</strong>
            <p>将使用 {project.workspaceName} 的权限，在 {project.name} 的任务副本中运行。</p>
            <pre className="scrollbar-slim" dir="ltr">{pending.command}</pre>
            <div>
              <Button size="sm" disabled={busy} onClick={() => decide(false)}>拒绝</Button>
              <Button size="sm" variant="primary" disabled={busy} onClick={() => decide(true)}>允许一次</Button>
            </div>
          </section>}
          {run && ['INTERRUPTED', 'FAILED', 'CANCELLED'].includes(run.status) && <label className="coding-acknowledge"><input type="checkbox" checked={acknowledge} onChange={e => setAcknowledge(e.target.checked)} />已核查中断后的文件与进程；允许在存在未知操作时继续。</label>}
          <div className="coding-composer">
            <textarea rows={2} className="scrollbar-slim" ref={composer} aria-label="编程任务或补充指令" value={input} onChange={e => setInput(e.target.value)} onKeyDown={e => { if (!e.nativeEvent.isComposing && (e.ctrlKey || e.metaKey) && e.key === 'Enter' && !disabledSend) { e.preventDefault(); send() } }} maxLength={20000} placeholder={working ? '补充约束或调整方向…' : run ? finished ? '在当前会话继续提问或提出下一步目标…' : '说明下一步，或直接继续任务…' : '描述你想完成的任务…'} />
            <div className="coding-composer-controls">
              <div className="coding-composer-context">
                {taskActions}
                <div className="coding-model-select" title={modelTitle}>
                  <Select size="xs" variant="ghost" searchable label="编程模型"
                    value={selectedModel} placeholder={selectedModel} disabled={!!run && !finished}
                    onChange={setModel} menuMinWidth={240} options={[
                      { value: '', label: agentModel || '跟随 Agent', description: '使用 Agent 的默认模型' },
                      ...models.map(item => ({ value: item.id, label: item.name, icon: <ModelBrandIcon model={item.model} /> })),
                    ]} />
                </div>
              </div>
              <div className="coding-composer-actions">
                <button type="button" className="coding-composer-icon" title="运行设置" aria-label="运行设置" aria-haspopup="dialog" aria-expanded={settings} onClick={() => setSettings(true)}><CodingIcon name="settings" /></button>
                {working && <button type="button" className="coding-composer-icon" aria-label="停止" title="停止" disabled={busy || run?.status === 'CANCELLING'} onClick={() => void action(async () => { if (run) update(await cancelCodingRun(run.id)) })}><AppIcon name="stop" /></button>}
                <Button size="sm" variant="primary" className="coding-send" aria-label={sendLabel}
                  title={`${sendLabel}（⌘ / Ctrl + Enter）`} disabled={disabledSend} onClick={send}>
                  <CodingIcon name="send" />
                </Button>
              </div>
            </div>
          </div>
          {settings && <CodingRunSettings minutes={caps.maxRunMinutes} command={project.validationCommand}
            autoReview={autoReview} disabled={working || historical || busy || permissionLoading || !!permissionError}
            onReviewChange={enabled => {
              edit({ reviewChoice: { enabled, attempt: run?.attempt ?? 0 } })
              localStorage.setItem('rukksh.coding.autoReview', String(enabled))
            }} onClose={() => setSettings(false)} />}
          </>}
        </div>
      </section>
    </div>
    <footer className="coding-statusbar">
      {!home ? <CodingGitStatus projectId={project.id} enabled={project.enabled && caps.enabled} revision={revision} /> :
        <button type="button" disabled={!run} onClick={() => { setSide('files'); setView(view === 'diff' ? 'code' : 'diff') }}>
          {view === 'diff' ? '返回编程会话' : '查看代码差异'}
        </button>}
      <CodingContextStatus key={runId} runId={runId} working={working}
        model={models.find(item => item.id === (selectedModel || member?.modelId))}
        revision={run?.updatedAt} eventId={budget?.id} />
    </footer>
    {reviewedDiff && run?.status === 'REVIEWABLE' && <div className="coding-confirm-backdrop" onClick={e => { if (e.target === e.currentTarget && !busy) setReviewedDiff(null) }}><section ref={confirmElement} tabIndex={-1} role="dialog" aria-modal="true" aria-labelledby="coding-accept-title" className="coding-confirm scrollbar-slim"><h2 id="coding-accept-title">应用已审阅的修改</h2><p>将 {reviewedDiff.changes.length} 个文件的变更应用到 <strong>{project.name}</strong>。</p><code>{project.workspaceName} / {project.directory}</code><p>{VALIDATION[run.validationStatus]}。应用前会再次检查项目文件与产物版本；有冲突时拒绝覆盖。</p><div><Button disabled={busy} onClick={() => setReviewedDiff(null)}>继续审阅</Button><Button variant="primary" disabled={busy || !reviewedDiff.changes.length} onClick={() => void action(async () => { update(await acceptCodingChanges(run.id, reviewedDiff.artifactHash)); setReviewedDiff(null); setRevision(value => value + 1) })}>{busy ? '正在应用…' : '确认应用变更'}</Button></div></section></div>}
  </div>
}
