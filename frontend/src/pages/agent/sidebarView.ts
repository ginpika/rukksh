import type { Project, SessionItem } from '../../api/client'
import { interactionTime } from './homeSearchModel'

export type SidebarView = 'agent' | 'agent-minimal' | 'project'

export const SIDEBAR_VIEW_KEY = 'rukksh.sidebar.view'

type StorageLike = Pick<Storage, 'getItem' | 'setItem'>

function defaultStorage(): StorageLike | null {
  try {
    return typeof window !== 'undefined' ? window.localStorage : null
  } catch {
    return null
  }
}

export function readSidebarView(storage: StorageLike | null = defaultStorage()): SidebarView {
  try {
    const raw = storage?.getItem(SIDEBAR_VIEW_KEY)
    if (raw === 'project' || raw === 'agent-minimal') return raw
    return 'agent'
  } catch {
    return 'agent'
  }
}

export function writeSidebarView(view: SidebarView, storage: StorageLike | null = defaultStorage()): void {
  try {
    storage?.setItem(SIDEBAR_VIEW_KEY, view)
  } catch {
    /* ignore restricted Web Storage */
  }
}

/** Active projects stay visible in the sidebar; keep an archived project visible only while selected. */
export function visibleSidebarProjects(projects: Project[], activeProjectId?: string | null): Project[] {
  return projects.filter(project =>
    !project.status || project.status === 'active' || (activeProjectId != null && project.id === activeProjectId),
  )
}

/** Exclude archived sessions from the active sidebar lists. */
export function activeSidebarSessions(sessions: SessionItem[]): SessionItem[] {
  return sessions.filter(session => !session.archived)
}

/** Pinned active sessions, ordered by most recently pinned then latest interaction. */
export function pinnedSidebarSessions(sessions: SessionItem[]): SessionItem[] {
  return activeSidebarSessions(sessions)
    .filter(session => Boolean(session.pinned))
    .sort((a, b) => (b.pinnedAt ?? 0) - (a.pinnedAt ?? 0) || interactionTime(b) - interactionTime(a))
}

/** Unpinned active sessions for the Recent section, newest interaction first. */
export function recentSidebarSessions(sessions: SessionItem[]): SessionItem[] {
  return activeSidebarSessions(sessions)
    .filter(session => !session.pinned)
    .sort((a, b) => interactionTime(b) - interactionTime(a))
}

/** Group active sessions by projectId, sorted by most recent interaction time descending. */
export function sessionsByProject(sessions: SessionItem[]): Map<string, SessionItem[]> {
  const sorted = activeSidebarSessions(sessions).sort((a, b) => interactionTime(b) - interactionTime(a))
  const grouped = new Map<string, SessionItem[]>()
  for (const session of sorted) {
    if (!session.projectId) continue
    const list = grouped.get(session.projectId)
    if (list) list.push(session)
    else grouped.set(session.projectId, [session])
  }
  return grouped
}
