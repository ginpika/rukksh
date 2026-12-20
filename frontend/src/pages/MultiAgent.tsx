import { useEffect, useState } from 'react'
import { ApiError, listMaPeers, type MaPeer } from '../api/client'
import { useWorkingAgents } from '../api/agentPresence'
import { sortAgentPeers } from '../api/agentRuntime'
import { AgentAvatar } from '../components/AgentPresence'
import { AppIcon } from '../components/AppIcon'
import PageBoundary from '../components/PageBoundary'
import Toast from '../components/Toast'
import './multiAgent.css'

function errorMessage(error: unknown): string {
  if (error instanceof ApiError) {
    const body = error.body.trim()
    if (!body) return `请求失败（${error.status}）`
    try {
      const parsed = JSON.parse(body) as { message?: string } | null
      return parsed?.message || body
    } catch {
      return body
    }
  }
  return error instanceof Error ? error.message : String(error)
}

function MemberCard({ peer, working, stale }: {
  peer: MaPeer
  working?: boolean
  stale: boolean
}) {
  return (
    <a className="agent-roster__card" href={`#/multi-agent/${encodeURIComponent(peer.id)}`}>
      <span className="agent-roster__avatar">
        <AgentAvatar agentId={peer.id} name={peer.name} avatar={peer.avatar} size="h-14 w-14" textClass="text-lg" working={working} stale={stale} />
      </span>
      <span className="agent-roster__name" title={peer.name}>{peer.name}</span>
    </a>
  )
}

export default function MultiAgent() {
  const [peers, setPeers] = useState<MaPeer[]>([])
  const [loadState, setLoadState] = useState<'loading' | 'ready' | 'error'>('loading')
  const [toast, setToast] = useState<string | null>(null)
  const { working, stale } = useWorkingAgents()

  useEffect(() => {
    let active = true
    void listMaPeers().then((rows) => {
      if (!active) return
      setPeers(sortAgentPeers(rows))
      setLoadState('ready')
    }).catch((error: unknown) => {
      if (!active) return
      setLoadState('error')
      setToast(errorMessage(error))
    })
    return () => { active = false }
  }, [])

  return (
    <div className="agent-roster">
      <p className="agent-roster__count" role="status">
        {loadState === 'loading' ? '正在加载成员…' : loadState === 'error' ? '暂时无法加载成员' : `${peers.length} 位成员`}
      </p>
      {loadState !== 'loading' && (
        <PageBoundary>
          <ul className="agent-roster__grid" role="list">
            {peers.map((peer) => (
              <li key={peer.id}>
                <MemberCard
                  peer={peer}
                  working={working?.has(peer.id)}
                  stale={stale}
                />
              </li>
            ))}
            <li>
              <a className="agent-roster__card agent-roster__card--new" href="#/multi-agent/new">
                <span className="agent-roster__new-icon" aria-hidden="true">
                  <AppIcon name="plus" size={22} />
                </span>
                <span className="agent-roster__name">新建成员</span>
              </a>
            </li>
          </ul>
        </PageBoundary>
      )}
      <Toast message={toast} kind="error" onClose={() => setToast(null)} />
    </div>
  )
}
