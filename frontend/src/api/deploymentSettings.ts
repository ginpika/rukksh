import { requestJson } from './client'

export type DeploymentSetting = {
  key: string
  group: string
  label: string
  hint: string
  type: 'text' | 'boolean' | 'integer' | 'decimal' | 'url' | 'proxy' | 'choice' | 'timezone' | 'cookie'
  choices: string[]
  min: number | null
  max: number | null
  active: string | null
  saved: string | null
  fallback: string | null
  source: 'launcher' | 'external' | 'saved' | 'default'
  editable: boolean
  resettable: boolean
  pendingRestart: boolean
}

export type DeploymentChanges = Record<string, string | null>

const path = '/api/settings/deployment'

export function loadDeploymentSettings(): Promise<DeploymentSetting[]> {
  return requestJson(path)
}

export function saveDeploymentSettings(changes: DeploymentChanges): Promise<DeploymentSetting[]> {
  return requestJson(path, { method: 'PUT', body: JSON.stringify(changes) })
}
