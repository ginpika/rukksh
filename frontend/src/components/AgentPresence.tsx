import { presenceLabel } from '../api/agentPresence'
import PeerAvatar from './PeerAvatar'

const AGENT_WORKING_COLOR = '#3b82f6'

export function AgentAvatar({ agentId, name, avatar, working, stale = false, size = 'h-12 w-12', textClass = 'text-md' }: {
  agentId: string; name: string; avatar?: string | null; working?: boolean; stale?: boolean; size?: string; textClass?: string
}) {
  const label = presenceLabel(working, stale)
  const color = stale || working === undefined ? 'var(--c-faint)' : working ? AGENT_WORKING_COLOR : '#22c55e'
  return <span className="relative inline-flex shrink-0" title={label}>
    <PeerAvatar agentId={agentId} name={name} avatar={avatar} size={size} textClass={textClass} bordered={false} />
    <span aria-label={label} role="img" className="absolute -bottom-0.5 -right-0.5 h-3.5 w-3.5 rounded-full"
      style={{ background: color, boxShadow: '0 0 0 2px var(--ui-card-fill, var(--c-bg))' }} />
  </span>
}
