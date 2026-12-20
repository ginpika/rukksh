import { defaultAgentAvatar } from './defaultAgentAvatar'

/** 上传图片优先。尚无 ID 的新建草稿或历史消息才用首字占位。 */
export default function PeerAvatar({
  agentId,
  name,
  avatar,
  size = 'h-9 w-9',
  textClass = 'text-[13px]',
  className = '',
  bordered = true,
}: {
  agentId: string | null | undefined
  name: string
  avatar?: string | null
  /** 尺寸类（如 h-9 w-9 / h-20 w-20） */
  size?: string
  /** 兜底首字的字号类 */
  textClass?: string
  className?: string
  /** 是否带描边环（画布等「不用描边」的场景可关掉，只留图本身） */
  bordered?: boolean
}) {
  if (!avatar && agentId) {
    return <img src={defaultAgentAvatar(agentId)} alt="" aria-hidden="true"
      className={`${size} shrink-0 object-contain ${className}`} />
  }
  const trimmed = name.trim()
  const ring = bordered ? ' border border-line' : ''
  if (avatar) {
    return (
      <img
        src={avatar}
        alt={name}
        className={`${size} shrink-0 rounded-full object-cover${ring} ${className}`}
      />
    )
  }
  return (
    <span
      aria-hidden="true"
      className={`${size} ${textClass} flex shrink-0 items-center justify-center rounded-full bg-fg/[0.06] font-semibold text-muted${ring} ${className}`}
    >
      {trimmed ? trimmed[0].toUpperCase() : '?'}
    </span>
  )
}
