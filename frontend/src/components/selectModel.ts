import type { ReactNode } from 'react'

export type SelectOption = {
  value: string
  label: string
  description?: string
  group?: string
  disabled?: boolean
  icon?: ReactNode
}

export function filterSelectOptions(options: SelectOption[], query: string) {
  const needle = query.trim().toLocaleLowerCase()
  return options.filter(o =>
    !needle || `${o.label} ${o.value} ${o.description ?? ''}`.toLocaleLowerCase().includes(needle),
  )
}

export function nextSelectValue(options: SelectOption[], value: string, key: string) {
  options = options.filter(option => !option.disabled)
  if (!options.length) return ''
  if (key === 'Home') return options[0].value
  if (key === 'End') return options[options.length - 1].value
  const index = options.findIndex(o => o.value === value)
  if (index < 0) return key === 'ArrowUp' ? options[options.length - 1].value : options[0].value
  return options[(index + (key === 'ArrowDown' ? 1 : -1) + options.length) % options.length].value
}

export function findTypeaheadOption(options: SelectOption[], query: string, currentValue: string) {
  const needle = query.trim().toLocaleLowerCase()
  if (!needle) return null
  const enabled = options.filter(option => !option.disabled)
  if (!enabled.length) return null
  const start = Math.max(0, enabled.findIndex(option => option.value === currentValue))
  const ordered = needle.length === 1
    ? [...enabled.slice(start + 1), ...enabled.slice(0, start + 1)]
    : [...enabled.slice(start), ...enabled.slice(0, start)]
  return (
    ordered.find(option => option.label.toLocaleLowerCase().startsWith(needle))
    ?? ordered.find(option => option.label.toLocaleLowerCase().includes(needle))
    ?? null
  )
}

export function selectPosition(
  rect: { left: number; width: number; top: number; bottom: number },
  viewport: { width: number; height: number },
  minWidth = 180,
  align: 'start' | 'end' = 'start',
) {
  const width = Math.max(0, Math.min(Math.max(rect.width, minWidth), viewport.width - 16))
  const lower = Math.max(8, Math.min(rect.bottom + 6, viewport.height - 8))
  const upper = Math.max(8, Math.min(rect.top - 6, viewport.height - 8))
  const below = Math.max(0, viewport.height - lower - 8)
  const above = Math.max(0, upper - 8)
  const flip = below < 220 && above > below
  const desiredLeft = align === 'end' ? rect.left + rect.width - width : rect.left
  return {
    left: Math.max(8, Math.min(desiredLeft, viewport.width - width - 8)),
    top: flip ? upper : lower,
    width,
    maxHeight: Math.min(320, flip ? above : below),
    above: flip,
  }
}
