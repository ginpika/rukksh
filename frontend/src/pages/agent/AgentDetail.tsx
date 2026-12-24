import AutonomyPanel from './AutonomyPanel'
import { useCallback, useEffect, useId, useLayoutEffect, useRef, useState, type ChangeEvent, type KeyboardEvent, type ReactNode } from 'react'
import {
  ApiError,
  createMaPeer,
  createPeerAnchor,
  deleteMaPeer,
  deletePeerAnchor,
  getPeerAnchor,
  getSettings,
  listMaPeers,
  updateMaPeer,
  type MaPeer,
  type MaPeerAnchor,
  type ModelView,
} from '../../api/client'
import { CODING_AGENT_ID, CORE_AGENT_ID } from '../../api/agentRuntime'
import { AppIcon, type AppIconName } from '../../components/AppIcon'
import GraphMini from '../../components/GraphMini'
import { ModelBrandIcon } from '../../components/ModelBrandIcon'
import PageBoundary from '../../components/PageBoundary'
import PeerAvatar from '../../components/PeerAvatar'
import { Select } from '../../components/Select'
import Toast from '../../components/Toast'
import TtsPanel from '../../components/TtsPanel'
import { useConfirmDialog } from '../../components/useConfirmDialog'
import { resetWindowStates, useDraftState, useRememberedState } from '../../components/windowState'
import { useDashboardRoute, useDashboardTabTitle } from '../dashboard/dashboardContext'
import AgentBackground from '../AgentBackground'
import { SUB_TABS, type SubView } from './backgroundModel'
import PromptsPanel from '../PromptsPanel'
import AgentTasks from '../coding/AgentTasks'
import './agentDetail.css'

/** 路径末段用 new 表示「新建成员」（成员 id 是 uuid，不会撞） */
const NEW_ID = 'new'

/** 角色标签的默认色：新建成员、或没挑过颜色时用它（中性灰，不抢眼） */
const DEFAULT_ROLE_COLOR = '#6b7280'

type MainTab = 'autonomy' | 'prompt' | 'tts' | 'runtime' | 'anchor' | 'coding'
type RightTab = Exclude<MainTab, 'runtime'> | SubView
type TabItem<T extends string> = { key: T; label: string; icon?: AppIconName }
type PanelInfo = { icon: AppIconName; title: string; description: string }

const PANELS: Record<RightTab, PanelInfo> = {
  autonomy: { icon: 'system', title: '自主与经验', description: '选择自动运行范围，审阅和纠正经验。' },
  prompt: { icon: 'doc', title: '提示词与上下文', description: '管理提示词的生效版本，按模型接收的顺序编排上下文。' },
  tts: { icon: 'dictation', title: '语音配置', description: '选择用于朗读回复的语音档案。使用默认档案时，语音随系统设置更新。' },
  heartbeat: { icon: 'clock', title: '心跳', description: '设置后台唤醒的频率和提示词，或手动触发一次心跳。' },
  plans: { icon: 'todo', title: '常驻职责', description: '管理对话中建立的长期职责，查看调度用量和执行记录。' },
  actions: { icon: 'stats', title: '行动日志', description: '查看心跳、常驻职责和子代理的执行记录。' },
  rag: { icon: 'search', title: 'RAG 召回', description: '查看检索查询和实际注入上下文的资料。' },
  anchor: { icon: 'graph', title: '图谱人格锚点', description: '在知识图谱中绑定一个代表该智能体的实体，并查看与它直接相连的关系。' },
  coding: { icon: 'code', title: '编程任务', description: '查看编程任务的进度，配置用于探索、规划和审阅的内置子 Agent。' },
}

const MEMBER_TABS: TabItem<MainTab>[] = [
  { key: 'prompt', label: '提示词', icon: PANELS.prompt.icon },
  { key: 'tts', label: '语音', icon: PANELS.tts.icon },
  { key: 'runtime', label: '后台运行', icon: 'system' },
  { key: 'autonomy', label: '自主与经验', icon: PANELS.autonomy.icon },
  { key: 'anchor', label: '图谱锚点', icon: PANELS.anchor.icon },
  { key: 'coding', label: '编程任务', icon: PANELS.coding.icon },
]

