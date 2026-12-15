import { useState, type FormEvent } from 'react'
import type { GraphEdge, GraphNode, Prop, PropType } from '../../api/client'
import { AppIcon } from '../../components/AppIcon'
import { Select } from '../../components/Select'
import type { GraphSel } from '../../components/graphRendering'
import {
  cleanPropsList,
  formatGraphTime,
  graphErrorText,
  normalizeType,
  type NeighborRelation,
} from './graphModel'

const PROP_TYPES: PropType[] = ['text', 'number', 'url', 'date', 'bool']
const boolOf = (v: string) => v === 'true' || v === '1'

function CopyIdValue({ id }: { id: string }) {
  const [copiedId, setCopiedId] = useState<string | null>(null)
  const copied = copiedId === id

  const copy = async () => {
    try {
      await navigator.clipboard.writeText(id)
      setCopiedId(id)
      window.setTimeout(() => {
        setCopiedId(cur => (cur === id ? null : cur))
      }, 1400)
    } catch {
      /* Clipboard unavailable in restricted contexts */
    }
  }

  return (
    <span className="kg-id-dd">
      <code title={id}>{id}</code>
      <button type="button" className="kg-copy-btn" onClick={() => void copy()} title="复制唯一标识">
        {copied ? '已复制' : '复制'}
      </button>
    </span>
  )
}

function PropReadValue({ prop }: { prop: Prop }) {
  if (prop.t === 'url') {
    return (
      <a href={prop.v} target="_blank" rel="noreferrer" title={prop.v} className="kg-prop-link">
        {prop.v}
      </a>
    )
  }
  if (prop.t === 'bool') {
    return <span className={boolOf(prop.v) ? '' : 'is-muted'}>{boolOf(prop.v) ? '是' : '否'}</span>
  }
  return (
    <span className={prop.t === 'number' ? 'is-mono' : undefined} title={prop.v}>
      {prop.v || '—'}
    </span>
  )
}

function GraphPropsSection({
  propsList,
  onSave,
}: {
  propsList: Prop[]
  onSave: (next: Prop[]) => Promise<Prop[]>
}) {
  const [editing, setEditing] = useState(false)
  const [draft, setDraft] = useState<Prop[]>([])
  const [saving, setSaving] = useState(false)
  const [err, setErr] = useState('')

  const startEdit = () => {
    setDraft(propsList.length ? propsList.map(p => ({ ...p })) : [{ k: '', v: '', t: 'text' }])
    setErr('')
    setEditing(true)
  }

  const patch = (index: number, part: Partial<Prop>) => {
    setDraft(prev => prev.map((p, i) => (i === index ? { ...p, ...part } : p)))
  }

  const save = async () => {
    const clean = draft.filter(p => p.k.trim())
    setSaving(true)
    setErr('')
    try {
      await onSave(clean)
      setEditing(false)
    } catch (e: unknown) {
      setErr(graphErrorText(e))
    } finally {
      setSaving(false)
    }
  }

  return (
    <section className="kg-section">
      <div className="kg-section-head">
        <h4>附加属性{propsList.length > 0 ? ` · ${propsList.length}` : ''}</h4>
        {!editing ? (
          <button type="button" className="kg-inline-btn" onClick={startEdit}>
            编辑
          </button>
        ) : (
          <button
            type="button"
            className="kg-inline-btn"
            onClick={() => setDraft(prev => [...prev, { k: '', v: '', t: 'text' }])}
            disabled={draft.length >= 32}
          >
            + 添加
          </button>
        )}
      </div>

      {!editing ? (
        propsList.length === 0 ? (
          <p className="kg-muted-note">暂无附加属性</p>
        ) : (
          <dl className="kg-props-dl">
            {propsList.map(prop => (
              <div key={prop.k}>
                <dt title={prop.k}>{prop.k}</dt>
                <dd>
                  <PropReadValue prop={prop} />
                </dd>
              </div>
            ))}
          </dl>
        )
      ) : (
        <div
          className="kg-props-editor"
          onKeyDown={e => {
            if (e.key === 'Escape') {
              e.stopPropagation()
              setEditing(false)
            }
          }}
        >
          {err && <p className="kg-form-err" role="alert">{err}</p>}
          <div className="kg-props-rows scrollbar-slim">
            {draft.map((prop, index) => (
              <div key={index} className="kg-prop-row">
                <input
                  value={prop.k}
                  onChange={e => patch(index, { k: e.target.value })}
                  placeholder="键名"
                  aria-label={`属性 ${index + 1} 键名`}
                />
                <div className="kg-prop-select-wrap">
                  <Select
                    size="xs"
                    variant="subtle"
                    menuMinWidth={112}
                    value={prop.t}
                    label={`属性 ${prop.k || index + 1} 类型`}
                    onChange={value => patch(index, { t: value as PropType })}
                    options={PROP_TYPES.map(t => ({ value: t, label: t }))}
                  />
                </div>
                {prop.t === 'bool' ? (
                  <label className="kg-prop-bool">
                    <input
                      type="checkbox"
                      checked={boolOf(prop.v)}
                      onChange={e => patch(index, { v: e.target.checked ? 'true' : 'false' })}
                    />
                    <span>{boolOf(prop.v) ? '是' : '否'}</span>
                  </label>
                ) : (
                  <input
                    type={prop.t === 'date' ? 'date' : 'text'}
                    inputMode={prop.t === 'number' ? 'decimal' : undefined}
                    value={prop.v}
                    onChange={e => patch(index, { v: e.target.value })}
                    placeholder="值"
                    aria-label={`属性 ${prop.k || index + 1} 值`}
                  />
                )}
                <button
                  type="button"
                  className="kg-prop-remove"
                  aria-label="删除该属性"
                  onClick={() => setDraft(prev => prev.filter((_, i) => i !== index))}
                >
                  <AppIcon name="close" size={13} />
                </button>
              </div>
            ))}
          </div>
          <div className="kg-form-actions">
            <button type="button" className="kg-btn-ghost" onClick={() => setEditing(false)}>
              取消
            </button>
            <button
              type="button"
              className="kg-btn-primary"
              disabled={saving}
              onClick={() => void save()}
            >
              {saving ? '保存中…' : '保存'}
            </button>
          </div>
        </div>
      )}
    </section>
  )
}

