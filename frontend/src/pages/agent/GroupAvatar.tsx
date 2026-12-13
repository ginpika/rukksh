import { UsersRound } from 'lucide-react'
import type { GroupMemberBrief } from '../../api/groups'

export default function GroupAvatar({
  members,
  size = 'md',
}: {
  members: GroupMemberBrief[]
  size?: 'sm' | 'md'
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
          {m.avatar ? (
            <img src={m.avatar} alt="" />
          ) : (
            <span>{(m.name.trim()[0] || '?').toUpperCase()}</span>
          )}
        </span>
      ))}
    </span>
  )
}
