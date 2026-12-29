import { useEffect, useState, type FormEvent } from 'react'
import { ApiError, type ModelView } from '../../api/client'
import { loadDeploymentSettings, saveDeploymentSettings, type DeploymentChanges, type DeploymentSetting } from '../../api/deploymentSettings'
import { LoadState } from '../../components/LoadState'
import { AppIcon } from '../../components/AppIcon'
import { Select } from '../../components/Select'
import { Switch } from '../../components/Switch'
import { btnPrimary, btnQuiet } from '../../components/buttonStyles'
import { Panel } from '../../components/SettingsFields'
import { deploymentTabs } from './deploymentTabs'
import { SettingsTabPanel } from './SettingsTabs'

const groupLabels: Record<string, string> = { server: '服务与登录', browser: '浏览器', terminal: '终端' }

function errorMessage(error: unknown) {
  if (error instanceof ApiError) {
    if (error.status === 403) return '需要管理员权限，或此参数由部署环境控制。'
    try {
      const body = JSON.parse(error.body)
      if (typeof body.error === 'string') return body.error
      if (typeof body.message === 'string') return body.message
    } catch { /* Use the request error when the server sent a non-JSON response. */ }
  }
  return error instanceof Error ? error.message : '设置请求失败'
}

function SettingField({ field, models, edit, onEdit }: {
  field: DeploymentSetting
  models: ModelView[]
  edit: string | null | undefined
  onEdit: (value: string | null | undefined) => void
}) {
  const planned = edit === undefined ? field.saved : edit
  const value = planned ?? field.fallback ?? ''
  const modelChoices = field.key === 'MEMORY_EXTRACT_MODEL'
  const choices = modelChoices ? models.map(model => ({ value: model.id, label: model.name }))
    : field.choices.map(choice => ({ value: choice, label: choice }))
  const numeric = field.type === 'integer' || field.type === 'decimal'
  const isBoolean = field.editable && field.type === 'boolean'
  const isSelect = field.editable && (field.type === 'choice' || modelChoices)
  const hostPort = field.key === 'RUKKSH_HOST_PORT'
    ? window.location.port || (window.location.protocol === 'https:' ? '443' : '80') : null
  const active = hostPort ?? field.active
  const inputId = `deployment-${field.key}`
  const hintId = `${inputId}-hint`
  const locked = field.source === 'external' ? '由启动环境覆盖'
    : field.source === 'launcher' ? '由启动器管理' : '需要 SSO 管理员或本机权限'
  const canReset = field.resettable || (field.editable && planned !== null) || edit === null

  return (
    <div className={`sl-deploy__field${isBoolean ? ' is-toggle' : ''}${edit !== undefined ? ' is-edited' : ''}`}>
      <div className="sl-deploy__meta">
        <div className="sl-deploy__title">
          <label className="sl-deploy__label" htmlFor={field.editable ? inputId : undefined}>{field.label}</label>
          <code className="sl-deploy__env">{field.key}</code>
        </div>
        <div id={hintId} className="sl-deploy__hint">
          {field.hint}
          {field.pendingRestart && <span className="sl-deploy__pending">当前生效 {active || '未设置'} · 等待重启</span>}
        </div>
      </div>

      <div className="sl-deploy__control">
        {canReset && (
          <button
            type="button"
            className={`${btnQuiet('ui-btn--sm')} sl-deploy__reset`}
            onClick={() => onEdit(edit === null ? undefined : null)}
          >
            {edit === null ? '撤销重置' : '恢复默认'}
          </button>
        )}
        {field.editable ? (
          isBoolean ? (
            <Switch
              id={inputId}
              size="sm"
              checked={value === 'true'}
              className="sl-deploy__toggle"
              onChange={checked => onEdit(String(checked))}
            />
          ) : isSelect ? (
            <Select
              id={inputId}
              label={field.label}
              ariaDescribedBy={hintId}
              size="sm"
              align="end"
              className="sl-deploy__select"
              searchable={modelChoices && choices.length > 6}
              searchPlaceholder="搜索模型…"
              value={value}
              onChange={next => onEdit(next)}
              options={[
                ...(modelChoices ? [{ value: '', label: '默认聊天模型' }] : []),
                ...(value && !choices.some(choice => choice.value === value) ? [{ value, label: value }] : []),
                ...choices,
              ]}
            />
          ) : (
            <input
              id={inputId}
              type={numeric ? 'number' : 'text'}
              className={`sl-deploy__input${numeric ? ' is-numeric' : ''}`}
              min={field.min ?? undefined}
              max={field.max ?? undefined}
              step={field.type === 'decimal' ? 'any' : numeric ? 1 : undefined}
              required={numeric}
              value={value}
              aria-describedby={hintId}
              spellCheck={false}
              onChange={event => onEdit(event.target.value)}
            />
          )
        ) : (
          <output className="sl-deploy__readonly">
            <code>{active || '未设置'}</code>
            <span>{locked}</span>
          </output>
        )}
      </div>
    </div>
  )
}

