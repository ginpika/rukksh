import { useEffect, useState } from 'react'
import { codingProgress, type CodingProgress } from '../../api/coding'
import { AppIcon } from '../../components/AppIcon'
import { ACTIVE, codingStatus } from '../coding/state'

/** The coding worker can outlive the chat turn. Follow its saved id even after a reload. */
export default function ChatCodingProgress({ member, chat, busy, onOpen }: {
  member: string; chat: string; busy: boolean; onOpen: (project: string, run: string) => void
}) {
  const [item, setItem] = useState<CodingProgress>()
  useEffect(() => {
    const controller = new AbortController()
    let timer: number | undefined
    const refresh = async () => {
      let running = busy
      try {
        const [next] = await codingProgress(member, chat, controller.signal)
        if (controller.signal.aborted) return
        setItem(next)
        if (next) running ||= ACTIVE.has(next.status)
      } catch { /* Coding may be disabled on this server. */ }
      if (!controller.signal.aborted && running) timer = window.setTimeout(refresh, 3000)
    }
    void refresh()
    return () => { controller.abort(); window.clearTimeout(timer) }
  }, [member, chat, busy])
  if (!item) return null
  return <button type="button" className="sl-code-progress" onClick={() => onOpen(item.repositoryId, item.id)}>
    <AppIcon name="code" size={15} /> 编程 · {codingStatus(item)}
    <AppIcon name="chevron-right" size={14} />
  </button>
}
