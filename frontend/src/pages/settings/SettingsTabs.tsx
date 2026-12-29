import { Fragment, type KeyboardEvent, type ReactNode } from 'react'
import { AppIcon, type AppIconName } from '../../components/AppIcon'
import { Select } from '../../components/Select'

export type SettingsTab = { id: string; text: string; icon: AppIconName; group: string }

export default function SettingsTabs({ items, active, onChange, label = '设置分类' }: {
  items: readonly SettingsTab[]
  active: string
  onChange: (id: string) => void
  label?: string
}) {
  function onKeyDown(event: KeyboardEvent<HTMLButtonElement>, index: number) {
    let next: number
    switch (event.key) {
      case 'ArrowUp': next = (index - 1 + items.length) % items.length; break
      case 'ArrowDown': next = (index + 1) % items.length; break
      case 'Home': next = 0; break
      case 'End': next = items.length - 1; break
      default: return
    }
    event.preventDefault()
    const id = items[next].id
    onChange(id)
    document.getElementById(`${id}-tab`)?.focus()
  }

  return (
    <nav className="sl-settings__navigation scrollbar-slim" aria-label={label}>
      <Select
        label={label}
        size="sm"
        className="sl-settings__mobile-select"
        value={active}
        onChange={onChange}
        options={items.map(item => ({
          value: item.id, label: item.text, group: item.group, icon: <AppIcon name={item.icon} />,
        }))}
      />
      <div className="sl-settings__tabs" role="tablist" aria-label={label} aria-orientation="vertical">
        {items.map((item, index) => (
          <Fragment key={item.id}>
            {item.group !== items[index - 1]?.group && (
              <span className="sl-settings__group" aria-hidden="true">{item.group}</span>
            )}
            <button
              id={`${item.id}-tab`}
              type="button"
              role="tab"
              tabIndex={active === item.id ? 0 : -1}
              aria-selected={active === item.id}
              aria-controls={item.id}
              onClick={() => onChange(item.id)}
              onKeyDown={event => onKeyDown(event, index)}
            >
              <AppIcon name={item.icon} />
              {item.text}
            </button>
          </Fragment>
        ))}
      </div>
    </nav>
  )
}

export function SettingsTabPanel({ id, active, children }: { id: string; active: string; children: ReactNode }) {
  return <section id={id} role="tabpanel" aria-labelledby={`${id}-tab`} hidden={active !== id} tabIndex={0}>{children}</section>
}
