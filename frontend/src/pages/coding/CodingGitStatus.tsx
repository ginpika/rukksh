import { useEffect, useState } from 'react'
import { codingProjectGit, type ProjectGit } from '../../api/coding'
import { AppIcon } from '../../components/AppIcon'

function describe(info: ProjectGit | null | undefined) {
  if (info === undefined) return '正在读取 Git 信息…'
  if (info?.state === 'NONE') return '非 Git 仓库'
  if (info?.state === 'MISSING') return '未安装 Git'
  if (info?.state !== 'OK') return 'Git 信息不可用'
  return [info.branch || '分离 HEAD', info.commit || '暂无提交', info.upstream].filter(Boolean).join(' · ')
}

export default function CodingGitStatus({ projectId, enabled, revision }: {
  projectId: string
  enabled: boolean
  revision: number
}) {
  const [info, setInfo] = useState<ProjectGit | null>()
  const [refresh, setRefresh] = useState(0)
  useEffect(() => {
    if (!enabled) return
    let disposed = false
    let pending = false
    const load = async () => {
      if (pending || document.hidden) return
      pending = true
      const value = await codingProjectGit(projectId).catch(() => null)
      if (!disposed) setInfo(value)
      pending = false
    }
    void load()
    const timer = window.setInterval(load, 30000)
    document.addEventListener('visibilitychange', load)
    return () => {
      disposed = true
      window.clearInterval(timer)
      document.removeEventListener('visibilitychange', load)
    }
  }, [projectId, enabled, revision, refresh])

  const label = describe(enabled ? info : null)
  return (
    <button type="button" className="coding-git-status" disabled={!enabled}
      title={enabled ? `工作区 Git · ${label}（点击刷新）` : label}
      aria-label={enabled ? `刷新工作区 Git 信息，${label}` : label}
      onClick={() => setRefresh(value => value + 1)}>
      <AppIcon name="branch" size={14} />
      <span>{label}</span>
    </button>
  )
}