function isRuntimeTab(tab: RightTab): tab is SubView {
  return SUB_TABS.some(item => item.key === tab)
}

function TabList<T extends string>({ id, label, items, active, onChange, secondary }: {
  id: string
  label: string
  items: readonly TabItem<T>[]
  active: T
  onChange: (key: T) => void
  secondary?: boolean
}) {
  const onKeyDown = (event: KeyboardEvent<HTMLDivElement>) => {
    const index = items.findIndex(item => item.key === active)
    let next: number
    switch (event.key) {
      case 'ArrowLeft':
        next = (index + items.length - 1) % items.length
        break
      case 'ArrowRight':
        next = (index + 1) % items.length
        break
      case 'Home':
        next = 0
        break
      case 'End':
        next = items.length - 1
        break
      default: return
    }
    event.preventDefault()
    event.currentTarget.querySelectorAll('button')[next]?.focus()
    onChange(items[next].key)
  }

  return (
    <div className={secondary ? 'ad-segments' : 'ad-tabs'} role="tablist" aria-label={label} onKeyDown={onKeyDown}>
      {items.map(item => (
        <button
          key={item.key}
          id={`${id}-${item.key}`}
          type="button"
          role="tab"
          aria-selected={active === item.key}
          aria-controls={`${id}-panel`}
          tabIndex={active === item.key ? 0 : -1}
          onClick={() => onChange(item.key)}
        >
          {item.icon && <AppIcon name={item.icon} size={16} />}
          {item.label}
        </button>
      ))}
    </div>
  )
}

function PanelHeading({ icon, title, description }: PanelInfo) {
  return (
    <header className="ad-panel-head">
      <span className="ad-panel-head__icon"><AppIcon name={icon} size={21} /></span>
      <div>
        <h2>{title}</h2>
        <p>{description}</p>
      </div>
    </header>
  )
}

function PanelEmpty({ icon, title, children, action }: {
  icon: AppIconName
  title: string
  children: ReactNode
  action?: ReactNode
}) {
  return (
    <div className="ad-panel-empty">
      <AppIcon name={icon} size={23} />
      <p className="ad-panel-empty__title">{title}</p>
      <p>{children}</p>
      {action}
    </div>
  )
}

type Draft = {
  name: string
  modelId: string
  note: string
  role: string
  roleColor: string
  avatar: string | null
}

function profileDraft(peer?: MaPeer): Draft {
  return {
    name: peer?.name ?? '',
    modelId: peer?.modelId ?? '',
    note: peer?.note ?? '',
    role: peer?.role ?? '',
    roleColor: peer?.roleColor || DEFAULT_ROLE_COLOR,
    avatar: peer?.avatar || null,
  }
}

function ProfileDialog({ children, busy, saving, error, onCancel, onSave, onRemove }: {
  children: ReactNode
  busy: boolean
  saving: boolean
  error: string
  onCancel: () => void
  onSave: () => void
  onRemove?: () => void
}) {
  const dialogRef = useRef<HTMLDialogElement>(null)
  const backdropPress = useRef(false)
  const titleId = useId()
  useLayoutEffect(() => {
    const dialog = dialogRef.current
    if (!dialog) return
    dialog.showModal()
    dialog.querySelector<HTMLInputElement>('input[name="name"]')?.focus({ preventScroll: true })
    return () => dialog.close()
  }, [])

  return (
    <dialog ref={dialogRef} className="rukksh-surface ad-profile-dialog" aria-labelledby={titleId}
      onCancel={event => { event.preventDefault(); if (!busy) onCancel() }}
      onPointerDown={event => { backdropPress.current = event.target === event.currentTarget }}
      onClick={event => { if (!busy && backdropPress.current && event.target === event.currentTarget) onCancel() }}>
      <form onSubmit={event => { event.preventDefault(); onSave() }}
        onKeyDown={event => {
          if (event.key === 'Enter' && (event.nativeEvent.isComposing || event.keyCode === 229)) event.preventDefault()
        }}>
        <header className="ad-profile__heading">
          <h2 id={titleId}>编辑成员资料</h2>
          <button type="button" aria-label="关闭编辑窗口" className="ad-dialog__close" disabled={busy} onClick={onCancel}>
            <AppIcon name="close" size={17} />
          </button>
        </header>
        <div className="ad-profile-dialog__scroll scrollbar-slim">{children}</div>
        {error && <p role="alert" className="ad-profile-dialog__error scrollbar-slim">{error}</p>}
        <footer className="ad-profile-dialog__actions">
          {onRemove && <button type="button" className="ad-btn ad-btn--danger" disabled={busy} onClick={onRemove}>移出圆桌</button>}
          <button type="button" className="ad-btn" disabled={busy} onClick={onCancel}>取消</button>
          <button type="submit" className="ad-btn ad-btn--primary" disabled={busy}>{saving ? '保存中…' : '保存资料'}</button>
        </footer>
      </form>
    </dialog>
  )
}

