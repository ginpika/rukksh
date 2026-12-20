import { memo, useEffect, useMemo, useState, useSyncExternalStore } from 'react'
import { BloubBot, type ExpressionId, type StateId } from '@meowsora/bloub'
import { CORE_AGENT_ID } from '../api/agentRuntime'
import { agentAppearance, defaultAgentAvatar, restingLook, type AvatarDirection } from './defaultAgentAvatar'
import { useExpression } from './agentExpressions'
import './liveAgentAvatar.css'

export type AvatarActivity = 'idle' | 'thinking' | 'working' | 'speaking' | 'waiting' | 'notify'
type Props = {
  agentId: string
  scope: string | null
  avatar?: string | null
  activity?: AvatarActivity
  size: number
  className?: string
  animateIdle?: boolean
  direction?: AvatarDirection
}

const reducedMotion = typeof window === 'undefined' ? null : window.matchMedia('(prefers-reduced-motion: reduce)')
function subscribeMotion(listener: () => void) {
  reducedMotion?.addEventListener('change', listener)
  return () => reducedMotion?.removeEventListener('change', listener)
}
const prefersStill = () => reducedMotion?.matches ?? true

// Bloub's built-in follow stays left of center. Aim relative to this avatar instead.
function useAvatarGaze(direction: AvatarDirection | undefined, track: boolean) {
  const gaze = useMemo(() => {
    if (!direction) return null
    const rest = restingLook[direction]
    if (!track) return { sample: () => rest }
    let face: HTMLSpanElement | null = null
    let pointer: { x: number; y: number; at: number } | null = null
    let current = rest
    let lastTime = 0
    return {
      ref(element: HTMLSpanElement | null) { face = element },
      move(event: PointerEvent) {
        if (event.pointerType !== 'touch') pointer = { x: event.clientX, y: event.clientY, at: performance.now() }
      },
      reset() { pointer = null },
      sample(time: number) {
        let target = rest
        if (pointer && face && performance.now() - pointer.at < 2000) {
          const box = face.getBoundingClientRect()
          const dx = pointer.x - box.left - box.width / 2
          const dy = pointer.y - box.top - box.height / 2
          target = { ...rest, yaw: 26 * Math.tanh(dx / 210), pitch: -14 * Math.tanh(dy / 200) }
        }
        if (time < lastTime) current = rest
        const blend = 1 - Math.exp(-Math.max(0, time - lastTime) / 0.09)
        lastTime = time
        current = { ...rest, yaw: current.yaw + (target.yaw - current.yaw) * blend,
          pitch: current.pitch + (target.pitch - current.pitch) * blend }
        return current
      },
    }
  }, [direction, track])
  useEffect(() => {
    if (!gaze?.move || !gaze.reset) return
    const { move, reset } = gaze
    window.addEventListener('pointermove', move)
    document.addEventListener('pointerleave', reset)
    window.addEventListener('blur', reset)
    return () => {
      window.removeEventListener('pointermove', move)
      document.removeEventListener('pointerleave', reset)
      window.removeEventListener('blur', reset)
    }
  }, [gaze])
  return gaze
}

/** Only mounted at live conversation surfaces. History and pickers use the static PeerAvatar. */
export default memo(function LiveAgentAvatar({
  agentId, avatar, scope, size, activity = 'idle', className = '', animateIdle = false, direction,
}: Props) {
  const reaction = useExpression(scope, agentId)
  const still = useSyncExternalStore(subscribeMotion, prefersStill, () => true)
  const [hover, setHover] = useState(false)
  const { shape, color, expression: baseline } = agentAppearance(agentId)
  const photo = avatar || (agentId === CORE_AGENT_ID ? defaultAgentAvatar(agentId) : null)
  const expression: ExpressionId = reaction && reaction !== 'wide' ? reaction
    : activity === 'working' ? 'attentive' : activity === 'waiting' ? 'curious' : baseline
  const state: StateId = reaction === 'wide' ? 'wide' : reaction ? 'idle'
    : activity === 'thinking' || activity === 'notify' ? activity : 'idle'
  const animate = !!reaction || activity !== 'idle' || (!photo && (animateIdle || hover))
  const badge = !!photo
  const resting = !reaction && state === 'idle'
  const track = animate && resting && !still && (animateIdle || hover)
  const gaze = useAvatarGaze(resting ? direction : undefined, track)
  return <span className={`live-avatar ${className}`} aria-hidden="true"
    data-activity={activity} data-expression={reaction} data-state={state}
    data-shape={shape.id} data-color={color}
    style={{ width: size, height: size }}
    onPointerEnter={event => { if (event.pointerType !== 'touch') setHover(true) }}
    onPointerLeave={() => setHover(false)}>
    {(!animate || badge) && <img src={photo || defaultAgentAvatar(agentId, direction)} alt=""
      className={photo ? 'is-photo' : undefined} />}
    {animate && <span ref={gaze?.ref} className={badge ? 'live-avatar__face is-badge' : 'live-avatar__face'}>
      <BloubBot key={still ? `${state}:${expression}` : `${scope}:${agentId}`} shape={shape.id} color={color}
        size={badge ? Math.round(size * .64) : size} state={state} expression={expression}
        gaze={gaze?.sample} follow={track && !direction}
        fps={24} frozenAt={still ? 1 : undefined} />
    </span>}
  </span>
})
