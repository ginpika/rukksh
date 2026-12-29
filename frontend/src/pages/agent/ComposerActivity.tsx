import { useEffect, useRef, useState, type ReactNode } from 'react'
import type { LiveChat } from '../../components/chatLive'
import { currentActivity, type ActivityCopy } from './toolActivity'

function ActivityLabel({ agentName, copy }: { agentName: string; copy: ActivityCopy }) {
  // The key changes with the displayed activity, so token deltas never reroll the copy.
  const [playful] = useState(() => Math.random() < 0.33)
  return <span>
    {agentName} {copy[playful ? 1 : 0]}
    <span className="sl-chat__activity-dots" aria-hidden="true"><span>.</span><span>.</span><span>.</span></span>
  </span>
}

export default function ComposerActivity({ agentName, avatar, live }: {
  agentName: string
  avatar: ReactNode
  live: LiveChat | null
}) {
  const activity = currentActivity(live)
  // Keep the last label mounted while the region fades out.
  const [lastActivity, setLastActivity] = useState(activity)
  if (activity && activity.key !== lastActivity?.key) setLastActivity(activity)

  const region = useRef<HTMLDivElement>(null)
  const displayed = activity ?? lastActivity
  const exiting = !activity && displayed !== null
  useEffect(() => {
    if (!exiting) return
    let cancelled = false
    const animations = region.current?.getAnimations() ?? []
    void Promise.allSettled(animations.map(animation => animation.finished)).then(() => {
      if (!cancelled) setLastActivity(null)
    })
    return () => { cancelled = true }
  }, [exiting])

  return <div ref={region} className="sl-chat__activity" data-visible={activity ? '' : undefined} role="status" aria-atomic="true">
    {displayed && <div className="sl-chat__activity-clip" aria-hidden={exiting || undefined}>
      <div className="sl-chat__activity-row">
        {avatar}
        <ActivityLabel key={displayed.key} agentName={agentName} copy={displayed.copy} />
      </div>
    </div>}
  </div>
}
