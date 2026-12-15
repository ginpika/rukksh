import { type ReactNode } from 'react'
import { AppIcon } from '../../components/AppIcon'
import PageBackLink from '../../components/PageBackLink'
import { RukkshAppearanceButton } from '../../components/RukkshAppearance'

export default function CodingToolbar({ children, actions, onChooseProject, projectTabId, backHref = '#/dashboard', backLabel = '返回 Dashboard' }: {
  children?: ReactNode
  actions?: ReactNode
  onChooseProject?: () => void
  projectTabId?: string
  backHref?: string
  backLabel?: string
}) {
  return (
    <header className="coding-toolbar" data-tauri-drag-region>
      <PageBackLink className="coding-toolbar-icon" backHref={backHref} backLabel={backLabel} />
      {onChooseProject && (
        <button type="button" className="coding-switch-project" aria-controls={projectTabId}
          aria-label="切换项目" title="切换项目" onClick={onChooseProject}>
          <AppIcon name="folder" /><span>切换项目</span>
        </button>
      )}
      {children}
      <div className="coding-toolbar-actions">
        {actions}
        <RukkshAppearanceButton />
      </div>
    </header>
  )
}
