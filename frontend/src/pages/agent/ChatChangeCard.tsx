import { useState } from 'react'
import { FileDiff, Undo2 } from 'lucide-react'
import { acceptCodingChanges, codingDiff, codingError, undoCodingChanges, type ChatChanges, type CodingDiff } from '../../api/coding'
import { useConfirmDialog } from '../../components/useConfirmDialog'
import { Patch } from '../coding/CodingDiffPanel'
import './chatChangeCard.css'

function Counts({ additions, deletions }: { additions: number; deletions: number }) {
  return <span className="sl-changes__counts" aria-label={`新增 ${additions} 行，删除 ${deletions} 行`}>
    <span>+{additions}</span><span>-{deletions}</span>
  </span>
}

export default function ChatChangeCard({ card, refresh }: { card: ChatChanges; refresh: () => void }) {
  const [diff, setDiff] = useState<CodingDiff>()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const { confirm, dialog } = useConfirmDialog()
  const pending = card.status === 'REVIEWABLE'
  const reverted = card.status === 'REVERTED'
  const text = card.files.filter(file => !file.binary)
  const counted = text.length > 0 && text.every(file => file.additions != null && file.deletions != null)
  const added = text.reduce((sum, file) => sum + (file.additions ?? 0), 0)
  const deleted = text.reduce((sum, file) => sum + (file.deletions ?? 0), 0)
  const act = async (action: 'view' | 'apply' | 'undo') => {
    if (busy) return
    if (action === 'view' && diff) { setDiff(undefined); return }
    if (action === 'undo' && !await confirm({
      title: pending ? '撤销副本中的修改？' : '撤销已应用的修改？',
      description: pending ? '放弃本次待应用的变更，项目原文件保持不变。' :
        `将这 ${card.files.length} 个文件恢复到修改前的内容。项目内容有变化时会停止撤销。`,
      confirmLabel: '确认撤销',
    })) return
    if (action === 'apply' && (!diff || diff.truncated || !await confirm({
      title: '应用已审阅的修改？', description: `将这 ${card.files.length} 个文件的变更写入项目目录。遇到冲突将停止应用。`,
      confirmLabel: '确认应用', danger: false,
    }))) return
    setBusy(true)
    setError('')
    try {
      if (action === 'view') {
        const latest = await codingDiff(card.id)
        if (latest.artifactHash !== card.artifactHash) throw new Error('变更已更新，请重新查看。')
        setDiff(latest)
      } else if (action === 'undo') await undoCodingChanges(card)
      else await acceptCodingChanges(card.id, card.artifactHash)
    } catch (e) {
      setError(codingError(e))
      refresh()
      return
    } finally { setBusy(false) }
    if (action !== 'view') refresh()
  }
  return <section className="sl-changes" aria-label="文件变更" aria-busy={busy}>
    <header>
      <span className="sl-changes__icon"><FileDiff size={21} strokeWidth={1.8} /></span>
      <div className="sl-changes__summary">
        <strong>已编辑 {card.files.length} 个文件</strong>
        <div>{counted && <Counts additions={added} deletions={deleted} />}
          <span>{pending ? '待应用' : reverted ? '已撤销' : '已应用'}</span>
        </div>
      </div>
      <div className="sl-changes__actions">
        {card.canUndo && !reverted && <button type="button" disabled={busy} onClick={() => void act('undo')}>撤销 <Undo2 size={15} /></button>}
        <button type="button" disabled={busy} aria-expanded={!!diff} onClick={() => void act('view')}>{diff ? '收起变更' : '查看变更'}</button>
      </div>
    </header>
    <ul className="scrollbar-slim">
      {card.files.map(file => {
        const split = file.path.lastIndexOf('/') + 1
        return <li key={file.path}>
          <bdi dir="ltr" title={file.path}><span>{file.path.slice(0, split)}</span>{file.path.slice(split)}</bdi>
          {file.kind !== 'modified' && <small>{file.kind === 'added' ? '新增' : '删除'}</small>}
          {file.binary ? <small>二进制</small> : file.additions != null && file.deletions != null
            ? <Counts additions={file.additions} deletions={file.deletions} /> : <small>无行统计</small>}
        </li>
      })}
    </ul>
    {diff && <>
      <div className="sl-changes__patch scrollbar-slim" tabIndex={0}><Patch patch={diff.patch} /></div>
      {diff.truncated ? <p>预览已截断，请在 IDE 中检查完整文件后再应用。</p> : pending &&
        <footer>
          <span>{card.validationStatus === 'PASSED' ? '验证通过' : card.validationStatus === 'NOT_RUN' ? '尚未验证' : '验证未通过'}</span>
          <button type="button" disabled={busy} onClick={() => void act('apply')}>应用变更</button>
        </footer>}
    </>}
    {error && <p role="alert">{error}</p>}
    {dialog}
  </section>
}
