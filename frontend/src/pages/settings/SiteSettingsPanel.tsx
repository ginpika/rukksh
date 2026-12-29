import { useCallback, useEffect, useRef, useState, type ChangeEvent, type FormEvent } from 'react'
import { ApiError } from '../../api/client'
import {
  fetchDesktopPermissions,
  openPermissionSettings,
  type PermissionItem,
  type PermissionSettingsPane,
  type PermissionStatus,
} from '../../api/clientEnvironment'
import { isDesktopShell } from '../../api/desktop'
import {
  MAX_SITE_NAME_LENGTH,
  loadInstanceInfo,
  prepareSiteIconFile,
  resetSiteIcon,
  saveSiteName,
  uploadSiteIcon,
  type InstanceInfo,
} from '../../api/siteSettings'
import { AppIcon } from '../../components/AppIcon'
import type { ComponentProps } from 'react'

type IconName = ComponentProps<typeof AppIcon>['name']
import { Badge } from '../../components/PageElements'
import { btnPrimary, btnQuiet } from '../../components/buttonStyles'
import { Control } from '../../components/ui'
import { promptPwaInstall, usePwaState, type PwaState } from '../../pwa/pwaStore'
import { applySiteSettings, refreshSiteSettings, useSiteSettings } from '../../site/siteStore'

function errorMessage(error: unknown): string {
  if (error instanceof ApiError) {
    if (error.status === 403) return '需要管理员权限才能修改实例设置。'
    if (error.status === 413) return '图标文件超过 4MB 上限。'
    try {
      const body = JSON.parse(error.body) as { error?: string; message?: string }
      if (typeof body.error === 'string' && body.error) return body.error
      if (typeof body.message === 'string' && body.message) return body.message
    } catch {
      /* Fallback to generic status text. */
    }
    return `保存失败（HTTP ${error.status}）`
  }
  return error instanceof Error ? error.message : '操作失败，请重试。'
}

function pwaSummary(pwa: PwaState): { label: string; tone: 'accent' | 'default'; detail: string } {
  if (pwa.desktopShell) {
    return {
      label: '桌面客户端',
      tone: 'default',
      detail: '浏览器访问同一地址时可安装为应用。',
    }
  }
  if (pwa.installed) {
    return {
      label: '已安装',
      tone: 'accent',
      detail: '当前正在独立应用窗口中运行。',
    }
  }
  if (pwa.canInstall) {
    return {
      label: '可安装',
      tone: 'accent',
      detail: '安装为独立桌面或主屏幕应用。',
    }
  }
  if (!pwa.secureContext) {
    return {
      label: '需 HTTPS',
      tone: 'default',
      detail: '通过 HTTPS 或 localhost 访问以启用安装。',
    }
  }
  if (pwa.platform === 'android-chromium' || pwa.platform === 'android-other') {
    return {
      label: '浏览器安装',
      tone: 'default',
      detail: '在浏览器菜单中选择「添加到主屏幕」。',
    }
  }
  if (pwa.platform === 'ios-safari') {
    return {
      label: 'Safari 安装',
      tone: 'default',
      detail: '点击底部「分享 → 添加到主屏幕」。',
    }
  }
  if (pwa.platform === 'macos-safari') {
    return {
      label: 'Safari 安装',
      tone: 'default',
      detail: '选择菜单「文件 → 添加到程序坞」。',
    }
  }
  return {
    label: '支持安装',
    tone: 'default',
    detail: '可通过地址栏或浏览器菜单安装。',
  }
}

function permissionMeta(status: PermissionStatus): {
  label: string
  tone: 'ok' | 'warn' | 'danger' | 'default'
} {
  switch (status) {
    case 'granted':
      return { label: '已授权', tone: 'ok' }
    case 'denied':
      return { label: '未授权', tone: 'warn' }
    case 'not_configured':
      return { label: '待初始化', tone: 'default' }
    default:
      return { label: '不可用', tone: 'danger' }
  }
}

function permissionIcon(id: string): IconName {
  switch (id) {
    case 'documents':
      return 'folder'
    case 'screen_capture':
      return 'snapshot'
    case 'app_storage':
      return 'settings'
    case 'browser':
      return 'globe'
    default:
      return 'permissions'
  }
}

