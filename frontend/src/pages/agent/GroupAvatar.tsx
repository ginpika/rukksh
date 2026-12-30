import { UsersRound } from 'lucide-react'
import { defaultAgentAvatar, type AvatarDirection } from '../../components/defaultAgentAvatar'
import type { GroupMemberBrief } from '../../api/groups'

export default function GroupAvatar({
  members,
  size = 'md',
  direction,
}: {
  members: GroupMemberBrief[]
  size?: 'sm' | 'md'
  direction?: AvatarDirection
}) {
  const sample = members.slice(0, 4)
  if (sample.length === 0) {
    return (
      <span className={`sl-group-avatar sl-group-avatar--${size} is-empty`} aria-hidden="true">
        <UsersRound size={size === 'sm' ? 15 : 17} />
      </span>
    )
  }
  return (
    <span
      className={`sl-group-avatar sl-group-avatar--${size} is-count-${sample.length}`}
      aria-hidden="true"
    >
      {sample.map(m => (
        <span key={m.id} className="sl-group-avatar__cell">
          <img src={m.avatar || defaultAgentAvatar(m.id, direction)} alt="" draggable={false} />
        </span>
      ))}
    </span>
  )
}
