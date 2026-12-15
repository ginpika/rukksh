import { useState } from 'react'
import { ArrowUpRight, CheckCircle2, CircleHelp, CirclePause } from 'lucide-react'
import { approvalLabels, replyToWork } from '../../api/projectWork'
import type { useProjectNotices } from './useProjectNotices'
import UserQuestionCard from '../../components/UserQuestionCard'
import { codingHref } from '../coding/navigation'
import { todoError } from '../todo/format'
import { workProjectsHref } from '../todo/workRoutes'
import './projectNotice.css'

const answerLabels: Record<string, string> = { approve: '已同意', redirect: '已调整方向', end: '已结束目标' }

export default function ProjectNotice({ session, messageId, notices }: {
  session: string; messageId: number; notices: ReturnType<typeof useProjectNotices>
}) {
  const [error, setError] = useState('')
  const [receipt, setReceipt] = useState('')
  const card = notices.data?.get(messageId)
  if (notices.error) return <button type="button" className="text-muted" onClick={notices.refresh}>项目消息读取失败，重试</button>
  if (!card) return <small className="text-muted">{notices.loading ? '正在读取项目进展…' : '这条项目消息已不可用'}</small>
  const { project, projectId, report, decision } = card
  const Icon = report.delivered ? CheckCircle2 : decision ? CircleHelp : CirclePause
  const customContinues = decision?.kind === 'next' || decision?.kind === 'clarify'
  const send = async (action: 'approve' | 'redirect' | 'end', note?: string) => {
    setError('')
    try {
      const goal = await replyToWork(session, card, action, note)
      setReceipt(goal.phase === 'done' ? '目标已结束' : goal.busy ? '已收到答复，正在推进' : '答复已记录，可在项目看板查看进展')
    } catch (e) { setError(todoError(e)) }
    finally { notices.refresh() }
  }
  return <article className="project-notice" aria-label="项目进展">
    <header><Icon size={17} /><strong>{project}</strong>
      <a href={workProjectsHref(projectId)}>项目看板 <ArrowUpRight size={14} /></a>
    </header>
    <small>目标 · {card.objective}</small>
    <h4>{report.delivered && '已交付 · '}{report.title}</h4>
    {report.summary && <p>{report.summary}</p>}
    {(report.criteria || report.review || report.plan || report.evidence) && <details>
      <summary>{report.delivered || report.review ? '验收与依据' : '计划与验收标准'}</summary>
      {report.plan && <ol>{report.plan.split('\n').map((line, index) => <li key={index}>{line}</li>)}</ol>}
      {report.criteria && <p>验收标准 · {report.criteria}</p>}
      {report.review && <p>审阅意见 · {report.review}</p>}
      {report.evidence && <small>{report.evidence}</small>}
    </details>}
    {report.repositoryId && report.runId && <a href={codingHref({ projectId: report.repositoryId, globalProjectId: projectId, runId: report.runId })}>
      在 IDE 查看变更 <ArrowUpRight size={14} /></a>}
    {decision && (card.active && !receipt ? <>
      <UserQuestionCard key={decision.id} active question={{ question: decision.question, options: [
        { label: approvalLabels[decision.kind] ?? '采纳建议', description: decision.recommendation },
        { label: '结束目标', description: '停止推进，保留已有成果。' },
      ] }} maxLength={1200} customLabel={customContinues ? '按我的答复继续' : '调整方向，重新规划'}
        onOption={index => send(index === 0 ? 'approve' : 'end')}
        onAnswer={text => send(customContinues ? 'approve' : 'redirect', text)}
        submitLabel="确认决定" />
      <small>确认后将立即尝试推进一个阶段，即使心跳未开启。结束目标后停止。{decision.kind === 'apply' && '只有选择批准才会应用此版本。'}</small>
    </> : <div className="project-notice__answered">
      <p>{decision.question}</p>
      <strong>{decision.answer ? answerLabels[decision.answer] : receipt || '请在项目看板确认当前状态'}</strong>
      {decision.note && <p>{decision.note}</p>}
    </div>)}
    {error && <p role="alert">{error}</p>}
    {receipt && decision?.answer && <small role="status">{receipt}</small>}
  </article>
}
