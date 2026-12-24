import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { getSettings, listMaPeers, type ModelView } from '../api/client'
import { sortAgentPeers, CORE_AGENT_ID } from '../api/agentRuntime'
import { listProjectWorkspaceBindings } from '../api/groups'
import { Select } from '../components/Select'
import { AppIcon } from '../components/AppIcon'
import { codingRequestKey, codingCapabilities, memberCodingRuns, type CodingAgent, codingError, codingProjects, codingRuns, codingSessions, codingWorkspaces, removeRecentCodingProject, type CodingCapabilities, type CodingProject, type CodingRun, type CodingSession, type CodingWorkspace } from '../api/coding'
import { PortalAppearanceContext } from '../components/portalAppearance'
import { useDashboardRoute } from './dashboard/dashboardContext'
import CodingProjectPicker from './coding/CodingProjectPicker'
import { CodingProjectTabPanel, type ProjectPickerContent } from './coding/CodingProjectTab'
import CodingStudio from './coding/CodingStudio'
import { codingHref } from './coding/navigation'
import { readCodingProject, rememberCodingProject, resolveCodingProject } from './coding/projectSession'
import './coding.css'
import './coding/studio.css'

export default function Coding() {
  const route = useDashboardRoute()
  return <CodingSurface {...route} />
}

type Home = { paused: boolean; agentId: string; chatSessionId?: string; projectId?: string; close: () => void }
type SurfaceProps = { params: URLSearchParams; navigate: (href: string) => void; isCurrent?: () => boolean; home?: Home }

