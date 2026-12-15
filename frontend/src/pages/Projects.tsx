import ProjectWork from './todo/ProjectWork'
import { useEffect, useLayoutEffect, useRef, useState, type RefObject } from 'react'
import { createPortal } from 'react-dom'
import { listProjects, createProject, updateProject, deleteProject, type Project } from '../api/client'
import {
  bindProjectWorkspace,
  listProjectWorkspaceBindings,
  listProjectWorkspaces,
  type ProjectWorkspaceBinding,
} from '../api/groups'
import { getTodoProjects, type TodoProjectSummary } from '../api/todo'
import { AppIcon, type AppIconName } from '../components/AppIcon'
import ConfirmDialog from '../components/ConfirmDialog'
import Toast from '../components/Toast'
import { PortalAppearanceContext } from '../components/portalAppearance'
import { Select } from '../components/Select'
import { codingHref, codingPickerHref } from './coding/navigation'
import ProjectEditor from './todo/ProjectEditor'
import { duration, todoError } from './todo/format'
import { PROJECT_STATUSES, projectKind, projectStatus, type PersonalProjectInput } from './todo/projectModel'
import { useTodoResource } from './todo/useTodoResource'
import { useDashboardRoute } from './dashboard/dashboardContext'
import { workProjectsHref, workTasksHref } from './todo/workRoutes'
import './todo/todo.css'
import './todo/projects.css'

type ProjectEntry = Pick<Project, 'id' | 'name' | 'status'> & { info: Project | null }

function ProjectStatus({ status }: { status: string }) {
  return <span className="work-projects__status" data-status={status}><i aria-hidden="true" />{projectStatus(status)}</span>
}

function ProjectLink({ href, icon, label, detail }: { href: string; icon: AppIconName; label: string; detail: string }) {
  return (
    <a href={href} className="work-projects__link">
      <span className="work-projects__glyph"><AppIcon name={icon} size={18} /></span>
      <span><strong>{label}</strong><small>{detail}</small></span>
      <AppIcon name="arrow-right" />
    </a>
  )
}

function ProjectProblem({ label, error, retry }: { label: string; error: string; retry: () => void }) {
  return (
    <div className="work-projects__problem" role="alert">
      <AppIcon name="alert" />
      <span><strong>{label}</strong><small>{error}</small></span>
      <button type="button" className="work-projects__button" onClick={retry}>重试</button>
    </div>
  )
}