function errMsg(error: unknown): string {
  if (error instanceof ApiError) {
    const raw = error.body?.trim()
    if (raw) {
      try {
        const parsed = JSON.parse(raw) as { message?: string }
        if (parsed.message) return parsed.message
      } catch {
        /* 非 JSON：原样展示 */
      }
      return raw
    }
    return `请求失败（${error.status}）`
  }
  return error instanceof Error ? error.message : String(error)
}

/** 头像存的是文本，先裁成方图并压到 256px，避免把整张原图塞进成员表 */
function fileToAvatarDataUrl(file: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const objectUrl = URL.createObjectURL(file)
    const image = new Image()
    image.onload = () => {
      URL.revokeObjectURL(objectUrl)
      const side = 256
      const canvas = document.createElement('canvas')
      canvas.width = side
      canvas.height = side
      const ctx = canvas.getContext('2d')
      if (!ctx) {
        reject(new Error('这个浏览器不支持图片处理'))
        return
      }
      ctx.fillStyle = '#ffffff'
      ctx.fillRect(0, 0, side, side)
      const scale = Math.max(side / image.width, side / image.height)
      const width = image.width * scale
      const height = image.height * scale
      ctx.drawImage(image, (side - width) / 2, (side - height) / 2, width, height)
      resolve(canvas.toDataURL('image/jpeg', 0.85))
    }
    image.onerror = () => {
      URL.revokeObjectURL(objectUrl)
      reject(new Error('这张图读不出来，换一张试试'))
    }
    image.src = objectUrl
  })
}

function Field({ label, hint, children }: { label: string; hint?: string; children: ReactNode }) {
  return (
    <div className="ad-field">
      <span className="ad-field__label">{label}</span>
      {children}
      {hint && <span className="ad-field__hint">{hint}</span>}
    </div>
  )
}

function RoleColorPicker({ value, onChange }: { value: string; onChange: (value: string) => void }) {
  return (
    <label className="ad-color" title="角色标签颜色">
      <span className="ad-color__dot" style={{ background: value }} aria-hidden="true" />
      <input
        type="color"
        aria-label="角色标签颜色"
        value={value}
        onChange={(event) => onChange(event.target.value)}
      />
    </label>
  )
}

