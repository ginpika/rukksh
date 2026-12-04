import type { KeyboardEvent, ReactNode } from 'react'

type Tab = { id: string; text: string }

export default function SettingsTabs({ items, active, onChange }: {
  items: readonly Tab[]
  active: string
  onChange: (id: string) => void
}) {
  function select(id: string, control: HTMLElement) {
    if (id !== active) control.closest('main')?.scrollTo({ top: 0 })
    onChange(id)
  }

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
    select(id, event.currentTarget)
    document.getElementById(`${id}-tab`)?.focus()
  }

  return (
    <nav className="sl-settings__navigation" aria-label="设置分类">
      <select aria-label="设置分类" aria-controls={active} value={active}
        onChange={event => select(event.currentTarget.value, event.currentTarget)}>
        {items.map(item => <option key={item.id} value={item.id}>{item.text}</option>)}
      </select>
      <div className="sl-settings__tabs" role="tablist" aria-label="设置分类" aria-orientation="vertical">
        {items.map((item, index) => (
          <button
            key={item.id}
            id={`${item.id}-tab`}
            type="button"
            role="tab"
            tabIndex={active === item.id ? 0 : -1}
            aria-selected={active === item.id}
            aria-controls={item.id}
            onClick={event => select(item.id, event.currentTarget)}
            onKeyDown={event => onKeyDown(event, index)}
          >
            {item.text}
          </button>
        ))}
      </div>
    </nav>
  )
}

export function SettingsTabPanel({ id, active, children }: { id: string; active: string; children: ReactNode }) {
  return <section id={id} role="tabpanel" aria-labelledby={`${id}-tab`} hidden={active !== id} tabIndex={0}>{children}</section>
}