export default function Projects() {
  const { params, navigate, isCurrent } = useDashboardRoute()
  const projectId = params.get('project') || ''
  const [catalogRevision, setCatalogRevision] = useState(0)
  const [summaryRevision, setSummaryRevision] = useState(0)
  const [workspaceRevision, setWorkspaceRevision] = useState(0)
  const catalog = useTodoResource('project-catalog', catalogRevision, listProjects)
  const summaries = useTodoResource('project-summaries', summaryRevision, getTodoProjects)
  const [search, setSearch] = useState('')
  const [status, setStatus] = useState('')
  const [kind, setKind] = useState('')
  const [editor, setEditor] = useState<{ project?: Project } | null>(null)
  const [workspaceEditor, setWorkspaceEditor] = useState<Project | null>(null)
  const [deleting, setDeleting] = useState<Project | null>(null)
  const [deleteError, setDeleteError] = useState('')
  const [deleted, setDeleted] = useState<Set<string>>(() => new Set())
  const [notice, setNotice] = useState<string | null>(null)
  const [saving, setSaving] = useState(false)
  const savingRef = useRef(false)
  const headingRef = useRef<HTMLHeadingElement>(null)
  const rootRef = useRef<HTMLDivElement>(null)
  const current = (catalog.data ?? []).filter(project => !deleted.has(project.id))
  const projectEntries: ProjectEntry[] = current.map(info => ({ id: info.id, name: info.name, status: info.status, info }))
  const ids = new Set(projectEntries.map(project => project.id))
  const historical = (summaries.data ?? []).filter(project => project.status === 'deleted' && !ids.has(project.id))
  const history = historical.map(project => ({ ...project, info: null }))
  const projects = status === 'deleted' ? history : projectEntries
  const selected = projectEntries.find(project => project.id === projectId) ?? history.find(project => project.id === projectId)
  const summary = summaries.data?.find(project => project.id === projectId)
  const workspaces = useTodoResource(selected?.info ? 'project-workspaces' : null, workspaceRevision, listProjectWorkspaceBindings)
  const workspace = workspaces.data?.find(binding => binding.projectId === projectId)
  const retryCatalog = () => setCatalogRevision(value => value + 1)
  const retrySummaries = () => setSummaryRevision(value => value + 1)
  const retryWorkspaces = () => setWorkspaceRevision(value => value + 1)

  useLayoutEffect(() => {
    rootRef.current?.closest('.sl-page__main')?.scrollTo({ top: 0 })
  }, [projectId])

  const selectedId = selected?.id
  useLayoutEffect(() => {
    if (selectedId && document.activeElement === document.body) {
      headingRef.current?.focus({ preventScroll: true })
    }
  }, [selectedId])

  async function saveProject(input: PersonalProjectInput) {
    if (savingRef.current) return
    savingRef.current = true
    setSaving(true)
    try {
      const editing = editor?.project
      const saved = editing ? await updateProject(editing.id, input) : await createProject(input)
      setEditor(null)
      retryCatalog()
      retrySummaries()
      if (!editing && isCurrent()) {
        setSearch('')
        setStatus('')
        setKind('')
        navigate(workProjectsHref(saved.id))
      }
    } finally {
      savingRef.current = false
      setSaving(false)
    }
  }

  async function removeProject(project: Project) {
    if (savingRef.current) return
    savingRef.current = true
    setSaving(true)
    setDeleteError('')
    try {
      const { changed } = await deleteProject(project.id)
      // Keep a successful removal visible even if the subsequent catalog refresh fails.
      setDeleted(previous => new Set(previous).add(project.id))
      setDeleting(null)
      retryCatalog()
      retrySummaries()
      retryWorkspaces()
      setNotice(changed ? `已删除项目「${project.name}」` : '项目已不存在，已刷新列表。')
      navigate(workProjectsHref())
    } catch (error) {
      setDeleteError(todoError(error))
    } finally {
      savingRef.current = false
      setSaving(false)
    }
  }

  const kinds = [...new Set(current.map(project => project.kind))]
  const statuses = [...new Set([...PROJECT_STATUSES.map(option => option.value), ...projects.map(project => project.status)])]
  const query = search.trim().toLocaleLowerCase()
  const filtered = projects.filter(project =>
    (!status || project.status === status) && (!kind || project.info?.kind === kind)
      && `${project.name} ${project.info?.note ?? ''}`.toLocaleLowerCase().includes(query),
  )
  const hasFilters = !!(query || status || kind)
  const unassigned = summaries.data?.find(project => project.id === 'unassigned')

  return (
    <div className="work-projects" ref={rootRef}>
      {catalog.error && <ProjectProblem label="无法读取项目" error={catalog.error} retry={retryCatalog} />}
      {projectId ? (
        <>
          <a className="work-projects__back" href={workProjectsHref()}><AppIcon name="chevron-left" />所有项目</a>
          {selected ? (
            <ProjectDetail
              project={selected}
              summary={summary}
              summaryState={summaries}
              workspace={workspace}
              workspaceState={workspaces}
              headingRef={headingRef}
              retrySummaries={retrySummaries}
              retryWorkspaces={retryWorkspaces}
              saving={saving}
              onEdit={project => setEditor({ project })}
              onDelete={project => { setDeleteError(''); setDeleting(project) }}
              onBindWorkspace={project => setWorkspaceEditor(project)}
            />
          ) : catalog.loading || summaries.loading ? (
            <p className="work-projects__loading" role="status">正在读取项目…</p>
          ) : catalog.data && !catalog.error && !summaries.error ? (
            <p className="work-projects__empty">找不到这个项目。</p>
          ) : summaries.error && (
            <ProjectProblem label="无法读取项目待办汇总" error={summaries.error} retry={retrySummaries} />
          )}
        </>
      ) : (
        <>
          <header className="work-projects__heading">
            <h2>所有项目</h2>
            <button type="button" className="work-projects__button work-projects__button--primary" disabled={saving} onClick={() => setEditor({})}>
              <AppIcon name="plus" />新建项目
            </button>
          </header>
          <section className="work-projects__directory" aria-labelledby="work-projects-directory-title">
            <header className="work-projects__directory-header">
              <div className="work-projects__filters">
                <label className="work-projects__search">
                  <AppIcon name="search" />
                  <span className="sr-only">搜索项目</span>
                  <input type="search" value={search} onChange={event => setSearch(event.target.value)} placeholder="搜索项目名称或说明" />
                  {search && (
                    <button
                      type="button"
                      className="work-projects__search-clear"
                      aria-label="清空搜索"
                      onClick={() => setSearch('')}
                    >
                      <AppIcon name="close" size={13} />
                    </button>
                  )}
                </label>
                <Select
                  label="项目状态"
                  size="sm"
                  className="work-projects__select-wrap"
                  value={status}
                  onChange={value => {
                    setStatus(value)
                    if (value === 'deleted') setKind('')
                  }}
                  options={[
                    { value: '', label: '现有项目' },
                    ...statuses.map(value => ({ value, label: projectStatus(value) })),
                  ]}
                />
                <Select
                  label="项目分类"
                  size="sm"
                  className="work-projects__select-wrap"
                  value={kind}
                  disabled={status === 'deleted'}
                  onChange={setKind}
                  options={[
                    { value: '', label: '全部分类' },
                    ...kinds.map(value => ({ value, label: projectKind(value) })),
                  ]}
                />
              </div>
              <h3 id="work-projects-directory-title">
                {catalog.data ? `${hasFilters ? `显示 ${filtered.length} / ` : ''}${projects.length} 个项目` : '项目列表'}
              </h3>
            </header>
            {filtered.length > 0 ? (
              <ul className="work-projects__list" role="list">
                {filtered.map(project => (
                  <li key={project.id}>
                    <a className="work-projects__row" href={workProjectsHref(project.id)}>
                      <span className="work-projects__glyph"><AppIcon name="folder" size={18} /></span>
                      <span className="work-projects__name"><strong>{project.name}</strong>{project.info?.note && <small>{project.info.note}</small>}</span>
                      {project.info && <span className="work-projects__kind">{projectKind(project.info.kind)}</span>}
                      <ProjectStatus status={project.status} />
                      <AppIcon name="chevron-right" />
                    </a>
                  </li>
                ))}
              </ul>
            ) : catalog.loading || summaries.loading ? (
              <p className="work-projects__loading" role="status">正在读取项目…</p>
            ) : catalog.data && (
              <div className="work-projects__empty">
                <AppIcon name={hasFilters ? 'search' : 'folder'} size={24} />
                <p>{hasFilters ? '没有符合条件的项目。' : '还没有项目。'}</p>
                {hasFilters && <button className="work-projects__button" type="button" onClick={() => { setSearch(''); setStatus(''); setKind('') }}>清除筛选</button>}
              </div>
            )}
          </section>
          {summaries.error && <ProjectProblem label="无法读取项目待办汇总" error={summaries.error} retry={retrySummaries} />}
          {unassigned && (unassigned.openCount + unassigned.completedCount + unassigned.droppedCount > 0) && (
            <a className="work-projects__unassigned" href={workTasksHref('unassigned')}>
              <AppIcon name="todo" /><span>未关联项目的待办</span><AppIcon name="arrow-right" />
            </a>
          )}
        </>
      )}
      <PortalAppearanceContext.Provider value="rukksh-surface work-surface todo-portal">
        <Toast message={notice} onClose={() => setNotice(null)} />
        {deleting && deleting.id === projectId && (
          <ConfirmDialog
            title="删除项目？"
            description={`将永久删除「${deleting.name}」及其项目知识文档和全部版本，同时结束自主推进。此操作无法撤销。`}
            note={<>关联会话和工作目录将解绑。聊天记录、个人待办、投入记录和目录中的文件都会保留。
              {deleteError && <span className="work-projects__delete-error" role="alert">{deleteError}</span>}
            </>}
            confirmLabel={deleteError ? '重试删除' : '确认删除'}
            busyLabel="正在删除…"
            busy={saving}
            onCancel={() => setDeleting(null)}
            onConfirm={() => void removeProject(deleting)}
          />
        )}
        {editor && <ProjectEditor key={editor.project?.id ?? 'new'} project={editor.project} busy={saving} onClose={() => setEditor(null)} onSave={saveProject} />}
        {workspaceEditor && (
          <WorkspaceBindDialog
            project={workspaceEditor}
            current={workspace}
            onClose={() => setWorkspaceEditor(null)}
            onBound={() => {
              setWorkspaceEditor(null)
              retryWorkspaces()
            }}
          />
        )}
      </PortalAppearanceContext.Provider>
    </div>
  )
}