/** 图谱人格锚点：成员与知识图谱锚点实体的绑定 + 该锚点的 1 跳子图 */
function PeerAnchorPanel({
  peerId,
  peerName,
  notify,
}: {
  peerId: string
  peerName: string
  notify: (message: string, kind?: 'ok' | 'err') => void
}) {
  const [view, setView] = useState<MaPeerAnchor | null>(null)
  const [loading, setLoading] = useState(true)
  const [loadError, setLoadError] = useState('')
  const [loadAttempt, setLoadAttempt] = useState(0)
  const [busy, setBusy] = useState(false)

  useEffect(() => {
    let alive = true
    void (async () => {
      try {
        const result = await getPeerAnchor(peerId)
        if (alive) setView(result)
      } catch (error) {
        if (alive) setLoadError(errMsg(error))
      } finally {
        if (alive) setLoading(false)
      }
    })()
    return () => {
      alive = false
    }
  }, [peerId, loadAttempt])

  const create = async () => {
    setBusy(true)
    try {
      setView(await createPeerAnchor(peerId))
      notify(`已为「${peerName}」建立图谱人格锚点`, 'ok')
    } catch (error) {
      notify(errMsg(error), 'err')
    } finally {
      setBusy(false)
    }
  }

  const { confirm, dialog: anchorConfirm } = useConfirmDialog()
  const unbind = async () => {
    const ok = await confirm({
      title: '解除图谱人格锚点',
      description: `解除「${peerName}」的图谱人格锚点？`,
      note: '锚点实体及其关系会保留在知识图谱中。',
      confirmLabel: '确认解除',
      danger: true,
    })
    if (!ok) return
    setBusy(true)
    try {
      setView(await deletePeerAnchor(peerId))
      notify('已解除图谱人格锚点', 'ok')
    } catch (error) {
      notify(errMsg(error), 'err')
    } finally {
      setBusy(false)
    }
  }

  const anchor = view?.anchor ?? null
  const graph = view?.graph ?? { nodes: [], edges: [] }

  if (loading) return <p className="ad-empty" role="status">载入锚点…</p>

  if (loadError) return (
    <PanelEmpty icon="alert" title="无法读取图谱锚点" action={
      <button type="button" className="ad-btn" onClick={() => {
        setLoading(true)
        setLoadError('')
        setLoadAttempt(attempt => attempt + 1)
      }}>重试</button>
    }>
      <span role="alert">{loadError}</span>
    </PanelEmpty>
  )

  if (!anchor) return (
    <PanelEmpty icon="graph" title="尚未绑定锚点" action={
      <button type="button" className="ad-btn ad-btn--primary" disabled={busy} onClick={() => void create()}>
        <AppIcon name="plus" size={15} />
        {busy ? '建立中…' : '新建图谱人格锚点'}
      </button>
    }>
      建立后会以「{peerName}」为名在图谱中创建一个锚点实体。
    </PanelEmpty>
  )

  return (
    <section className="ad-section" aria-label="已绑定锚点">
      {anchorConfirm}
      <div className="ad-section-head">
        <div>
          <h3>{anchor.name}</h3>
          <p className="ad-hint">{anchor.type} · 相邻实体 {Math.max(graph.nodes.length - 1, 0)} 个 · 关系 {graph.edges.length} 条</p>
        </div>
        <div className="ad-head-actions">
          <a className="ad-btn" href={`#/graph?entity=${encodeURIComponent(anchor.id)}`}>
            在图谱中打开 <AppIcon name="external" size={14} />
          </a>
          <button type="button" className="ad-btn" disabled={busy} onClick={() => void unbind()}>解除锚点</button>
        </div>
      </div>
      <div className="ad-graph">
        <GraphMini nodes={graph.nodes} edges={graph.edges} emphasized={new Set([anchor.id])} className="h-full w-full" />
      </div>
      {graph.edges.length === 0 && <p className="ad-hint">可在图谱中为锚点添加关系。</p>}
    </section>
  )
}

