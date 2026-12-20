import { BotEngine, COLORS, EXPRESSIONS, SHAPES, type ExpressionId, type Look } from '@meowsora/bloub'
import { CORE_AGENT_ID } from '../api/agentRuntime'
import { getSiteSettings, siteIconHref } from '../site/siteStore'
import { hashId } from './graphLayout'

// Bloub flat (MIT), see /licenses/bloub.txt. Keep this order stable across upgrades.
const colors = ['red', 'orange', 'amber', 'green', 'turquoise', 'blue', 'purple', 'pink']
  .map(id => COLORS.find(c => c.id === id)!.hex)
const shapes = ['circle', 'pebble', 'squircle', 'capsule', 'triangle', 'hexagon', 'cloud',
  'droplet', 'square', 'diamond', 'pentagon', 'ghost', 'jellyfish', 'octopus']
  .map(id => SHAPES.find(s => s.id === id)!)
const faces: ExpressionId[] = ['attentive', 'curious', 'happy', 'surprised']
const variants = new Map<string, string>()

export type AvatarDirection = 'front' | 'right'
export const restingLook: Record<AvatarDirection, Look> = {
  front: { yaw: 0, pitch: 0, mix: 1, spin: 0, wander: 0 },
  right: { yaw: 20, pitch: 0, mix: 1, spin: 0, wander: 0 },
}

/** The random UUID determines the same identity in static images and live avatars. */
export function agentAppearance(agentId: string) {
  const index = hashId(agentId) % (colors.length * shapes.length * faces.length)
  const pose = Math.floor(index / colors.length)
  return { index, color: colors[index % colors.length], shape: shapes[pose % shapes.length],
    expression: faces[Math.floor(pose / shapes.length)] }
}

export function defaultAgentAvatar(agentId: string, direction?: AvatarDirection): string {
  if (agentId === CORE_AGENT_ID) return siteIconHref(getSiteSettings())
  const { index, color, shape, expression } = agentAppearance(agentId)
  const key = `${index}:${direction ?? 'preset'}`
  const cached = variants.get(key)
  if (cached) return cached
  const face = EXPRESSIONS.find(e => e.id === expression)
  const engine = new BotEngine(100, 'idle', shape.radii, face)
  if (direction) engine.setLook(restingLook[direction], 0, 0)
  const frame = engine.sample(0)
  const eyes = frame.eyes.map(eye => `<path d="${eye.d}" transform="${eye.matrix}"/>`).join('')
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="128" height="128" viewBox="-116 -116 232 232"><path fill="${color}" d="${frame.bodyPath}"/><g fill="white">${eyes}</g></svg>`
  const src = 'data:image/svg+xml,' + encodeURIComponent(svg)
  variants.set(key, src)
  return src
}