type ResourceState = { loading: boolean; error: string | null }

function ProjectDetail({ project, summary, summaryState, workspace, workspaceState, headingRef, retrySummaries, retryWorkspaces, saving, onEdit, onDelete, onBindWorkspace }: {
  project: ProjectEntry
  summary?: TodoProjectSummary
  summaryState: ResourceState
  workspace?: ProjectWorkspaceBinding
  workspaceState: ResourceState
  headingRef: RefObject<HTMLHeadingElement | null>
  retrySummaries: () => void
  retryWorkspaces: () => void
  saving: boolean
  onEdit: (project: Project) => void
  onDelete: (project: Project) => void
  onBindWorkspace: (project: Project) => void
}) {
  const { id, info } = project
  const groupChat = `#/?groupProject=${encodeURIComponent(id)}`
  const coding = workspace?.enabled
    ? codingHref({ projectId: workspace.repositoryId, globalProjectId: id })
    : codingPickerHref
  const codingLabel = workspace?.enabled ? 'IDE' : workspace ? '调整工作目录' : '绑定工作目录'
  const directory = workspace?.enabled ? `${workspace.workspaceName} / ${workspace.directory ?? '.'}`
    : workspace ? '当前目录不可用，点击重新核对工作空间绑定' : '尚未绑定工作空间，点击为 IDE 与群聊绑定目录'
  const date = (value: number) => new Date(value).toLocaleDateString('zh-CN')

  return (
    <>
      <header className="work-projects__heading work-projects__heading--detail">
        <div className="work-projects__identity">
          <span className="work-projects__glyph"><AppIcon name="folder" size={24} /></span>
          <div>
            <h2 ref={headingRef} tabIndex={-1}>{project.name}</h2>
            <div className="work-projects__meta"><ProjectStatus status={project.status} />{info && <span>{projectKind(info.kind)}</span>}</div>
          </div>
        </div>
        {info && (
          <div className="flex flex-wrap items-center gap-2">
            <button type="button" className="work-projects__button" disabled={saving} onClick={() => onBindWorkspace(info)}>
              <AppIcon name="workspace" />{workspace?.enabled ? '更换目录' : '绑定工作目录'}
            </button>
            <button type="button" className="work-projects__button" disabled={saving} onClick={() => onEdit(info)}>
              <AppIcon name="edit" />编辑项目
            </button>
            <button type="button" className="work-projects__button work-projects__button--danger" disabled={saving} onClick={() => onDelete(info)}>
              <AppIcon name="trash" />删除项目
            </button>
          </div>
        )}
      </header>
      {info?.note && <p className="work-projects__description">{info.note}</p>}
      {!info && <p className="work-projects__description">项目已删除，仍可查看关联的待办和投入记录。</p>}
      {info && <ProjectWork key={id} projectId={id} workspace={workspace} enabled={info.status === "active"} />}
      <div className="work-projects__detail-grid">
        <section className="work-projects__panel" aria-labelledby="work-projects-links-title">
          <h3 id="work-projects-links-title">工作入口</h3>
          <div className="work-projects__links">
            {info && <ProjectLink href={groupChat} icon="table" label="群聊" detail="多智能体共享该项目记忆协同讨论" />}
            {info && (workspaceState.error ? (
              <ProjectProblem label="无法读取 IDE 工作目录" error={workspaceState.error} retry={retryWorkspaces} />
            ) : workspaceState.loading && !workspace ? (
              <p className="work-projects__loading" role="status">正在读取 IDE 工作目录…</p>
            ) : workspace?.enabled ? (
              <ProjectLink href={coding} icon="code" label={codingLabel} detail={directory} />
            ) : (
              <button
                type="button"
                className="work-projects__link w-full cursor-pointer text-left"
                onClick={() => onBindWorkspace(info)}
              >
                <span className="work-projects__glyph"><AppIcon name="code" size={18} /></span>
                <span><strong>{codingLabel}</strong><small>{directory}</small></span>
                <AppIcon name="chevron-right" />
              </button>
            ))}
            <ProjectLink href={workTasksHref(id)} icon="todo" label="项目待办" detail={summary ? `${summary.openCount} 件待处理` : '查看关联的个人待办'} />
          </div>
        </section>
        <section className="work-projects__panel" aria-labelledby="work-projects-summary-title">
          <h3 id="work-projects-summary-title">个人投入</h3>
          {summaryState.error && <ProjectProblem label="无法读取待办汇总" error={summaryState.error} retry={retrySummaries} />}
          {summary && <dl className="work-projects__stats">
            <div><dt>累计投入</dt><dd>{duration(summary.spentMillis)}</dd></div>
            <div><dt>进行中</dt><dd>{summary.doingCount}</dd></div>
            <div><dt>已完成</dt><dd>{summary.completedCount}</dd></div>
            <div><dt>已放下</dt><dd>{summary.droppedCount}</dd></div>
          </dl>}
          {!summary && !summaryState.error && <p className="work-projects__loading" role="status">{summaryState.loading ? '正在读取投入记录…' : '暂无个人投入记录。'}</p>}
        </section>
      </div>
      {info && <dl className="work-projects__dates">
        <div><dt>创建时间</dt><dd>{date(info.createdAt)}</dd></div>
        <div><dt>最近更新</dt><dd>{date(info.updatedAt)}</dd></div>
      </dl>}
    </>
  )
}

