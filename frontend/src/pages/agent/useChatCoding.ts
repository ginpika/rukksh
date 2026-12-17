import { useEffect, useMemo, useState } from 'react'
import { chatChanges, codingProgress, type ChatChanges, type CodingProgress } from '../../api/coding'
import { ACTIVE } from '../coding/state'

type Feed = { chat: string; member: string; cards: ChatChanges[]; progress?: CodingProgress }

// A worker may finish after the assistant's last token. Only settled artifacts belong under replies.
export function useChatCoding(member: string, chat: string | undefined, busy: boolean, lastMessage?: number) {
  const [feed, setFeed] = useState<Feed>()
  const [revision, setRevision] = useState(0)
  useEffect(() => {
    if (!chat) return
    const controller = new AbortController()
    const { signal } = controller
    let timer: number | undefined
    let previous = ''
    let retries = 0
    const check = async () => {
      try {
        const rows = await codingProgress(member, chat, signal)
        if (signal.aborted || !Array.isArray(rows)) return
        const version = JSON.stringify(rows)
        if (version !== previous) {
          const cards = rows.length ? await chatChanges(member, chat, signal) : []
          if (signal.aborted || !Array.isArray(cards)) return
          const progress = rows.find(row => ACTIVE.has(row.status)) ?? rows.find(row =>
            ['PAUSED', 'INTERRUPTED', 'FAILED', 'UNDO_UNKNOWN'].includes(row.status)
            || (row.status === 'REVIEWABLE' && row.mode !== 'PLAN' && !cards.some(c => c.id === row.id)))
          setFeed({ member, chat, cards, progress })
          previous = version
        }
        retries = 0
        if (!busy && !rows.some(row => ACTIVE.has(row.status))) return
      } catch {
        if (signal.aborted || ++retries > 2) return
      }
      timer = window.setTimeout(check, 2500)
    }
    void check()
    return () => { controller.abort(); window.clearTimeout(timer) }
  }, [member, chat, busy, lastMessage, revision])

  const current = feed?.chat === chat && feed?.member === member ? feed : undefined
  const byReply = useMemo(() => {
    const map = new Map<number, ChatChanges[]>()
    for (const card of current?.cards ?? []) {
      if (!card.files.length) continue
      const rows = map.get(card.messageId) ?? []
      rows.push(card)
      map.set(card.messageId, rows)
    }
    return map
  }, [current])
  const layout = current?.cards.map(c => c.id + c.artifactHash + c.status).join()
  return { byReply, layout, progress: current?.progress, refresh: () => setRevision(value => value + 1) }
}
