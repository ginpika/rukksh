import { useState } from 'react'
import { Folder } from 'lucide-react'
import { ApiError, type MaPeer } from '../../api/client'
import PeerAvatar from '../../components/PeerAvatar'
import { Select } from '../../components/Select'
import SessionDialog from './SessionDialog'

type Props = {
  projectName: string
  peers: MaPeer[]
  loading: boolean
  failed: boolean
  agentId: string
  agentName: string
  existing: boolean
  running: boolean
  onChange: (id: string) => Promise<void>
  onClose: () => void
}

export default function ProjectAgentDialog({ projectName, peers, loading, failed, agentId, agentName,
  existing, running, onChange, onClose }: Props) {
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState('')
  const change = async (id: string) => {
    if (running || saving || id === agentId) return
    setSaving(true)
    setError('')
    try {
      await onChange(id)
    } catch (e) {
      setError(e instanceof ApiError && e.status === 409 ? '正在回复，结束后可切换 Agent。' : '切换失败，请稍后重试。')
    } finally { setSaving(false) }
  }
  return <SessionDialog className="project-agent" label="切换 Agent" busy={saving} onClose={onClose}>
    <h2><Folder size={18} aria-hidden="true" />{projectName}</h2>
    <p id="project-agent-hint" role="status">{error || (saving ? '正在切换…' : loading ? '正在读取 Agent…'
      : failed || !peers.length ? '暂时无法读取 Agent 列表。' : running ? '正在回复，结束后可切换 Agent。'
      : existing ? '切换会保留聊天记录，结束当前任务段并清除跨会话授权。' : '所选 Agent 将回复这次新对话。')}</p>
    <div className="session-row">
      <span>Agent</span>
      <Select label="Agent" className="session-select" value={agentId} placeholder={agentName}
        ariaDescribedBy="project-agent-hint"
        disabled={running || saving || loading || !peers.length}
        searchable={peers.length > 6} searchPlaceholder="搜索 Agent…" onChange={id => void change(id)}
        options={peers.map(peer => ({
          value: peer.id, label: peer.name, description: peer.role || undefined,
          icon: <PeerAvatar agentId={peer.id} name={peer.name} avatar={peer.avatar} size="h-5 w-5" />,
        }))} />
    </div>
  </SessionDialog>
}