function WorkspaceBindDialog({ project, current, onClose, onBound }: {
  project: Project
  current?: ProjectWorkspaceBinding
  onClose: () => void
  onBound: () => void
}) {
  const [list, setList] = useState<{ id: string; name: string; kind: string; enabled: boolean; workdir: string | null }[]>([])
  const [workspaceId, setWorkspaceId] = useState(current?.workspaceId ?? '')
  const [directory, setDirectory] = useState(current?.directory ?? '.')
  const [create, setCreate] = useState(false)
  const [loading, setLoading] = useState(true)
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    let alive = true
    listProjectWorkspaces()
      .then(items => {
        if (!alive) return
        setList(items)
        const first = items.find(w => w.enabled) ?? items[0]
        if (first) setWorkspaceId(previous => previous || first.id)
      })
      .catch(e => {
        if (alive) setError(e instanceof Error ? e.message : String(e))
      })
      .finally(() => {
        if (alive) setLoading(false)
      })
    return () => { alive = false }
  }, [])

  const submit = async () => {
    if (!workspaceId || !directory.trim()) {
      setError('请选择工作空间并填写目录相对路径（根目录填 .）')
      return
    }
    setSaving(true)
    setError(null)
    try {
      await bindProjectWorkspace(project.id, {
        workspaceId,
        directory: directory.trim(),
        create,
        name: project.name,
      })
      onBound()
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e))
    } finally {
      setSaving(false)
    }
  }

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape' || e.defaultPrevented) return
      e.preventDefault()
      e.stopPropagation()
      if (!saving) onClose()
    }
    window.addEventListener('keydown', onKey, true)
    return () => window.removeEventListener('keydown', onKey, true)
  }, [onClose, saving])

  return createPortal(
    <div
      role="dialog"
      aria-modal="true"
      aria-label="绑定项目工作目录"
      onClick={() => { if (!saving) onClose() }}
      className="fixed inset-0 z-[130] flex items-center justify-center bg-black/50 p-4 backdrop-blur-[4px]"
    >
      <div
        onClick={e => e.stopPropagation()}
        className="rukksh-surface w-full max-w-md space-y-4 rounded-2xl border border-line !bg-[var(--sl-panel)] p-5 text-fg shadow-[var(--sl-shadow-modal)]"
      >
        <div className="flex items-start justify-between gap-3">
          <div>
            <h3 className="text-base font-semibold text-fg">绑定工作目录 · {project.name}</h3>
            <p className="mt-1 text-xs text-muted">绑定后，IDE 与绑定该项目的群聊都将共用此工作目录。</p>
          </div>
          <button
            type="button"
            aria-label="关闭弹窗"
            disabled={saving}
            onClick={onClose}
            className="inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-lg text-muted transition hover:bg-fg/[0.06] hover:text-fg disabled:opacity-40"
          >
            <AppIcon name="close" size={15} />
          </button>
        </div>

        {loading ? (
          <p className="text-xs text-muted">正在读取可用工作空间…</p>
        ) : list.length === 0 ? (
          <p className="text-xs text-muted">
            暂无可用工作空间，请先前往 <a className="underline" href="#/workspace">工作空间</a> 添加本机或远程工作空间。
          </p>
        ) : (
          <div className="space-y-3">
            <div className="space-y-1.5">
              <label className="block text-xs font-medium text-muted">选择工作空间</label>
              <Select
                label="选择工作空间"
                size="sm"
                searchable={list.length > 6}
                searchPlaceholder="搜索工作空间…"
                value={workspaceId}
                onChange={setWorkspaceId}
                options={list.map(w => ({
                  value: w.id,
                  label: `${w.name}（${w.kind}${w.enabled ? '' : ' · 已停用'}）`,
                  disabled: !w.enabled,
                }))}
              />
            </div>
            <div className="space-y-1.5">
              <label className="block text-xs font-medium text-muted">相对目录路径（工作空间根目录填 .）</label>
              <input
                value={directory}
                onChange={e => setDirectory(e.target.value)}
                placeholder="例如：. 或 apps/my-project"
                className="ui-input w-full rounded-lg border border-line bg-bg px-3 py-2 text-sm text-fg placeholder:text-hint"
              />
            </div>
            <label className="flex cursor-pointer items-center gap-2 text-xs text-fg-2">
              <input type="checkbox" className="h-4 w-4 rounded accent-accent" checked={create} onChange={e => setCreate(e.target.checked)} />
              <span>如果该子目录尚不存在，自动创建</span>
            </label>
          </div>
        )}

        {error && <p role="alert" className="rounded-lg border border-danger/35 bg-danger-soft px-3 py-2 text-xs text-danger">{error}</p>}

        <div className="flex justify-end gap-2 pt-1">
          <button
            type="button"
            disabled={saving}
            onClick={onClose}
            className="work-projects__button"
          >
            取消
          </button>
          <button
            type="button"
            disabled={saving || loading || list.length === 0 || !workspaceId}
            onClick={() => void submit()}
            className="work-projects__button work-projects__button--primary"
          >
            {saving ? '绑定中…' : '确认绑定'}
          </button>
        </div>
      </div>
    </div>,
    document.body,
  )
}