export function CodingSurface({ params, navigate, isCurrent, home }: SurfaceProps) {
  const [members, setMembers] = useState<CodingAgent[]>([])
  const [bound, setBound] = useState('')
  const boundProject = home?.projectId
  const homeAgent = home?.agentId
  const [localKey] = useState(codingRequestKey)
  const chatSessionId = home?.chatSessionId || params.get('chat') || undefined
  const requestedAgent = homeAgent || params.get('agent') || CORE_AGENT_ID
  const [picker, setPicker] = useState<'closed' | 'loading' | 'ready' | { error: string }>('closed')
  const pickerError = typeof picker === 'object' ? picker.error : ''
  const closeProjectPicker = useCallback(() => setPicker('closed'), [])
  const [projects, setProjects] = useState<CodingProject[]>([])
  const [projectsLoaded, setProjectsLoaded] = useState(false)
  const [workspaces, setWorkspaces] = useState<CodingWorkspace[]>([])
  const [runs, setRuns] = useState<CodingRun[]>([])
  const [sessions, setSessions] = useState<CodingSession[]>([])
  const [models, setModels] = useState<ModelView[]>([])
  const [caps, setCaps] = useState<CodingCapabilities | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [draft, setDraft] = useState<{ projectId: string; input: string } | null>(null)
  const pending = useRef<AbortController | null>(null)
  const load = useCallback(() => {
    pending.current?.abort()
    const request = new AbortController()
    pending.current = request
    return Promise.allSettled([codingProjects(), codingWorkspaces(),
      homeAgent ? memberCodingRuns(homeAgent) : codingRuns(), getSettings(), codingCapabilities(),
      homeAgent ? Promise.resolve([]) : codingSessions(), listMaPeers(request.signal), boundProject ? listProjectWorkspaceBindings(request.signal) : Promise.resolve([])] as const).then(result => {
      if (request.signal.aborted) return
      const [, , , , , , roster, bindings] = result
      if (roster.status === 'fulfilled' && Array.isArray(roster.value)) setMembers(sortAgentPeers(roster.value))
      if (bindings.status === 'fulfilled') {
        setBound(bindings.value.find(item => item.projectId === boundProject && item.enabled)?.repositoryId || '')
      }
      const [p, w, r, settings, capabilities, conversations] = result
      setProjectsLoaded(p.status === 'fulfilled')
      if (p.status === 'fulfilled') setProjects(p.value)
      if (w.status === 'fulfilled') setWorkspaces(w.value)
      if (r.status === 'fulfilled') setRuns(r.value)
      if (conversations.status === 'fulfilled') setSessions([...conversations.value].sort((a, b) => b.updatedAt - a.updatedAt))
      if (settings.status === 'fulfilled') setModels(settings.value.models)
      if (capabilities.status === 'fulfilled') setCaps(capabilities.value)
      const names = ['项目', '工作空间', '任务', '模型设置', '模块状态', '会话', '成员', '项目绑定']
      setError(result.flatMap((item, i) => item.status === 'rejected' ? [`${names[i]}加载失败：${codingError(item.reason)}`] : []).join('；'))
      setLoading(false)
    })
  }, [homeAgent, boundProject])
  useEffect(() => {
    void load()
    return () => pending.current?.abort()
  }, [load])
  const reload = () => {
    setError('')
    return load()
  }
  // 工作空间设置可能已在另一个标签页修改。切换时只刷新目录相关信息，保留正在进行的编程会话。
  useEffect(() => {
    if (picker !== 'loading') return
    let current = true
    void Promise.all([codingProjects(), codingWorkspaces()]).then(([nextProjects, nextWorkspaces]) => {
      if (!current) return
      setProjects(nextProjects)
      setWorkspaces(nextWorkspaces)
      setPicker('ready')
    }).catch(reason => {
      if (current) setPicker({ error: `刷新项目和工作空间失败：${codingError(reason)}` })
    })
    return () => { current = false }
  }, [picker])
  const runId = params.get('run') || ''
  const requestedGlobalProject = params.get('globalProject') || ''
  const selectingProject = params.has('start')
  const workspaceId = params.get('workspace') || ''
  const directory = params.get('directory') || '.'
  const explicitProject = params.has('project') || params.has('run')
  const projectId = useMemo(() => boundProject ? bound : resolveCodingProject(params, runs, homeAgent ? '' : readCodingProject()),
    [params, runs, bound, boundProject, homeAgent])
  const project = projects.find(item => item.id === projectId && (explicitProject || item.enabled))
  const pickerScope = JSON.stringify([project?.id, selectingProject, workspaceId, directory])
  const [previousScope, setPreviousScope] = useState(pickerScope)
  if (previousScope !== pickerScope) {
    setPreviousScope(pickerScope)
    setPicker('closed')
  }
  useEffect(() => {
    if (!homeAgent && !loading && project?.enabled && !project.recentHidden && caps) rememberCodingProject(project.id)
  }, [loading, project, caps, homeAgent])
  useEffect(() => {
    if (loading || !projectsLoaded) return
    const remembered = readCodingProject()
    if (remembered && !projects.some(item => item.id === remembered && item.enabled)) rememberCodingProject('')
  }, [loading, projectsLoaded, projects])
  const open = (item: CodingProject) => {
    if (isCurrent && !isCurrent()) return
    setPicker('closed')
    setProjects(previous => [item, ...previous.filter(p => p.id !== item.id)])
    if (item.id === project?.id) return
    setDraft(null)
    navigate(codingHref({ projectId: item.id, agentId: requestedAgent }))
  }
  const removeRecent = async (item: CodingProject) => {
    await removeRecentCodingProject(item.id)
    if (readCodingProject() === item.id) rememberCodingProject('')
    setProjects(previous => previous.map(project => project.id === item.id ? { ...project, recentHidden: true } : project))
  }
  const changed = useCallback((run: CodingRun) => {
    setRuns(previous => {
      const existing = previous.find(item => item.id === run.id)
      if (existing && existing.updatedAt > run.updatedAt) return previous
      const next = existing ? previous.map(item => item.id === run.id ? run : item) : [run, ...previous]
      return next.sort((a, b) => b.updatedAt - a.updatedAt)
    })
    if (run.sessionId) setSessions(previous => {
      const existing = previous.find(item => item.id === run.sessionId)
      if (existing && existing.updatedAt > run.updatedAt) return previous
      const next = { id: run.sessionId!, repositoryId: run.repositoryId, title: existing?.title || run.prompt, lastRunId: run.id, createdAt: existing?.createdAt ?? run.createdAt, updatedAt: run.updatedAt }
      // 先原位合并，再按真实更新时间降序；相同时间保持既有顺序。
      const items = existing ? previous.map(item => item.id === next.id ? next : item) : [next, ...previous]
      return items.sort((a, b) => b.updatedAt - a.updatedAt)
    })
  }, [])
  const roster = caps?.agent && !members.some(item => item.id === caps.agent?.id) ? [caps.agent, ...members] : members
  const heads = useMemo(() => {
    if (!homeAgent) return []
    const seen = new Set<string>()
    return runs.filter(item => {
      if (boundProject && item.repositoryId !== bound) return false
      const key = item.sessionId || item.id
      if (seen.has(key)) return false
      seen.add(key)
      return true
    })
  }, [runs, homeAgent, boundProject, bound])
  const projectError = !loading && !project && explicitProject ? '找不到编程项目，请选择要打开的项目或工作空间目录。' : ''
  const renderProjectPicker: ProjectPickerContent = menuHost => <CodingProjectPicker
    key={JSON.stringify([workspaceId, directory])}
    projects={projects.filter(item => !item.recentHidden)}
    workspaces={workspaces}
    runs={runs}
    activeProjectId={project?.id}
    initialWorkspace={workspaceId}
    initialDirectory={directory}
    loading={loading || picker === 'loading'}
    menuHost={menuHost}
    enabled={caps?.enabled === true && !pickerError}
    error={pickerError || error || projectError}
    onOpen={open}
    onRemoveRecent={removeRecent}
    onReload={pickerError ? async () => setPicker('loading') : reload}
  />
  return (
    <PortalAppearanceContext.Provider value="coding-popover rukksh-surface">
      <div data-page="coding" className="coding-page rukksh-surface">
        {home && <header className="home-code-header">
          <button type="button" className="sl-chat__icon" aria-label="返回普通对话" title="返回普通对话" onClick={home.close}><AppIcon name="arrow-left" /></button>
          <strong>{roster.find(item => item.id === homeAgent)?.name || 'Agent'} · 编程</strong>
          {project && <button className="home-code-project" onClick={() => navigate('#/coding?start=1')} disabled={!!boundProject} title={project.rootPath || project.directory}>
            <AppIcon name="folder" size={15} /> <span>{project.name}</span>
          </button>}
          {heads.length > 0 && <Select size="sm" variant="ghost" searchable label="切换编程会话" align="end"
            value={runId} placeholder="编程历史" menuMinWidth={260}
            options={heads.map(item => ({ value: item.id, label: item.prompt,
              description: projects.find(p => p.id === item.repositoryId)?.name }))}
            onChange={id => navigate(codingHref({ projectId: heads.find(item => item.id === id)?.repositoryId, runId: id, agentId: requestedAgent }))} />}
        </header>}
        {project && caps ? <CodingStudio
          home={!!home}
          draftKey={JSON.stringify(runId ? [project.id, runId] : [project.id, localKey, homeAgent, chatSessionId])}
          paused={!!home?.paused}
          chatSessionId={chatSessionId}
          members={roster}
          requestedAgent={requestedAgent}
          onChooseAgent={agentId => navigate(codingHref({ projectId: project.id, agentId, globalProjectId: requestedGlobalProject }))}
          key={project.id}
          project={project}
          requestedGlobalProject={requestedGlobalProject}
          models={models}
          caps={caps}
          runs={runs.filter(r => r.repositoryId === project.id)}
          sessions={sessions.filter(s => s.repositoryId === project.id)}
          runId={runId}
          onRunChanged={changed}
          initialDraft={draft?.projectId === project.id ? draft : undefined}
          loadError={error}
          onReload={reload}
          onChooseProject={() => { if (picker === 'closed') setPicker('loading') }}
          onCloseProjectPicker={closeProjectPicker}
          projectPicker={picker !== 'closed' ? renderProjectPicker : undefined}
          onSelectRun={(id, seed, agentId) => {
            if (isCurrent && !isCurrent()) return
            setDraft(seed ? { ...seed, projectId: project.id } : null)
            navigate(codingHref({ projectId: project.id, runId: id, agentId: agentId || requestedAgent, globalProjectId: requestedGlobalProject }))
          }}
        /> : boundProject ? (
          <div className="coding-center-note">{loading ? '正在读取项目目录…' : error || '请先在项目详情中绑定可用的工作目录。'}
            {!loading && <a className="home-code-project-link" href={`#/todos/projects?project=${encodeURIComponent(boundProject)}`}>项目详情</a>}
          </div>
        ) : (
          <main className="coding-studio" key={JSON.stringify([selectingProject, workspaceId, directory])}>
            <CodingProjectTabPanel>{renderProjectPicker}</CodingProjectTabPanel>
          </main>
        )}
      </div>
    </PortalAppearanceContext.Provider>
  )
}