export default function DeploymentPanels({ active, models }: { active: string; models: ModelView[] }) {
  const selected = deploymentTabs.some(tab => tab.id === active)
  const [fields, setFields] = useState<DeploymentSetting[] | null>(null)
  const [drafts, setDrafts] = useState<DeploymentChanges>({})
  const [loadError, setLoadError] = useState<string | null>(null)
  const [saveError, setSaveError] = useState<{ tab: string; text: string } | null>(null)
  const [saving, setSaving] = useState(false)
  const [retry, setRetry] = useState(0)

  useEffect(() => {
    if (!selected || fields) return
    let current = true
    loadDeploymentSettings().then(result => {
      if (current) { setLoadError(null); setFields(result) }
    }).catch(error => {
      if (current) setLoadError(errorMessage(error))
    })
    return () => { current = false }
  }, [selected, fields, retry])

  function edit(field: DeploymentSetting, value: string | null | undefined) {
    setDrafts(previous => {
      const next = { ...previous }
      if (value === undefined || value === field.saved || (field.saved === null && value === field.fallback)) delete next[field.key]
      else next[field.key] = value
      return next
    })
  }

  async function save(event: FormEvent, tab: string, changes: DeploymentChanges) {
    event.preventDefault()
    if (saving || !Object.keys(changes).length) return
    setSaving(true)
    setSaveError(null)
    try {
      setFields(await saveDeploymentSettings(changes))
      setDrafts(previous => Object.fromEntries(Object.entries(previous).filter(([key]) => !Object.hasOwn(changes, key))))
    } catch (error) {
      setSaveError({ tab, text: errorMessage(error) })
    } finally {
      setSaving(false)
    }
  }

  return deploymentTabs.map(tab => {
    const tabFields = fields?.filter(field => tab.groups.includes(field.group)) ?? []
    const keys = new Set(tabFields.map(field => field.key))
    const changes = Object.fromEntries(Object.entries(drafts).filter(([key]) => keys.has(key)))
    const changeCount = Object.keys(changes).length
    const pending = tabFields.some(field => field.pendingRestart)
    return (
      <SettingsTabPanel key={tab.id} id={tab.id} active={active}>
        <Panel title={tab.text}>
          <LoadState label={tab.text} hasData={fields !== null} loading={!fields && !loadError} error={loadError}
            onRetry={() => { setLoadError(null); setRetry(value => value + 1) }} />
          {fields && (
            <form onSubmit={event => void save(event, tab.id, changes)}>
              <p className="sl-deploy__intro">设置保存到当前数据卷，下次启动生效。{tab.id === 'settings-deployment' && '数据库路径与端口映射由启动器管理。'}</p>
              {pending && <p className="sl-deploy__status" role="status">已保存。重启 rukksh 后应用变更。</p>}
              <fieldset className="sl-deploy__form" disabled={saving}>
                {tab.groups.filter(group => tabFields.some(field => field.group === group)).map(group => (
                  <fieldset className={`sl-deploy__group${groupLabels[group] ? ' has-legend' : ''}`} key={group}>
                    {groupLabels[group] && <legend>{groupLabels[group]}</legend>}
                    <div className="sl-deploy__list">
                      {tabFields.filter(field => field.group === group).map(field => (
                        <SettingField key={field.key} field={field} models={models} edit={drafts[field.key]}
                          onEdit={value => edit(field, value)} />
                      ))}
                    </div>
                  </fieldset>
                ))}
              </fieldset>
              {saveError?.tab === tab.id && <p role="alert" className="sl-deploy__error">{saveError.text}</p>}
              <div className="sl-deploy__actions">
                <div className={`sl-deploy__bar${changeCount ? ' is-edited' : ''}`}>
                  <span role="status">
                    <AppIcon name={changeCount ? 'edit' : pending ? 'clock' : 'check'} />
                    {changeCount ? `${changeCount} 项更改未保存` : pending ? '已保存，等待重启' : '暂无更改'}
                  </span>
                  <button className={btnPrimary()} type="submit" disabled={saving || !changeCount}>
                    {saving ? '保存中…' : '保存设置'}
                  </button>
                </div>
              </div>
            </form>
          )}
        </Panel>
      </SettingsTabPanel>
    )
  })
}
