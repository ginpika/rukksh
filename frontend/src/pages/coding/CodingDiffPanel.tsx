import { memo } from 'react'
import type { CodingDiff } from '../../api/coding'
import { Button } from '../../components/ui'

type Props = {
  diff: CodingDiff | null
  error: string
  loading: boolean
  busy: boolean
  onRetry: () => void
  onReview?: () => void
  onFile?: (path: string) => void
}

export const Patch = memo(function Patch({ patch }: { patch: string }) {
  return <pre className="coding-patch">{patch.split('\n').map((line, index) => {
    const style = line.startsWith('+') ? 'is-added' : line.startsWith('-') ? 'is-deleted'
      : line.startsWith('@@') ? 'is-hunk' : ''
    return <span key={index} className={style}>{line || ' '}</span>
  })}</pre>
})

export default function CodingDiffPanel({ diff, error, loading, busy, onRetry, onReview, onFile }: Props) {
  return <div className="coding-diff-view scrollbar-slim">
    {error ? <div className="coding-diff-error" role="alert">
      <p>{error}</p><Button size="sm" onClick={onRetry}>重新读取差异</Button>
    </div> : !diff ? <div className="coding-center-note">{loading ? '正在读取变更…' : '选择任务后查看代码差异'}</div> : <>
      <div className="coding-diff-heading">
        <strong>{diff.changes.length} 个文件有变更</strong><span>当前任务相对项目快照</span>
        {onReview && <Button size="sm" variant="primary" onClick={onReview}
          disabled={busy || loading || !diff.changes.length}>审阅并应用</Button>}
      </div>
      <div className="coding-change-list">{diff.changes.map(change => {
        const label = <>
          <span className={`coding-change-kind is-${change.kind}`}>{change.kind === 'added' ? 'A' : change.kind === 'deleted' ? 'D' : 'M'}</span>
          <code>{change.path}</code><small>{change.binary ? '二进制' : ''}</small>
        </>
        return onFile && change.kind !== 'deleted'
          ? <button key={change.path} onClick={() => onFile(change.path)}>{label}</button>
          : <div key={change.path}>{label}</div>
      })}</div>
      {diff.truncated && <p className="coding-preview-note">差异预览已截断，请在 IDE 逐个查看文件后再接受。</p>}
      <Patch patch={diff.patch} />
      {!diff.changes.length && <div className="coding-center-note">当前任务没有代码变更。</div>}
    </>}
  </div>
}
