import { useLayoutEffect, useRef, useState } from 'react'
import { Check, X } from 'lucide-react'
import type { MaPeer, Project } from '../../api/client'
import { GROUP_ROUTING_OPTIONS, type GroupRoutingMode, type GroupView } from '../../api/groups'
import PeerAvatar from '../../components/PeerAvatar'
import { Select } from '../../components/Select'
import { Switch } from '../../components/Switch'

export type GroupConfigPayload = {
  title: string | null
  memberIds: string[]
  projectId: string | null
  modelId: string | null
  routingMode: GroupRoutingMode
  memoryOff?: boolean
}

export default function GroupConfigModal({
  occluded,
  title,
  initial,
  defaultProject,
  peers,
  projects,
  models,
  deleteDisabled,
  onDelete,
  onClose,
  onSubmit,
}: {
  occluded: boolean
  title: string
  initial: GroupView | null
  defaultProject: string
  peers: MaPeer[]
  projects: Project[]
  models: { id: string; name: string }[]
  deleteDisabled?: boolean
  onDelete?: (group: GroupView) => Promise<boolean>
  onClose: () => void
  onSubmit: (payload: GroupConfigPayload) => Promise<void>
}) {
  const quickCreate = !initial && !defaultProject
  const dialogRef = useRef<HTMLDialogElement>(null)
  const backdropPress = useRef(false)
  const [memoryOff, setMemoryOff] = useState(initial?.memoryOff ?? false)
  const [name, setName] = useState(initial?.title ?? '')
  const [selected, setSelected] = useState<string[]>(() => {
    if (quickCreate) return []
    return initial?.memberIds?.length ? initial.memberIds : peers.map(p => p.id)
  })
  const [projectId, setProjectId] = useState(initial ? initial.projectId ?? '' : defaultProject)
  const [modelId, setModelId] = useState(initial?.modelId ?? '')
  const [routingMode, setRoutingMode] = useState<GroupRoutingMode>(initial?.routingMode ?? 'auto')
  const [saving, setSaving] = useState(false)

  useLayoutEffect(() => {
    if (occluded) return
    const dialog = dialogRef.current
    dialog?.showModal()
    return () => {
      dialog?.close()
    }
  }, [occluded])

  // Sending an unchanged project would invalidate the group's context checkpoint.
  const projectChange = (initial?.projectId ?? '') === projectId ? null : projectId
  const toggleMember = (id: string) => {
    setSelected(prev => (prev.includes(id) ? prev.filter(x => x !== id) : [...prev, id]))
  }

  return (
    <dialog
      ref={dialogRef}
      className={quickCreate ? 'rukksh-surface sl-gmodal sl-gmodal--quick' : 'rukksh-surface sl-gmodal'}
      aria-label={title}
      onCancel={event => {
        event.preventDefault()
        if (!saving) onClose()
      }}
      onPointerDown={event => {
        backdropPress.current = event.target === event.currentTarget
      }}
      onClick={event => {
        if (!saving && backdropPress.current && event.target === event.currentTarget) onClose()
      }}
    >
      <div className="sl-gmodal__box">
        <header className="sl-gmodal__head">
          <h3>{title}</h3>
          <button
            type="button"
            className="sl-gmodal__close"
            aria-label="关闭窗口"
            title="关闭（Esc）"
            disabled={saving}
            onClick={onClose}
          >
            <X size={16} aria-hidden="true" />
          </button>
        </header>

        <div className="sl-gmodal__body scrollbar-slim">
          <div className="sl-gmodal__field">
            <label htmlFor="sl-gmodal-title">
              {quickCreate ? '群聊名称' : '群聊标题（可留空，首句自动生成）'}
            </label>
            <input
              id="sl-gmodal-title"
              value={name}
              onChange={e => setName(e.target.value)}
              placeholder={quickCreate ? '选填，留空时根据首句自动生成' : '例如：架构评审群 / 剧情创作群'}
            />
          </div>

          <div className="sl-gmodal__field">
            <label id="sl-gmodal-members">群成员（已选 {selected.length} 位）</label>
            <div
              role="group"
              aria-labelledby="sl-gmodal-members"
              className={quickCreate ? 'sl-gmodal__grid scrollbar-slim' : 'sl-gmodal__members scrollbar-slim'}
            >
              {peers.map(p => {
                const checked = selected.includes(p.id)
                return (
                  <button
                    key={p.id}
                    type="button"
                    aria-pressed={checked}
                    onClick={() => toggleMember(p.id)}
                    aria-label={quickCreate ? p.name : undefined}
                    title={quickCreate ? p.name : undefined}
                    className={quickCreate ? 'sl-gmodal__option' : `sl-gmodal__member${checked ? ' is-selected' : ''}`}
                  >
                    {quickCreate ? (
                      <span className="sl-gmodal__avatar">
                        <PeerAvatar agentId={p.id} name={p.name} avatar={p.avatar} size="h-10 w-10" textClass="text-[15px]" />
                        {checked && <Check className="sl-gmodal__tick" size={16} strokeWidth={3.5} aria-hidden="true" />}
                      </span>
                    ) : (
                      <PeerAvatar agentId={p.id} name={p.name} avatar={p.avatar} size="h-6 w-6" textClass="text-[11px]" />
                    )}
                    <span className="sl-gmodal__member-copy">
                      <strong>{p.name}</strong>
                      {!quickCreate && p.role && <small>{p.role}</small>}
                    </span>
                  </button>
                )
              })}
            </div>
          </div>

          {!quickCreate && (
            <>
              <div className="sl-gmodal__row">
                <div className="sl-gmodal__field">
                  <label htmlFor="sl-gmodal-project">所属项目</label>
                  <Select
                    id="sl-gmodal-project"
                    label="所属项目"
                    size="sm"
                    searchable={projects.length > 6}
                    searchPlaceholder="搜索项目…"
                    value={projectId}
                    onChange={setProjectId}
                    options={[
                      { value: '', label: '不绑定项目' },
                      ...(projectId && !projects.some(p => p.id === projectId) ? [{ value: projectId, label: projectId }] : []),
                      ...projects.map(p => ({ value: p.id, label: p.name })),
                    ]}
                  />
                </div>
                <div className="sl-gmodal__field">
                  <label htmlFor="sl-gmodal-model">默认兜底模型</label>
                  <Select
                    id="sl-gmodal-model"
                    label="默认兜底模型"
                    size="sm"
                    searchable={models.length > 6}
                    searchPlaceholder="搜索模型…"
                    value={modelId}
                    onChange={setModelId}
                    options={[
                      { value: '', label: '跟随成员 / 系统默认' },
                      ...(modelId && !models.some(m => m.id === modelId) ? [{ value: modelId, label: modelId }] : []),
                      ...models.map(m => ({ value: m.id, label: m.name })),
                    ]}
                  />
                </div>
              </div>

              {!initial && (
                <Switch
                  size="sm"
                  checked={memoryOff}
                  className="sl-gmodal__check"
                  label="临时群聊，不读取或写入记忆与经验，保留消息和工具记录"
                  onChange={setMemoryOff}
                />
              )}

              <div className="sl-gmodal__field">
                <label>发言调度模式</label>
                <div className="sl-gmodal__routing">
                  {GROUP_ROUTING_OPTIONS.map(opt => (
                    <button
                      key={opt.value}
                      type="button"
                      aria-pressed={routingMode === opt.value}
                      onClick={() => setRoutingMode(opt.value)}
                      className={`sl-gmodal__route${routingMode === opt.value ? ' is-selected' : ''}`}
                    >
                      <strong>{opt.label}</strong>
                      <small>{opt.hint}</small>
                    </button>
                  ))}
                </div>
              </div>
            </>
          )}
        </div>

        <footer className="sl-gmodal__foot">
          {initial && onDelete && (
            <button
              type="button"
              className="sl-gmodal__danger"
              disabled={saving || deleteDisabled || initial.running}
              onClick={async () => {
                setSaving(true)
                try {
                  const deleted = await onDelete(initial)
                  if (deleted) onClose()
                } finally {
                  setSaving(false)
                }
              }}
            >
              删除群聊
            </button>
          )}
          <div className="sl-gmodal__actions">
            <button
              type="button"
              className="sl-gmodal__cancel"
              disabled={saving}
              onClick={onClose}
            >
              取消
            </button>
            <button
              type="button"
              className="sl-gmodal__save"
              disabled={saving || selected.length === 0}
              onClick={async () => {
                setSaving(true)
                try {
                  await onSubmit({
                    // PATCH semantics: null leaves a field untouched, an empty string clears it.
                    title: initial ? name.trim() : name.trim() || null,
                    memberIds: selected,
                    projectId: initial ? projectChange : projectId || null,
                    modelId: initial ? modelId : modelId || null,
                    routingMode,
                    ...(!initial && { memoryOff }),
                  })
                } finally {
                  setSaving(false)
                }
              }}
            >
              {quickCreate ? (saving ? '创建中…' : '创建群聊') : (saving ? '保存中…' : '保存')}
            </button>
          </div>
        </footer>
      </div>
    </dialog>
  )
}
