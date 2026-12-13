import { useLayoutEffect, useRef, useState } from 'react'
import type { MaPeer, Project } from '../../api/client'
import { GROUP_ROUTING_OPTIONS, type GroupRoutingMode, type GroupView } from '../../api/groups'
import PeerAvatar from '../../components/PeerAvatar'

export type GroupConfigPayload = {
  title: string | null
  memberIds: string[]
  projectId: string | null
  modelId: string | null
  routingMode: GroupRoutingMode
  memoryOff?: boolean
}

export default function GroupConfigModal({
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
  const dialogRef = useRef<HTMLDialogElement>(null)
  const backdropPress = useRef(false)
  const [memoryOff, setMemoryOff] = useState(initial?.memoryOff ?? false)
  const [name, setName] = useState(initial?.title ?? '')
  const [selected, setSelected] = useState<string[]>(
    initial?.memberIds?.length ? initial.memberIds : peers.map(p => p.id),
  )
  const [projectId, setProjectId] = useState(initial ? initial.projectId ?? '' : defaultProject)
  const [modelId, setModelId] = useState(initial?.modelId ?? '')
  const [routingMode, setRoutingMode] = useState<GroupRoutingMode>(initial?.routingMode ?? 'auto')
  const [saving, setSaving] = useState(false)

  useLayoutEffect(() => {
    const dialog = dialogRef.current
    dialog?.showModal()
    return () => {
      dialog?.close()
    }
  }, [])

  // Sending an unchanged project would invalidate the group's context checkpoint.
  const projectChange = (initial?.projectId ?? '') === projectId ? null : projectId
  const toggleMember = (id: string) => {
    setSelected(prev => (prev.includes(id) ? prev.filter(x => x !== id) : [...prev, id]))
  }

  return (
    <dialog
      ref={dialogRef}
      className="sl-gmodal"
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
        </header>

        <div className="sl-gmodal__body scrollbar-slim">
          <div className="sl-gmodal__field">
            <label htmlFor="sl-gmodal-title">群聊标题（可留空，首句自动生成）</label>
            <input
              id="sl-gmodal-title"
              value={name}
              onChange={e => setName(e.target.value)}
              placeholder="例如：架构评审群 / 剧情创作群"
            />
          </div>

          <div className="sl-gmodal__field">
            <label>选择群成员（已选 {selected.length} 位）</label>
            <div className="sl-gmodal__members scrollbar-slim">
              {peers.map(p => {
                const checked = selected.includes(p.id)
                return (
                  <button
                    key={p.id}
                    type="button"
                    aria-pressed={checked}
                    onClick={() => toggleMember(p.id)}
                    className={`sl-gmodal__member${checked ? ' is-selected' : ''}`}
                  >
                    <PeerAvatar name={p.name} avatar={p.avatar} size="h-6 w-6" textClass="text-[11px]" />
                    <span className="sl-gmodal__member-copy">
                      <strong>{p.name}</strong>
                      {p.role && <small>{p.role}</small>}
                    </span>
                  </button>
                )
              })}
            </div>
          </div>

          <div className="sl-gmodal__row">
            <div className="sl-gmodal__field">
              <label htmlFor="sl-gmodal-project">所属项目</label>
              <select
                id="sl-gmodal-project"
                aria-label="所属项目"
                value={projectId}
                onChange={e => setProjectId(e.target.value)}
              >
                <option value="">不绑定项目</option>
                {projectId && !projects.some(p => p.id === projectId) && <option value={projectId}>{projectId}</option>}
                {projects.map(p => (
                  <option key={p.id} value={p.id}>
                    {p.name}
                  </option>
                ))}
              </select>
            </div>
            <div className="sl-gmodal__field">
              <label htmlFor="sl-gmodal-model">默认兜底模型</label>
              <select
                id="sl-gmodal-model"
                aria-label="默认兜底模型"
                value={modelId}
                onChange={e => setModelId(e.target.value)}
              >
                <option value="">跟随成员 / 系统默认</option>
                {modelId && !models.some(m => m.id === modelId) && <option value={modelId}>{modelId}</option>}
                {models.map(m => (
                  <option key={m.id} value={m.id}>
                    {m.name}
                  </option>
                ))}
              </select>
            </div>
          </div>

          {!initial && (
            <label className="sl-gmodal__check">
              <input type="checkbox" checked={memoryOff} onChange={e => setMemoryOff(e.target.checked)} />
              <span>临时群聊，不读取或写入记忆与经验，保留消息和工具记录</span>
            </label>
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
              {saving ? '保存中…' : '保存'}
            </button>
          </div>
        </footer>
      </div>
    </dialog>
  )
}