type Props = {
  node: GraphNode | null
  edge: GraphEdge | null
  centerId: string | null
  degree: number
  relations: NeighborRelation[]
  byId: ReadonlyMap<string, GraphNode>
  typeColors: ReadonlyMap<string, string>
  busy: boolean
  relFormOpen: boolean
  onToggleRelForm: (open: boolean) => void
  onClose: () => void
  onSelect: (sel: GraphSel) => void
  onHoverNode: (id: string | null) => void
  onChooseCenter: (node: GraphNode) => void
  onExpand: (id: string) => void
  onCreateRelation: (subjectId: string, targetName: string, predicate: string) => Promise<void>
  onSaveNodeProps: (id: string, next: Prop[]) => Promise<Prop[]>
  onSaveEdgeProps: (id: string, next: Prop[]) => Promise<Prop[]>
}

function AddRelationForm({
  subjectId,
  onClose,
  onCreateRelation,
}: {
  subjectId: string
  onClose: () => void
  onCreateRelation: (subjectId: string, targetName: string, predicate: string) => Promise<void>
}) {
  const [relTarget, setRelTarget] = useState('')
  const [relPred, setRelPred] = useState('')
  const [relSaving, setRelSaving] = useState(false)
  const [relErr, setRelErr] = useState('')

  const submitRelation = async (ev: FormEvent) => {
    ev.preventDefault()
    const target = relTarget.trim()
    if (!target || relSaving) return
    setRelSaving(true)
    setRelErr('')
    try {
      await onCreateRelation(subjectId, target, relPred.trim())
      onClose()
    } catch (e: unknown) {
      setRelErr(graphErrorText(e))
    } finally {
      setRelSaving(false)
    }
  }

  return (
    <form
      className="kg-rel-form"
      onSubmit={ev => void submitRelation(ev)}
      onKeyDown={ev => {
        if (ev.key === 'Escape') {
          ev.stopPropagation()
          onClose()
        }
      }}
    >
      {relErr && <p className="kg-form-err" role="alert">{relErr}</p>}
      <input
        autoFocus
        value={relTarget}
        onChange={e => setRelTarget(e.target.value)}
        placeholder="目标实体名称（不存在时自动创建）"
        aria-label="目标实体名称"
        spellCheck={false}
      />
      <input
        value={relPred}
        onChange={e => setRelPred(e.target.value)}
        placeholder="谓词，留空默认 relates_to"
        aria-label="关系谓词"
        spellCheck={false}
      />
      <div className="kg-form-actions">
        <button type="button" className="kg-btn-ghost" onClick={onClose}>
          取消
        </button>
        <button type="submit" className="kg-btn-primary" disabled={relSaving || !relTarget.trim()}>
          {relSaving ? '添加中…' : '添加'}
        </button>
      </div>
    </form>
  )
}

