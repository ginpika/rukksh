import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import {
  Archive,
  Check,
  ChevronRight,
  Folder,
  FolderInput,
  FolderMinus,
  FolderPlus,
  Pencil,
  Pin,
  PinOff,
  Trash2,
} from 'lucide-react'
import type { Project, SessionItem } from '../../api/client'

type Props = {
  session: SessionItem
  x: number
  y: number
  narrow: boolean
  running: boolean
  busy: boolean
  projects: Project[]
  onTogglePin: () => void
  onRename: () => void
  onMoveToProject: (projectId: string) => void
  onCreateProject: () => void
  onRemoveFromProject: () => void
  onArchive: () => void
  onDelete: () => void
  onClose: () => void
}

const VIEWPORT_MARGIN = 8

export default function ProjectSessionMenu({
  session,
  x,
  y,
  narrow,
  running,
  busy,
  projects,
  onTogglePin,
  onRename,
  onMoveToProject,
  onCreateProject,
  onRemoveFromProject,
  onArchive,
  onDelete,
  onClose,
}: Props) {
  const menuRef = useRef<HTMLDivElement>(null)
  const subRef = useRef<HTMLDivElement>(null)
  const moveTriggerRef = useRef<HTMLButtonElement>(null)
  const closeSubTimer = useRef<number | undefined>(undefined)

  const [pos, setPos] = useState<{ left: number; top: number; ready: boolean }>({ left: x, top: y, ready: false })
  const [projectsOpen, setProjectsOpen] = useState(false)
  const [subPos, setSubPos] = useState<{ left: number; top: number; ready: boolean }>({ left: 0, top: 0, ready: false })

  const inlineProjects = narrow || (typeof window !== 'undefined' && window.innerWidth < 560)
  const isPinned = Boolean(session.pinned)
  const hasProject = Boolean(session.projectId)
  const temporary = Boolean(session.memoryOff)
  const canMoveToProject = !busy && !running && !temporary
  const canRemoveFromProject = !busy && !running && hasProject
  const canArchive = !busy && !running
  const canDelete = !busy && !running

  function cancelSubClose() {
    if (closeSubTimer.current !== undefined) {
      window.clearTimeout(closeSubTimer.current)
      closeSubTimer.current = undefined
    }
  }

  function scheduleSubClose() {
    if (inlineProjects) return
    cancelSubClose()
    closeSubTimer.current = window.setTimeout(() => {
      setProjectsOpen(false)
      setSubPos(prev => ({ ...prev, ready: false }))
    }, 150)
  }

  useEffect(() => () => cancelSubClose(), [])

  // Measure and clamp main context menu within viewport before paint.
  useLayoutEffect(() => {
    const el = menuRef.current
    if (!el) return
    const width = el.offsetWidth
    const height = el.offsetHeight
    const vw = window.innerWidth
    const vh = window.innerHeight
    let left = x
    let top = y
    if (left + width > vw - VIEWPORT_MARGIN) left = Math.max(VIEWPORT_MARGIN, vw - width - VIEWPORT_MARGIN)
    if (top + height > vh - VIEWPORT_MARGIN) {
      const flipped = y - height
      top = flipped >= VIEWPORT_MARGIN ? flipped : Math.max(VIEWPORT_MARGIN, vh - height - VIEWPORT_MARGIN)
    }
    if (left < VIEWPORT_MARGIN) left = VIEWPORT_MARGIN
    if (top < VIEWPORT_MARGIN) top = VIEWPORT_MARGIN
    setPos({ left, top, ready: true })
  }, [x, y, inlineProjects, projectsOpen])

  // Position desktop floating project submenu beside "移至项目".
  useLayoutEffect(() => {
    if (!projectsOpen || inlineProjects) return
    const menu = menuRef.current
    const trigger = moveTriggerRef.current
    const sub = subRef.current
    if (!menu || !trigger || !sub) return
    const menuRect = menu.getBoundingClientRect()
    const triggerRect = trigger.getBoundingClientRect()
    const subW = sub.offsetWidth
    const subH = sub.offsetHeight
    const vw = window.innerWidth
    const vh = window.innerHeight

    let left = menuRect.right + 4
    if (left + subW > vw - VIEWPORT_MARGIN) {
      const flipped = menuRect.left - subW - 4
      left = flipped >= VIEWPORT_MARGIN ? flipped : Math.max(VIEWPORT_MARGIN, vw - subW - VIEWPORT_MARGIN)
    }
    let top = triggerRect.top - 5
    if (top + subH > vh - VIEWPORT_MARGIN) {
      top = Math.max(VIEWPORT_MARGIN, vh - subH - VIEWPORT_MARGIN)
    }
    if (top < VIEWPORT_MARGIN) top = VIEWPORT_MARGIN
    setSubPos({ left, top, ready: true })
  }, [projectsOpen, inlineProjects, pos.left, pos.top, projects.length])

  // Focus menu on mount so keyboard navigation works immediately.
  useEffect(() => {
    menuRef.current?.focus({ preventScroll: true })
  }, [])

  // Dismiss on outside click, Escape (in capture phase so narrow sidebar drawer stays open), or resize.
  useEffect(() => {
    const openedAt = performance.now()
    const onPointerDown = (event: PointerEvent) => {
      const target = event.target as Node | null
      if (menuRef.current?.contains(target) || subRef.current?.contains(target)) return
      onClose()
    }
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.preventDefault()
        event.stopPropagation()
        if (projectsOpen) {
          setProjectsOpen(false)
          moveTriggerRef.current?.focus({ preventScroll: true })
        } else {
          onClose()
        }
        return
      }
      if (event.key === 'Tab') {
        onClose()
      }
    }
    const onResize = () => onClose()
    const onScroll = (event: Event) => {
      // Ignore trailing scroll events dispatched right after scroll-into-view / trackpad inertia on open.
      if (performance.now() - openedAt < 180) return
      const target = event.target as Node | null
      if (menuRef.current?.contains(target) || subRef.current?.contains(target)) return
      onClose()
    }
    document.addEventListener('pointerdown', onPointerDown)
    window.addEventListener('keydown', onKeyDown, true)
    window.addEventListener('resize', onResize)
    window.addEventListener('scroll', onScroll, true)
    return () => {
      document.removeEventListener('pointerdown', onPointerDown)
      window.removeEventListener('keydown', onKeyDown, true)
      window.removeEventListener('resize', onResize)
      window.removeEventListener('scroll', onScroll, true)
    }
  }, [onClose, projectsOpen])

  function focusSibling(container: HTMLElement | null, delta: 1 | -1) {
    if (!container) return
    const items = Array.from(container.querySelectorAll<HTMLButtonElement>(':scope > button[role="menuitem"]:not(:disabled)'))
    if (!items.length) return
    const index = items.indexOf(document.activeElement as HTMLButtonElement)
    const next = index < 0 ? (delta === 1 ? 0 : items.length - 1) : (index + delta + items.length) % items.length
    items[next].focus()
  }

  function renderProjectOptions() {
    if (projects.length === 0) {
      return (
        <>
          <div className="sl-projnav__ctx-empty">暂无可用项目</div>
          <button
            type="button"
            role="menuitem"
            className="sl-projnav__ctx-item"
            onClick={() => { onClose(); onCreateProject() }}
          >
            <FolderPlus size={15} aria-hidden="true" />
            <span>新建项目…</span>
          </button>
        </>
      )
    }
    return projects.map(project => {
      const current = session.projectId === project.id
      return (
        <button
          key={project.id}
          type="button"
          role="menuitem"
          className={`sl-projnav__ctx-item${current ? ' is-current' : ''}`}
          aria-current={current ? 'true' : undefined}
          title={project.name}
          onClick={() => {
            onClose()
            if (!current) onMoveToProject(project.id)
          }}
        >
          <Folder size={15} aria-hidden="true" />
          <span className="sl-projnav__ctx-label">{project.name}</span>
          {current && <Check size={14} className="sl-projnav__ctx-check" aria-hidden="true" />}
        </button>
      )
    })
  }

  return createPortal(
    <>
      <div
        ref={menuRef}
        role="menu"
        tabIndex={-1}
        aria-label="会话操作菜单"
        className={`rukksh-surface sl-projnav__ctx-menu${pos.ready ? ' is-ready' : ''}`}
        style={{ left: `${pos.left}px`, top: `${pos.top}px` }}
        onContextMenu={event => event.preventDefault()}
        onKeyDown={event => {
          if (event.key === 'ArrowDown') {
            event.preventDefault()
            focusSibling(menuRef.current, 1)
          } else if (event.key === 'ArrowUp') {
            event.preventDefault()
            focusSibling(menuRef.current, -1)
          } else if (event.key === 'ArrowRight' && document.activeElement === moveTriggerRef.current && canMoveToProject) {
            event.preventDefault()
            setProjectsOpen(true)
            requestAnimationFrame(() => {
              subRef.current?.querySelector<HTMLButtonElement>('button[role="menuitem"]:not(:disabled)')?.focus()
            })
          }
        }}
      >
        <button
          type="button"
          role="menuitem"
          className="sl-projnav__ctx-item"
          disabled={busy}
          onMouseEnter={scheduleSubClose}
          onClick={() => { onClose(); onTogglePin() }}
        >
          {isPinned ? <PinOff size={15} aria-hidden="true" /> : <Pin size={15} aria-hidden="true" />}
          <span className="sl-projnav__ctx-label">{isPinned ? '取消置顶' : '置顶'}</span>
        </button>

        <button
          type="button"
          role="menuitem"
          className="sl-projnav__ctx-item"
          disabled={busy}
          onMouseEnter={scheduleSubClose}
          onClick={() => { onClose(); onRename() }}
        >
          <Pencil size={15} aria-hidden="true" />
          <span className="sl-projnav__ctx-label">重命名</span>
        </button>

        <hr className="sl-projnav__ctx-divider" />

        <button
          ref={moveTriggerRef}
          type="button"
          role="menuitem"
          className={`sl-projnav__ctx-item${projectsOpen ? ' is-subopen' : ''}`}
          aria-haspopup="menu"
          aria-expanded={projectsOpen}
          disabled={!canMoveToProject}
          title={running ? '正在回复中，请先停止后再切换项目' : temporary ? '临时对话不支持绑定项目' : undefined}
          onMouseEnter={() => {
            if (!inlineProjects && canMoveToProject) {
              cancelSubClose()
              setProjectsOpen(true)
            }
          }}
          onMouseLeave={scheduleSubClose}
          onClick={() => {
            if (!canMoveToProject) return
            cancelSubClose()
            setProjectsOpen(open => !open)
          }}
        >
          <FolderInput size={15} aria-hidden="true" />
          <span className="sl-projnav__ctx-label">移至项目</span>
          <ChevronRight
            size={14}
            className={`sl-projnav__ctx-chevron${inlineProjects && projectsOpen ? ' is-rotated' : ''}`}
            aria-hidden="true"
          />
        </button>

        {inlineProjects && projectsOpen && (
          <div className="sl-projnav__ctx-inline scrollbar-slim" role="menu" aria-label="选择目标项目">
            {renderProjectOptions()}
          </div>
        )}

        <button
          type="button"
          role="menuitem"
          className="sl-projnav__ctx-item"
          disabled={!canRemoveFromProject}
          title={running ? '正在回复中，请先停止后再操作' : !hasProject ? '该会话未绑定项目' : undefined}
          onMouseEnter={scheduleSubClose}
          onClick={() => { onClose(); onRemoveFromProject() }}
        >
          <FolderMinus size={15} aria-hidden="true" />
          <span className="sl-projnav__ctx-label">从项目中移除</span>
        </button>

        <hr className="sl-projnav__ctx-divider" />

        <button
          type="button"
          role="menuitem"
          className="sl-projnav__ctx-item"
          disabled={!canArchive}
          title={running ? '正在回复中，请先停止后再归档' : undefined}
          onMouseEnter={scheduleSubClose}
          onClick={() => { onClose(); onArchive() }}
        >
          <Archive size={15} aria-hidden="true" />
          <span className="sl-projnav__ctx-label">归档</span>
        </button>

        <button
          type="button"
          role="menuitem"
          className="sl-projnav__ctx-item is-danger"
          disabled={!canDelete}
          title={running ? '正在回复中，请先停止后再删除' : undefined}
          onMouseEnter={scheduleSubClose}
          onClick={() => { onClose(); onDelete() }}
        >
          <Trash2 size={15} aria-hidden="true" />
          <span className="sl-projnav__ctx-label">删除</span>
        </button>
      </div>

      {!inlineProjects && projectsOpen && (
        <div
          ref={subRef}
          role="menu"
          aria-label="选择目标项目"
          className={`rukksh-surface sl-projnav__ctx-menu sl-projnav__ctx-submenu scrollbar-slim${subPos.ready ? ' is-ready' : ''}`}
          style={{ left: `${subPos.left}px`, top: `${subPos.top}px` }}
          onContextMenu={event => event.preventDefault()}
          onMouseEnter={cancelSubClose}
          onMouseLeave={scheduleSubClose}
          onKeyDown={event => {
            if (event.key === 'ArrowDown') {
              event.preventDefault()
              focusSibling(subRef.current, 1)
            } else if (event.key === 'ArrowUp') {
              event.preventDefault()
              focusSibling(subRef.current, -1)
            } else if (event.key === 'ArrowLeft') {
              event.preventDefault()
              setProjectsOpen(false)
              moveTriggerRef.current?.focus({ preventScroll: true })
            }
          }}
        >
          {renderProjectOptions()}
        </div>
      )}
    </>,
    document.body,
  )
}
