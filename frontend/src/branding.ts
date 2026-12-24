import raw from '../../branding.json'

export const BRAND = {
  name: raw.displayName,
  backendContainer: `${raw.slug}-backend`,
} as const
