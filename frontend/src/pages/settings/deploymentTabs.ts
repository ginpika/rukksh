import type { SettingsTab } from './SettingsTabs'

export const deploymentTabs = [
  { id: 'settings-deployment', text: '部署', icon: 'cloud', groups: ['server', 'browser', 'terminal'] },
  { id: 'settings-coding', text: '编程 Agent', icon: 'code', groups: ['coding'] },
  { id: 'settings-context', text: '上下文', icon: 'workspace', groups: ['context'] },
  { id: 'settings-memory', text: '记忆', icon: 'memory', groups: ['memory'] },
] satisfies (Omit<SettingsTab, 'group'> & { groups: string[] })[]
