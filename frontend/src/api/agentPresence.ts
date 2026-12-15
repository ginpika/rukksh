import { useEffect, useState } from 'react'
import { workingAgentIds } from './client'

export function useWorkingAgents() {
  const [working, setWorking] = useState<Set<string>>()
  const [stale, setStale] = useState(false)
  useEffect(() => {
    let alive = true
    let timer: ReturnType<typeof setTimeout>
    const load = async () => {
      try {
        const ids = await workingAgentIds()
        if (alive) { setWorking(new Set(ids)); setStale(false) }
      } catch {
        if (alive) setStale(true)
      } finally {
        if (alive) timer = setTimeout(load, 2500)
      }
    }
    void load()
    return () => { alive = false; clearTimeout(timer) }
  }, [])
  return { working, stale }
}

export function presenceLabel(working: boolean | undefined, stale = false) {
  if (stale) return '状态暂不可用'
  if (working === undefined) return '状态加载中'
  return working ? '工作中' : '空闲中'
}