export default function GraphInspector({
  node,
  edge,
  centerId,
  degree,
  relations,
  byId,
  typeColors,
  busy,
  relFormOpen,
  onToggleRelForm,
  onClose,
  onSelect,
  onHoverNode,
  onChooseCenter,
  onExpand,
  onCreateRelation,
  onSaveNodeProps,
  onSaveEdgeProps,
}: Props) {
  if (node) {
    const type = normalizeType(node.type)
    const color = typeColors.get(type) ?? 'var(--kg-entity)'
    const isCenter = node.id === centerId
    const createdText = formatGraphTime(node.createdAt)
    const updatedText = formatGraphTime(node.updatedAt)

    return (
      <div className="kg-preview scrollbar-slim">
        <header>
          <i style={{ background: color }} />
          <span>{type}</span>
          <button type="button" aria-label="关闭图谱详情" onClick={onClose}>
            <AppIcon name="close" size={15} />
          </button>
        </header>

        <h3>{node.name}</h3>
        <small>{[ `${degree} 条关系`, isCenter && '当前中心' ].filter(Boolean).join(' · ')}</small>

        <div className="kg-preview-actions">
          <button
            type="button"
            className="kg-action"
            disabled={busy}
            onClick={() => onChooseCenter(node)}
          >
            以此为中心
          </button>
          <button
            type="button"
            className="kg-action"
            disabled={busy}
            onClick={() => onExpand(node.id)}
          >
            展开一层
          </button>
          <button
            type="button"
            className="kg-action"
            aria-pressed={relFormOpen}
            onClick={() => onToggleRelForm(!relFormOpen)}
          >
            新增关系
          </button>
        </div>

        <a
          className="kg-action kg-action--wide"
          href={`#/memory?entity=${encodeURIComponent(node.id)}`}
        >
          在记忆星云中查看
          <AppIcon name="arrow-right" size={14} />
        </a>

        <dl className="kg-meta-dl">
          <div>
            <dt>ID</dt>
            <dd>
              <CopyIdValue id={node.id} />
            </dd>
          </div>
          {createdText && (
            <div>
              <dt>创建</dt>
              <dd>{createdText}</dd>
            </div>
          )}
          {updatedText && (
            <div>
              <dt>更新</dt>
              <dd>{updatedText}</dd>
            </div>
          )}
        </dl>

        <GraphPropsSection
          key={`node-props-${node.id}`}
          propsList={cleanPropsList(node.props)}
          onSave={next => onSaveNodeProps(node.id, next)}
        />

        <section className="kg-section">
          <div className="kg-section-head">
            <h4>关联关系 · {relations.length}</h4>
            <button
              type="button"
              className="kg-inline-btn"
              onClick={() => onToggleRelForm(!relFormOpen)}
            >
              {relFormOpen ? '收起' : '+ 新增'}
            </button>
          </div>

          {relFormOpen && (
            <AddRelationForm
              key={`rel-form-${node.id}`}
              subjectId={node.id}
              onClose={() => onToggleRelForm(false)}
              onCreateRelation={onCreateRelation}
            />
          )}

          {relations.length === 0 ? (
            <p className="kg-muted-note">当前视图暂无关联关系</p>
          ) : (
            <div className="kg-rel-list">
              {relations.map(rel => {
                const nType = normalizeType(rel.node.type)
                const nColor = typeColors.get(nType) ?? 'var(--kg-entity)'
                return (
                  <button
                    key={`${rel.edgeKey}-${rel.reverse ? 'in' : 'out'}`}
                    type="button"
                    className="kg-neighbor-btn"
                    title={`${rel.node.name} (${rel.predicate})`}
                    onPointerEnter={() => onHoverNode(rel.node.id)}
                    onPointerLeave={() => onHoverNode(null)}
                    onFocus={() => onHoverNode(rel.node.id)}
                    onBlur={() => onHoverNode(null)}
                    onClick={() => onSelect({ kind: 'node', id: rel.node.id })}
                  >
                    <i style={{ background: nColor }} />
                    <span>{rel.node.name}</span>
                    <small>{(rel.reverse ? '← ' : '→ ') + rel.predicate}</small>
                  </button>
                )
              })}
            </div>
          )}
        </section>
      </div>
    )
  }

  if (edge) {
    const fromNode = byId.get(edge.from)
    const toNode = byId.get(edge.to)
    const fromColor = typeColors.get(normalizeType(fromNode?.type)) ?? 'var(--kg-entity)'
    const toColor = typeColors.get(normalizeType(toNode?.type)) ?? 'var(--kg-entity)'

    return (
      <div className="kg-preview scrollbar-slim">
        <header>
          <i className="is-relation" />
          <span>关系</span>
          <button type="button" aria-label="关闭图谱详情" onClick={onClose}>
            <AppIcon name="close" size={15} />
          </button>
        </header>

        <h3>{edge.predicate}</h3>
        <small>点击下方端点查看对应实体详情</small>

        <div className="kg-endpoints">
          <button
            type="button"
            className="kg-endpoint-btn"
            onPointerEnter={() => onHoverNode(edge.from)}
            onPointerLeave={() => onHoverNode(null)}
            onClick={() => onSelect({ kind: 'node', id: edge.from })}
          >
            <i style={{ background: fromColor }} />
            <span>{fromNode?.name ?? edge.from}</span>
          </button>
          <AppIcon name="arrow-right" size={14} className="kg-endpoint-arrow" />
          <button
            type="button"
            className="kg-endpoint-btn"
            onPointerEnter={() => onHoverNode(edge.to)}
            onPointerLeave={() => onHoverNode(null)}
            onClick={() => onSelect({ kind: 'node', id: edge.to })}
          >
            <i style={{ background: toColor }} />
            <span>{toNode?.name ?? edge.to}</span>
          </button>
        </div>

        <dl className="kg-meta-dl">
          <div>
            <dt>ID</dt>
            <dd>
              <CopyIdValue id={edge.id} />
            </dd>
          </div>
        </dl>

        <GraphPropsSection
          key={`edge-props-${edge.id}`}
          propsList={cleanPropsList(edge.props)}
          onSave={next => onSaveEdgeProps(edge.id, next)}
        />
      </div>
    )
  }

  return null
}
