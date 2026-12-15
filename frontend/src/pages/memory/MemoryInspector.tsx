import { usePageKit } from '../../kit'
import { useEffect, useRef, useState } from 'react'
import { AppIcon } from '../../components/AppIcon'
import { memoryPromotions, promoteMemoryItem, previewPurge, type PurgePreview, memoryRevisions, pinMemoryItem, purgeMemory, revokeMemoryShare, shareMemoryItem, updateMemoryItem, type MemoryItem, type MemoryRevision, type MemoryShare } from '../../api/client'
import { MemoryButton, MemoryField, MemorySelect } from './MemoryControls'
import type { MemoryAccess } from '../../api/memoryObservation'
import { promotionTarget, domainNames, errorText, identityNames, occurrence, ownerNames, scopeKind, scopeNames, status, time } from './model'
import MemorySources from './MemorySources'
/* 查询开始重置读取状态；旧审计不能作为新条目的查询结果。 */
/* oxlint-disable react/set-state-in-effect */

type Props = {
  item: MemoryItem; shares: MemoryShare[]; sharesAvailable: boolean; access?: MemoryAccess; selectedCount?: number | null
  agentNames: Map<string, string>; projectNames: Map<string, string>; sessionNames: Map<string, string>
  showDiagnostics?: boolean
  changed: () => void; close: () => void
}
export default function MemoryInspector({ item, shares, sharesAvailable, access, selectedCount, agentNames, projectNames, sessionNames, showDiagnostics = true, changed, close }: Props) {
  const kit = usePageKit()
  const [revisions, setRevisions] = useState<MemoryRevision[]>([])
  const [auditError, setAuditError] = useState('')
  const [auditLoading, setAuditLoading] = useState(true)
  const [auditTick, setAuditTick] = useState(0)
  const [action, setAction] = useState<'edit' | 'share' | 'forget' | 'promote' | null>(null)
  const [preview, setPreview] = useState<PurgePreview | null>(null)
  const [requested, setRequested] = useState(false)
  const nextLayer = promotionTarget(item)
  const [title, setTitle] = useState(item.title ?? '')
  const [body, setBody] = useState(item.body)
  const [editVersion, setEditVersion] = useState(item.version)
  const [kind, setKind] = useState('agent')
  const [target, setTarget] = useState('')
  const [note, setNote] = useState('')
  const [error, setError] = useState('')
  const [message, setMessage] = useState('')
  const [busy, setBusy] = useState(false)
  const [revokeId, setRevokeId] = useState<number | null>(null)
  const actionForm = useRef<HTMLFormElement>(null)
  const mounted = useRef(true)
  const panel = useRef<HTMLElement>(null)
  const closeRef = useRef(close)
  useEffect(() => { closeRef.current = close }, [close])
  useEffect(() => { mounted.current = true; return () => { mounted.current = false } }, [])
  useEffect(() => {
    const previous = document.activeElement as HTMLElement | null
    const overflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    panel.current?.focus()
    const key = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        if (event.defaultPrevented || event.isComposing || document.querySelector('[role="listbox"]')) return
        event.preventDefault()
        event.stopPropagation()
        closeRef.current()
        return
      }
      if (event.key !== 'Tab') return
      const controls = [...panel.current?.querySelectorAll<HTMLElement>('button:not(:disabled), input, select, textarea, summary, [tabindex="0"]') ?? []].filter(e => e.getClientRects().length)
      const first = controls[0], last = controls[controls.length - 1]
      if (!first) { event.preventDefault(); return }
      if (event.shiftKey && (document.activeElement === first || document.activeElement === panel.current)) { event.preventDefault(); last.focus() }
      else if (!event.shiftKey && (document.activeElement === last || document.activeElement === panel.current)) { event.preventDefault(); first.focus() }
    }
    document.addEventListener('keydown', key)
    return () => { document.removeEventListener('keydown', key); document.body.style.overflow = overflow; previous?.focus() }
  }, [])
  useEffect(() => {
    let live = true
    setAuditLoading(true); setAuditError('')
    memoryRevisions({ itemId: item.id, limit: 100 }).then(v => { if (live) setRevisions(v) }).catch(e => { if (live) setAuditError(errorText(e)) }).finally(() => { if (live) setAuditLoading(false) })
    return () => { live = false }
  }, [item.id, item.version, auditTick])
  useEffect(() => { if (action) actionForm.current?.scrollIntoView({ block: 'nearest', behavior: 'smooth' }) }, [action])
  const grants = shares.filter(s => s.itemId === item.id && s.status === 'published')
  const names = kind === 'agent' ? agentNames : kind === 'project' ? projectNames : sessionNames
  const occurred = occurrence(item)
  async function run(fn: () => Promise<unknown>, text: string) {
    setBusy(true); setError(''); setMessage('')
    try {
      const result = await fn()
      if (result && typeof result === 'object' && 'changed' in result && result.changed === 0) {
        throw new Error('记录未发生变化，请刷新后核对。')
      }
      changed()
      if (mounted.current) { setAction(null); setRevokeId(null); setMessage(text); setAuditTick(v => v + 1) }
    } catch (e) { if (mounted.current) setError(errorText(e)) }
    finally { if (mounted.current) setBusy(false) }
  }
  const save = () => run(() => updateMemoryItem(item.id, {
    scope: item.scope, title: title.trim() || null, body, version: editVersion,
    owner: item.owner, domain: item.domain, layer: item.layer, agentId: item.agentId, projectId: item.projectId,
    sessionId: item.sessionId, taskId: item.taskId, retention: item.retention, identity: item.identity, validUntil: item.validUntil,
  }), '已保存新版本。')
  const begin = (kind: NonNullable<typeof action>) => {
    setAction(kind)
    setError('')
    setMessage('')
    setNote('')
    setRevokeId(null)
    setTarget('')
    setKind('agent')
    setPreview(null)
    if (kind === 'edit') {
      setTitle(item.title ?? '')
      setBody(item.body)
      setEditVersion(item.version)
    }
    if (kind === 'forget') {
      setBusy(true)
      void previewPurge({ itemIds: [item.id] }).then(result => {
        if (result.matched !== 1 || result.items[0]?.id !== item.id || result.items[0].version !== item.version) {
          throw new Error('条目已变化，请刷新后重新核对。')
        }
        setPreview(result)
      }).catch(e => setError(errorText(e))).finally(() => setBusy(false))
    }
  }
  const submit = () => {
    if (busy) return
    if (action === 'edit') return void save()
    if (action === 'share') {
      if (kind !== 'user' && !target) return setError('请选择具体授权目标')
      return void run(() => shareMemoryItem(item.id, { toKind: kind, toRef: kind === 'user' ? null : target, note: note || null }),
        '发布成功，记忆层级不变。')
    }
    if (action === 'promote' && nextLayer) {
      return void run(async () => {
        const pending = await memoryPromotions()
        if (!pending.some(p => p.itemId === item.id && p.toLayer === nextLayer && p.fromLayer === item.layer)) {
          await promoteMemoryItem(item.id, { toLayer: nextLayer, note: note.trim() || undefined })
        }
        setRequested(true)
      }, '已列为提升候选。请在治理工作台的「交接与提升」中审批。')
    }
    if (action === 'forget' && preview?.items[0]?.version === item.version && preview) {
      void run(() => purgeMemory({ itemIds: [item.id], reason: note || '用户从记忆详情遗忘' }), '已遗忘并撤回该条目的共享授权。')
    }
  }
  return <aside ref={panel} tabIndex={-1} role="dialog" aria-modal="true" className="mem-inspector scrollbar-slim" aria-label="记忆详情">
    <header className="mem-inspector-header">
    <div className="mem-row"><span className="mem-eyebrow">条目 #{item.id} · v{item.version ?? 0}</span><MemoryButton variant="quiet" onClick={close}><AppIcon name="close" size={14} />关闭详情</MemoryButton></div>
    <h3 title={item.title ?? undefined}>{item.title || '未命名记忆'}</h3>
    <div className="mem-tags"><kit.Badge>{item.layer ?? '未分类'}</kit.Badge><kit.Badge>{status(item)}</kit.Badge><kit.Badge tone={item.identity === 'FICTION' ? 'warn' : 'default'}>{identityNames[item.identity ?? ''] ?? item.identity ?? '身份未标记'}</kit.Badge>{item.pinned && <kit.Badge tone="accent">已固定</kit.Badge>}</div>
    <div className="mem-actions">
      <MemoryButton disabled={busy} onClick={() => void run(() => pinMemoryItem(item.id, !item.pinned), item.pinned ? '已取消固定。' : '已固定。')}>{item.pinned ? '取消固定' : '固定'}</MemoryButton>
      <MemoryButton disabled={busy} onClick={() => begin('edit')}>编辑</MemoryButton>
      <MemoryButton disabled={busy || status(item) !== '有效'} onClick={() => begin('share')}>定向发布</MemoryButton>
      {nextLayer && <MemoryButton disabled={busy || requested} onClick={() => begin('promote')}>{requested ? '已申请提升' : '申请提升'}</MemoryButton>}
      <MemoryButton variant="danger" disabled={busy || item.status === 'revoked'} onClick={() => begin('forget')}>遗忘</MemoryButton>
    </div>
    </header>
    {action && <form ref={actionForm} className="mem-action-form" onSubmit={e => { e.preventDefault(); submit() }}>
      <h4>{{ edit: '编辑', share: '发布', forget: '遗忘', promote: '申请提升' }[action]} #{item.id}{action === 'edit' && ' · 基于 v' + (editVersion ?? 0)}</h4>
      {action === 'edit' ? <>
        <MemoryField label="标题"><input value={title} disabled={busy} onChange={e => setTitle(e.target.value)} /></MemoryField>
        <MemoryField label="正文" hint="保留归属与身份；发生版本冲突时保留草稿，请刷新后核对。"><textarea required disabled={busy} value={body} onChange={e => setBody(e.target.value)} rows={7} /></MemoryField>
      </> : action === 'share' ? <>
        <MemorySelect label="授权目标" value={kind} disabled={busy} onChange={value => { setKind(value); setTarget('') }} options={[{ value: 'agent', label: '指定 Agent' }, { value: 'project', label: '指定项目' }, { value: 'session', label: '指定会话' }, { value: 'user', label: '全部 Agent（用户范围）' }]} />
        {kind !== 'user' && <MemorySelect label="目标名称" value={target} searchable disabled={busy} onChange={setTarget} options={[{ value: '', label: '请选择目标' }, ...[...names].map(([value, name]) => ({ value, label: `${name} · ${value}` }))]} />}
        <p className="mem-note">{kind === 'user' ? '所有 Agent 将获得该条目的读取授权。' : '仅向所选目标增加读取授权。'}条目的归属与层级不变。</p>
      </> : action === 'promote' ? <p className="mem-note">
        {nextLayer ? `从 ${item.layer} 提升至 ${nextLayer}。提交后进入审批队列，当前层级不变。` : '条目状态已变化，请重新核对。'}
      </p> : <p className="mem-note">
        {preview ? `匹配 ${preview.matched} 条记忆，其中用户画像 ${preview.userProfile} 条。将撤回相关授权，清除关联快照正文，阻止同指纹自动重建。`
          : busy ? '正在核对影响范围…' : '未能核对影响范围，请重试。'}
      </p>}
      {action !== 'edit' && <MemoryField label="备注 / 原因"><textarea disabled={busy} value={note} onChange={e => setNote(e.target.value)} rows={2} /></MemoryField>}
      <div className="mem-row"><MemoryButton type="submit" disabled={busy || (action === 'forget' && (!preview || preview.items[0]?.version !== item.version))
        || (action === 'promote' && !nextLayer) || (action === 'edit' && !body.trim()) || (action === 'share' && kind !== 'user' && !target)} variant={action === 'forget' ? 'danger' : 'primary'}>{busy ? (action === 'forget' && !preview ? '核对中…' : '提交中…') : action === 'forget' ? '确认遗忘此条目' : '确认提交'}</MemoryButton><MemoryButton type="button" disabled={busy}  onClick={() => setAction(null)}>取消</MemoryButton></div>
    </form>}
    {error && <p role="alert" className="mem-error">{error}</p>}{message && <p role="status" className="mem-note">{message}</p>}
    <p className="mem-body">{item.body}</p>
    <div className="mem-detail-time">
      <strong>记住于 {time(item.createdAt)}</strong>
      {occurred && <p>{occurred}</p>}
      {item.validUntil != null && <p>有效期至 {time(item.validUntil)}</p>}
      {item.expiresSoft != null && <p>软保留期至 {time(item.expiresSoft)}</p>}
    </div>
    {access && <section className="mem-note"><strong>当前 Agent 为什么能读</strong>{access.reasons.map(r => <p key={r}>{r}</p>)}<p>Agent {access.editableByAgent ? '可按自身权限编辑' : '不可自行编辑'}；你以用户管理身份操作。</p></section>}
    <MemorySources key={item.id} id={item.id} />
    <details className="mem-metadata"><summary>条目属性</summary><dl className="mem-facts">
      <dt>归属</dt><dd>{ownerNames[item.owner ?? ''] ?? item.owner ?? '未标记'}</dd>
      <dt>内容域</dt><dd>{domainNames[item.domain ?? ''] ?? item.domain ?? '未标记'}</dd>
      <dt>默认范围</dt><dd>{scopeNames[scopeKind(item, [])]}</dd>
      <dt>所属 Agent</dt><dd>{item.agentId ? agentNames.get(item.agentId) ?? item.agentId : '未绑定'}</dd>
      <dt>项目</dt><dd>{item.projectId ? projectNames.get(item.projectId) ?? item.projectId : '无项目绑定'}</dd>
      <dt>会话 / 任务</dt><dd>{item.sessionId ? sessionNames.get(item.sessionId) ?? item.sessionId : '无会话'} / {item.taskId ?? '无任务'}</dd>
      <dt>生产者</dt><dd>{item.producerAgent ? agentNames.get(item.producerAgent) ?? item.producerAgent : '未留存'}</dd>
      <dt>类别 / 保留</dt><dd>{item.scopeLabel} / {item.retention ?? '未设置'}</dd>
      <dt>来源 / 证据级别</dt><dd>{item.sourceKind ?? item.source} / {item.evidenceLevel ?? '未标记'}</dd>
      {showDiagnostics && <><dt>模型置信度</dt><dd>{item.confidence.toFixed(2)}</dd></>}
      <dt>有效期 / 软过期</dt><dd>{time(item.validUntil)} / {time(item.expiresSoft)}</dd>
      <dt>学习 / 失效时间</dt><dd>{time(item.learnedAt)} / {time(item.invalidAt)}</dd>
      <dt>更新 / 创建</dt><dd>{time(item.updatedAt)} / {time(item.createdAt)}</dd>
      <dt>取代 / 提升来源</dt><dd>{item.supersededBy ? `被 #${item.supersededBy} 取代` : '无取代'} / {item.promotedFrom ? `#${item.promotedFrom}` : '无提升来源'}</dd>
      {showDiagnostics && <><dt>最近快照选入</dt><dd>{selectedCount == null ? '快照索引未读取' : `${selectedCount} 次 · 最近最多 100 份全局启动快照`}</dd></>}
    </dl></details>
    <details className="mem-metadata" open={showDiagnostics || undefined}>
      <summary>发布授权 · {sharesAvailable ? grants.length : '未读取'}</summary>
      {!sharesAvailable && <p role="alert" className="mem-error">授权列表未读取。</p>}
      {grants.length > 0 && <p className="mem-muted">撤回仅移除对应目标的授权。</p>}
      {grants.map(s => <div className="mem-grant" key={s.id}><strong>{s.toKind === 'user' ? '全部 Agent（用户范围）' : `${s.toKind} · ${(s.toKind === 'agent' ? agentNames : s.toKind === 'project' ? projectNames : sessionNames).get(s.toRef ?? '') ?? s.toRef}`}</strong><span>{s.note}</span>{revokeId === s.id ? <div className="mem-row"><MemoryButton variant="danger" disabled={busy} onClick={() => void run(() => revokeMemoryShare(s.id), '已撤回该目标的发布授权。')}>确认撤回</MemoryButton><MemoryButton disabled={busy} onClick={() => setRevokeId(null)}>取消</MemoryButton></div> : <MemoryButton disabled={busy} onClick={() => { setAction(null); setRevokeId(s.id) }}>撤回授权</MemoryButton>}</div>)}
    </details>
    <details className="mem-metadata" open={showDiagnostics || undefined}>
      <summary>变更记录</summary>
      {auditLoading ? <p>正在读取审计…</p> : auditError ? <div className="mem-error" role="alert">{auditError}<MemoryButton onClick={() => setAuditTick(v => v + 1)}>重试</MemoryButton></div> : revisions.length ? (
        <ol className="mem-audit">{revisions.map(r => <li key={r.id}>
          <strong>{r.op}</strong>
          <span>{time(r.createdAt)} · {r.actorKind}:{r.actorId ?? '未留存'}</span>
          {showDiagnostics && <p>{r.reason || '未留存原因'}{r.turnId && ` · 执行 ${r.turnId}`}</p>}
          <details><summary>查看变更前后</summary><pre className="scrollbar-slim">{r.beforeJson || '无前版本'}</pre><pre className="scrollbar-slim">{r.afterJson || '无后版本'}</pre></details>
        </li>)}</ol>
      ) : <p className="mem-muted">暂无变更记录。</p>}
    </details>
  </aside>
}