export default function AgentDetail({ peerId: requestedPeerId }: { peerId: string }) {
  const { navigate } = useDashboardRoute()
  const peerId = requestedPeerId === CODING_AGENT_ID ? CORE_AGENT_ID : requestedPeerId
  const isNew = peerId === NEW_ID
  const coreAgent = peerId === CORE_AGENT_ID

  const [peer, setPeer] = useState<MaPeer | null>(null)
  useDashboardTabTitle(isNew ? '新建成员' : peer?.name)
  const [loading, setLoading] = useState(true)
  const [models, setModels] = useState<ModelView[]>([])
  const [toast, setToast] = useState<{ msg: string; kind?: 'ok' | 'err' } | null>(null)

  const [draft, setDraft, draftState] = useDraftState<Draft>(`agent:${peerId}:profile`, profileDraft)
  const [savingProfile, setSavingProfile] = useRememberedState(`agent:${peerId}:saving`, false)
  const [selectedTab, setTab] = useRememberedState<RightTab>(`agent:${peerId}:tab`, 'prompt')
  const [lastRuntime, setLastRuntime] = useRememberedState<SubView>(`agent:${peerId}:runtime`, 'heartbeat')
  const [profileOpen, setProfileOpen] = useState(false)
  const tabsId = useId()
  const runtimeId = useId()
  const fileRef = useRef<HTMLInputElement>(null)

  const notify = useCallback((msg: string, kind?: 'ok' | 'err') => setToast({ msg, kind }), [])

  const reloadPeer = useCallback(async () => {
    if (isNew) return
    try {
      const list = await listMaPeers()
      setPeer(list.find((item) => item.id === peerId) ?? null)
    } catch (error) {
      notify(errMsg(error), 'err')
    }
  }, [isNew, peerId, notify])

  const loadSettings = useCallback(async () => {
    try {
      const settings = await getSettings()
      setModels(settings.models)
    } catch (error) {
      notify(errMsg(error), 'err')
    }
  }, [notify])

  useEffect(() => {
    void (async () => {
      await Promise.all([reloadPeer(), loadSettings()])
      setLoading(false)
    })()
  }, [reloadPeer, loadSettings])

  const [profileError, setProfileError] = useState('')
  const [readingAvatar, setReadingAvatar] = useState(false)
  const [removing, setRemoving] = useState(false)
  const busy = savingProfile || readingAvatar || removing

  const changeProfile = (patch: Partial<Draft>) => {
    setProfileError('')
    setDraft(current => ({ ...current, ...patch }))
  }

  const profileFailure = (message: string) => {
    if (isNew) notify(message, 'err')
    else setProfileError(message)
  }

  const onFile = async (event: ChangeEvent<HTMLInputElement>) => {
    const input = event.currentTarget
    const file = input.files?.[0]
    input.value = ''
    if (!file) return
    setReadingAvatar(true)
    try {
      const avatar = await fileToAvatarDataUrl(file)
      if (input.isConnected) changeProfile({ avatar })
    } catch (error) {
      if (input.isConnected) profileFailure(errMsg(error))
    } finally {
      setReadingAvatar(false)
    }
  }

  const saveProfile = async () => {
    if (busy) return
    const name = draft.name.trim()
    if (!name) {
      profileFailure('请填写成员名字')
      return
    }
    setSavingProfile(true)
    setProfileError('')
    try {
      if (peer) {
        const updated = await updateMaPeer(peer.id, { ...draft, name, avatar: draft.avatar ?? '' })
        draftState.accept(profileDraft(updated), draft)
        setPeer(updated)
        setProfileOpen(false)
        notify(`「${updated.name}」的资料已保存`, 'ok')
      } else {
        const created = await createMaPeer({ ...draft, name, avatar: draft.avatar ?? undefined })
        draftState.accept(profileDraft(), draft)
        navigate(`#/multi-agent/${encodeURIComponent(created.id)}`)
      }
    } catch (error) {
      profileFailure(errMsg(error))
    } finally {
      setSavingProfile(false)
    }
  }

  const { confirm: confirmRemove, dialog: removeConfirmDialog } = useConfirmDialog()

  const remove = async () => {
    if (!peer || peer.builtin || busy) return
    const ok = await confirmRemove({
      title: `把「${peer.name}」移出圆桌？`,
      description: '移出后该成员的提示词和版本也会一并清除，无法恢复。',
      confirmLabel: '移出圆桌',
      danger: true,
    })
    if (!ok) return
    setRemoving(true)
    try {
      await deleteMaPeer(peer.id)
      resetWindowStates(`agent:${peer.id}:`, `prompt:${peer.id}:`, `prompts:${peer.id}:`)
      navigate('#/multi-agent')
    } catch (error) {
      setProfileError(errMsg(error))
    } finally {
      setRemoving(false)
    }
  }

  if (loading) {
    return <div className="ad-page"><p className="ad-empty" role="status">载入成员资料…</p></div>
  }

  if (!isNew && !peer) {
    return (
      <div className="ad-page">
        <p className="ad-empty">这位成员不存在，或已被移出圆桌。</p>
        <a className="ad-btn" href="#/multi-agent">返回成员列表</a>
      </div>
    )
  }

  const profile = peer ?? draft
  const preview = profile.name.trim() || '新成员'
  const roleValue = profile.role?.trim()
  const roleColor = profile.roleColor || DEFAULT_ROLE_COLOR
  const modelName = models.find(model => model.id === profile.modelId)?.name
  const tab = Object.hasOwn(PANELS, selectedTab) ? selectedTab : 'prompt'
  const runtimeTab = isRuntimeTab(tab) ? tab : null
  const mainTab = isRuntimeTab(tab) ? 'runtime' : tab
  const heading = PANELS[tab]

  const profileFields = (
    <fieldset className="ad-profile__body" disabled={busy}>
      <div className="ad-avatar">
        <button type="button" className="ad-avatar__button" aria-label="上传或更换头像" onClick={() => fileRef.current?.click()}>
          <PeerAvatar agentId={peer?.id} name={draft.name || preview} avatar={draft.avatar} size="h-14 w-14" textClass="text-xl" />
          <span className="ad-avatar__overlay">更换</span>
        </button>
        <div>
          <div className="ad-avatar__actions">
            <button type="button" className="ad-linkbtn" onClick={() => fileRef.current?.click()}>
              {readingAvatar ? '处理中…' : draft.avatar ? '更换头像' : '上传头像'}
            </button>
            {draft.avatar && <button type="button" className="ad-linkbtn" onClick={() => changeProfile({ avatar: null })}>移除</button>}
          </div>
          <p className="ad-hint">{isNew && !draft.avatar ? '不上传时，创建后随机分配头像' : '自动裁成方图并压缩'}</p>
        </div>
        <input ref={fileRef} type="file" accept="image/png,image/jpeg,image/webp,image/gif" hidden onChange={onFile} />
      </div>
      <div className="ad-profile__row">
        <Field label="名字" hint="用于 @ 提及，需保持唯一">
          <input className="ad-input" name="name" aria-label="名字" value={draft.name} placeholder="如：张三"
            onChange={event => changeProfile({ name: event.target.value })} />
        </Field>
        <Field label="角色" hint="留空则不显示角色标签">
          <span className="ad-inline">
            <input className="ad-input" aria-label="角色" value={draft.role} placeholder="如：产品经理"
              onChange={event => changeProfile({ role: event.target.value })} />
            <RoleColorPicker value={draft.roleColor} onChange={roleColor => changeProfile({ roleColor })} />
          </span>
        </Field>
      </div>
      <Field label="模型">
        <Select
          label="模型"
          size="sm"
          variant="subtle"
          searchable={models.length > 6}
          searchPlaceholder="搜索模型…"
          disabled={busy}
          value={draft.modelId}
          onChange={modelId => changeProfile({ modelId })}
          options={[
            { value: '', label: '跟随设置页默认' },
            ...models.map(model => ({
              value: model.id,
              label: model.name,
              description: model.model !== model.name ? model.model : undefined,
              icon: <ModelBrandIcon model={model.model} />,
            })),
          ]}
        />
      </Field>
      <Field label="备注" hint="仅供查看，不会发送给模型">
        <textarea className="ad-input ad-textarea" aria-label="备注" rows={3} value={draft.note}
          placeholder="补充成员的职责或使用说明" onChange={event => changeProfile({ note: event.target.value })} />
      </Field>
    </fieldset>
  )

  return (
    <div className={isNew ? 'ad-page ad-page--new' : 'ad-page'} data-page="agent">
      <header className="ad-hero">
        <div className="ad-hero__identity">
          <PeerAvatar agentId={peer?.id} name={preview} avatar={profile.avatar} size="h-14 w-14" textClass="text-xl" />
          <div className="ad-hero__text">
            <div className="ad-hero__title">
              <h1>{preview}</h1>
              {coreAgent && <span className="ad-tag">系统主控</span>}
              {!coreAgent && peer?.builtin && <span className="ad-tag">内置</span>}
              {roleValue && (
                <span className="ad-role"><i style={{ background: roleColor }} aria-hidden="true" />{roleValue}</span>
              )}
            </div>
            <p className="ad-hero__meta"><AppIcon name="system" size={14} />{modelName ?? '跟随默认模型'}</p>
          </div>
        </div>
        <div className="ad-hero__actions">
          {peer && <a className="ad-btn" href={`#/coding?agent=${encodeURIComponent(peer.id)}`}>编程工作台 <AppIcon name="external" size={14} /></a>}
          {peer ? (
            <button type="button" className="ad-btn ad-btn--primary" aria-haspopup="dialog"
              disabled={savingProfile} onClick={() => {
                draftState.initialize(profileDraft(peer))
                setProfileError('')
                setProfileOpen(true)
              }}>
              <AppIcon name="edit" size={15} />编辑资料
            </button>
          ) : (
            <button type="button" className="ad-btn ad-btn--primary" disabled={busy} onClick={saveProfile}>
              {savingProfile ? '保存中…' : '加入圆桌'}
            </button>
          )}
        </div>
      </header>

      {isNew && draftState.dirty && (
        <div className="ad-dirty" role="status">
          <span>成员资料有未保存的修改</span>
          <button type="button" className="ad-linkbtn" disabled={busy} onClick={draftState.discard}>
            放弃修改
          </button>
        </div>
      )}

      {isNew && (
        <section className="ad-profile" aria-label="成员资料">
          <h2 className="ad-profile__heading"><AppIcon name="agent" size={16} />成员资料</h2>
          {profileFields}
        </section>
      )}
      {peer && profileOpen && (
        <ProfileDialog busy={busy} saving={savingProfile} error={profileError}
          onCancel={() => { draftState.discard(); setProfileOpen(false) }}
          onRemove={peer.builtin ? undefined : remove} onSave={saveProfile}>
          {profileFields}
        </ProfileDialog>
      )}

      <PageBoundary>
        {peer && (
          <section className="ad-main" aria-label="成员配置">
            <TabList<MainTab>
              id={tabsId}
              label="配置分类"
              items={MEMBER_TABS}
              active={mainTab}
              onChange={key => setTab(key === 'runtime' ? lastRuntime : key)}
            />
            <div
              className="ad-panel"
              id={`${tabsId}-panel`}
              role="tabpanel"
              aria-labelledby={`${tabsId}-${mainTab}`}
              tabIndex={runtimeTab ? undefined : 0}
            >
              {runtimeTab ? (
                <>
                  <TabList<SubView>
                    id={runtimeId}
                    label="后台运行"
                    items={SUB_TABS}
                    active={runtimeTab}
                    onChange={key => {
                      setLastRuntime(key)
                      setTab(key)
                    }}
                    secondary
                  />
                  <div className="ad-runtime-panel" id={`${runtimeId}-panel`} role="tabpanel" aria-labelledby={`${runtimeId}-${runtimeTab}`} tabIndex={0}>
                    <PanelHeading {...heading} />
                    <AgentBackground peerId={peer.id} peerName={peer.name} models={models} view={runtimeTab} hideTabs />
                  </div>
                </>
              ) : <PanelHeading {...heading} />}

              {tab === 'coding' && <AgentTasks key={peer.id} agentId={peer.id} />}
              {tab === 'tts' && <TtsPanel agentId={peer.id} embedded />}
              {tab === 'autonomy' && <AutonomyPanel key={peer.id} agent={peer.id} />}
              {tab === 'anchor' && <PeerAnchorPanel peerId={peer.id} peerName={peer.name} notify={notify} />}
              {tab === 'prompt' && <PromptsPanel key={peer.name} peerId={peer.id} embedded />}
            </div>
          </section>
        )}
      </PageBoundary>

      {removeConfirmDialog}
      <Toast message={toast?.msg ?? null} kind={toast?.kind === 'err' ? 'error' : 'success'} onClose={() => setToast(null)} />
    </div>
  )
}