export default function SiteSettingsPanel({
  onNotice,
}: {
  onNotice?: (kind: 'success' | 'error', msg: string) => void
}) {
  const site = useSiteSettings()
  const pwa = usePwaState()
  const fileRef = useRef<HTMLInputElement>(null)
  const syncedServerNameRef = useRef(site.customName ?? site.name)

  const [instance, setInstance] = useState<InstanceInfo | null>(null)
  const [nameInput, setNameInput] = useState(site.customName ?? site.name)
  const [savingName, setSavingName] = useState(false)
  const [uploadingIcon, setUploadingIcon] = useState(false)
  const [permissions, setPermissions] = useState<PermissionItem[]>([])
  const [permLoading, setPermLoading] = useState(false)
  const [permError, setPermError] = useState<string | null>(null)
  const [brandExpanded, setBrandExpanded] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [statusMsg, setStatusMsg] = useState<string | null>(null)

  const isDesktopMode = instance?.mode === 'desktop'
  const desktopHost = isDesktopShell()

  const loadPermissions = useCallback(async () => {
    if (!desktopHost) return
    setPermLoading(true)
    setPermError(null)
    try {
      const snapshot = await fetchDesktopPermissions()
      setPermissions(snapshot.items)
    } catch (err) {
      setPermError(err instanceof Error ? err.message : '无法读取系统权限状态。')
    } finally {
      setPermLoading(false)
    }
  }, [desktopHost])

  useEffect(() => {
    let active = true
    void refreshSiteSettings()
    void loadInstanceInfo().then(info => {
      if (active && info) setInstance(info)
    })
    return () => { active = false }
  }, [])

  useEffect(() => {
    if (!isDesktopMode || !desktopHost) return
    let cancelled = false
    void fetchDesktopPermissions()
      .then(snapshot => {
        if (cancelled) return
        setPermissions(snapshot.items)
        setPermError(null)
      })
      .catch(err => {
        if (cancelled) return
        setPermError(err instanceof Error ? err.message : '无法读取系统权限状态。')
      })
    return () => { cancelled = true }
  }, [isDesktopMode, desktopHost])

  useEffect(() => {
    const serverName = site.customName ?? site.name
    if (serverName !== syncedServerNameRef.current) {
      syncedServerNameRef.current = serverName
      setNameInput(serverName)
    }
  }, [site.customName, site.name])

  const trimmedDraft = nameInput.trim()
  const previewName = trimmedDraft || site.defaultName
  const serverEffectiveName = site.customName ?? site.defaultName
  const nameLength = Array.from(trimmedDraft).length
  const nameTooLong = nameLength > MAX_SITE_NAME_LENGTH
  const nameChanged = previewName !== serverEffectiveName
  const busy = savingName || uploadingIcon

  const notify = (kind: 'success' | 'error', msg: string) => {
    if (kind === 'success') {
      setError(null)
      setStatusMsg(msg)
    } else {
      setStatusMsg(null)
      setError(msg)
    }
    onNotice?.(kind, msg)
  }

  const handleSaveName = async (event: FormEvent) => {
    event.preventDefault()
    if (busy || nameTooLong || !nameChanged) return
    setSavingName(true)
    setError(null)
    try {
      const nextValue = trimmedDraft === '' || trimmedDraft === site.defaultName ? null : trimmedDraft
      const updated = applySiteSettings(await saveSiteName(nextValue))
      const synced = updated.customName ?? updated.name
      syncedServerNameRef.current = synced
      setNameInput(synced)
      notify('success', nextValue ? `已更新为「${updated.name}」` : `已恢复默认名称「${updated.defaultName}」`)
    } catch (err) {
      notify('error', errorMessage(err))
    } finally {
      setSavingName(false)
    }
  }

  const handleResetName = async () => {
    if (busy) return
    if (!site.customName) {
      setNameInput(site.defaultName)
      return
    }
    setSavingName(true)
    setError(null)
    try {
      const updated = applySiteSettings(await saveSiteName(null))
      syncedServerNameRef.current = updated.name
      setNameInput(updated.name)
      notify('success', `已恢复默认名称「${updated.defaultName}」`)
    } catch (err) {
      notify('error', errorMessage(err))
    } finally {
      setSavingName(false)
    }
  }

  const handleIconSelect = async (event: ChangeEvent<HTMLInputElement>) => {
    const input = event.currentTarget
    const file = input.files?.[0]
    input.value = ''
    if (!file || busy) return
    setUploadingIcon(true)
    setError(null)
    try {
      const prepared = await prepareSiteIconFile(file)
      applySiteSettings(await uploadSiteIcon(prepared))
      notify('success', '图标已更新')
    } catch (err) {
      notify('error', errorMessage(err))
    } finally {
      setUploadingIcon(false)
    }
  }

  const handleResetIcon = async () => {
    if (busy || !site.customIcon) return
    setUploadingIcon(true)
    setError(null)
    try {
      applySiteSettings(await resetSiteIcon())
      notify('success', '已恢复默认图标')
    } catch (err) {
      notify('error', errorMessage(err))
    } finally {
      setUploadingIcon(false)
    }
  }

  const handleInstallPwa = async () => {
    const outcome = await promptPwaInstall()
    if (outcome === 'accepted') {
      notify('success', `已开始安装「${site.name}」`)
    } else if (outcome === 'unavailable') {
      notify('error', '当前浏览器暂未提供安装弹窗，请从地址栏或菜单安装。')
    }
  }

  const handleOpenPermission = async (pane: PermissionSettingsPane) => {
    try {
      await openPermissionSettings(pane)
      notify('success', '已打开系统设置，授权后请重启 Rukksh。')
    } catch (err) {
      notify('error', err instanceof Error ? err.message : '无法打开系统设置。')
    }
  }

  const pwaInfo = pwaSummary(pwa)
  const hasDeniedPermission = permissions.some(item => item.status === 'denied')

  const brandingList = (
    <div className="sl-site__list">
      <div className="sl-site__row">
        <button
          type="button"
          className="sl-site__icon-btn"
          aria-label={site.customIcon ? '更换站点图标' : '上传站点图标'}
          disabled={busy}
          onClick={() => fileRef.current?.click()}
        >
          <img src={site.iconUrl} alt={previewName} width={44} height={44} />
        </button>
        <div className="sl-site__row-body">
          <p className="sl-site__row-title">{previewName}</p>
          <p className="sl-site__row-meta">PNG / JPEG / WebP / SVG · ≤ 4MB</p>
        </div>
        <div className="sl-site__row-actions">
          <button
            type="button"
            className={btnQuiet('ui-btn--sm')}
            disabled={busy}
            onClick={() => fileRef.current?.click()}
          >
            <AppIcon name="import" size={14} />
            {uploadingIcon ? '处理中…' : site.customIcon ? '更换图标' : '上传图标'}
          </button>
          {site.customIcon && (
            <button
              type="button"
              className={btnQuiet('ui-btn--sm')}
              disabled={busy}
              onClick={() => void handleResetIcon()}
            >
              恢复默认图标
            </button>
          )}
        </div>
        <input
          ref={fileRef}
          type="file"
          accept="image/png,image/jpeg,image/webp,image/gif,image/svg+xml"
          hidden
          onChange={event => void handleIconSelect(event)}
        />
      </div>

      <form className="sl-site__row sl-site__row--form" onSubmit={event => void handleSaveName(event)}>
        <div className="sl-site__name-field">
          <label htmlFor="sl-site-name" className="sl-site__row-title">实例名称</label>
          <Control>
            <input
              id="sl-site-name"
              aria-label="实例名称"
              value={nameInput}
              onChange={event => {
                setNameInput(event.target.value)
                if (error) setError(null)
              }}
              placeholder={site.defaultName}
              maxLength={MAX_SITE_NAME_LENGTH + 16}
              disabled={busy}
              aria-invalid={nameTooLong || undefined}
            />
          </Control>
          {nameTooLong && (
            <p className="sl-site__field-error">不能超过 {MAX_SITE_NAME_LENGTH} 个字符（当前 {nameLength}）</p>
          )}
        </div>
        <div className="sl-site__row-actions">
          {(site.customName || (trimmedDraft && trimmedDraft !== site.defaultName)) && (
            <button
              type="button"
              className={btnQuiet('ui-btn--sm')}
              disabled={busy}
              onClick={() => void handleResetName()}
            >
              恢复默认名称
            </button>
          )}
          <button
            type="submit"
            className={btnPrimary('ui-btn--sm')}
            disabled={busy || nameTooLong || !nameChanged}
          >
            {savingName ? '保存中…' : '保存名称'}
          </button>
        </div>
      </form>

      {!isDesktopMode && (
        <div className="sl-site__row">
          <div className="sl-site__row-body">
            <div className="sl-site__row-heading">
              <p className="sl-site__row-title">应用安装（PWA）</p>
              <Badge tone={pwaInfo.tone}>{pwaInfo.label}</Badge>
            </div>
            <p className="sl-site__row-meta">{pwaInfo.detail}</p>
          </div>
          {pwa.canInstall && !pwa.installed && !pwa.desktopShell && (
            <div className="sl-site__row-actions">
              <button
                type="button"
                className={btnPrimary('ui-btn--sm')}
                disabled={pwa.installing}
                onClick={() => void handleInstallPwa()}
              >
                <AppIcon name="download" size={14} />
                {pwa.installing ? '打开中…' : `安装「${site.name}」`}
              </button>
            </div>
          )}
        </div>
      )}
    </div>
  )

  return (
    <div className="sl-settings-section sl-site">
      <header className="sl-settings-section__header sl-site__header">
        <div className="sl-site__title-group">
          <h2 tabIndex={-1}>实例</h2>
          {instance?.label && (
            <span className="sl-site__env" data-mode={instance.mode}>{instance.label}</span>
          )}
        </div>
        {isDesktopMode && desktopHost && (
          <button
            type="button"
            className={btnQuiet('ui-btn--sm')}
            disabled={permLoading}
            onClick={() => void loadPermissions()}
          >
            <AppIcon name="refresh" size={14} />
            {permLoading ? '检查中…' : '刷新'}
          </button>
        )}
      </header>

      <div className="sl-settings-section__body">
        {isDesktopMode ? (
          <>
            <div className="sl-site__group">
              <p className="sl-site__group-label">系统权限</p>
              {permError && (
                <p className="sl-deploy__error sl-site__inline-alert" role="alert">{permError}</p>
              )}
              {!desktopHost ? (
                <div className="sl-site__list">
                  <div className="sl-site__row">
                    <p className="sl-site__row-meta">在 Rukksh 桌面客户端内查看与管理本机权限。</p>
                  </div>
                </div>
              ) : (
                <div className="sl-site__list" aria-busy={permLoading || undefined}>
                  {permissions.map(item => {
                    const meta = permissionMeta(item.status)
                    return (
                      <div key={item.id} className="sl-site__row">
                        <span className="sl-site__perm-icon" aria-hidden="true">
                          <AppIcon name={permissionIcon(item.id)} size={16} />
                        </span>
                        <div className="sl-site__row-body">
                          <div className="sl-site__row-heading">
                            <p className="sl-site__row-title">{item.label}</p>
                            <Badge tone={meta.tone}>{meta.label}</Badge>
                          </div>
                          <p className="sl-site__row-meta">{item.detail}</p>
                        </div>
                        {item.canOpenSettings && item.settingsPane && item.status === 'denied' && (
                          <div className="sl-site__row-actions">
                            <button
                              type="button"
                              className={btnQuiet('ui-btn--sm')}
                              onClick={() => void handleOpenPermission(item.settingsPane!)}
                            >
                              打开设置
                            </button>
                          </div>
                        )}
                      </div>
                    )
                  })}
                  {!permissions.length && !permError && (
                    <div className="sl-site__row">
                      <p className="sl-site__row-meta">{permLoading ? '正在检查本机权限…' : '暂无权限项'}</p>
                    </div>
                  )}
                </div>
              )}
              {hasDeniedPermission && (
                <p className="sl-site__footnote">在系统设置更改授权后，需重启 Rukksh 生效。</p>
              )}
            </div>

            <div className="sl-site__group">
              <button
                type="button"
                className="sl-site__collapse-trigger"
                aria-expanded={brandExpanded}
                onClick={() => setBrandExpanded(value => !value)}
              >
                <AppIcon name={brandExpanded ? 'chevron-down' : 'chevron-right'} size={14} />
                <span>名称与图标</span>
              </button>
              {brandExpanded && brandingList}
            </div>
          </>
        ) : (
          brandingList
        )}

        {statusMsg && !error && (
          <p className="sl-site__status" role="status">{statusMsg}</p>
        )}
        {error && (
          <p className="sl-deploy__error sl-site__inline-alert" role="alert">{error}</p>
        )}
      </div>
    </div>
  )
}
