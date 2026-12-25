import { useEffect, useRef, useState, type ChangeEvent, type FormEvent } from 'react'
import { ApiError } from '../../api/client'
import {
  MAX_SITE_NAME_LENGTH,
  prepareSiteIconFile,
  resetSiteIcon,
  saveSiteName,
  uploadSiteIcon,
} from '../../api/siteSettings'
import { AppIcon } from '../../components/AppIcon'
import { btnPrimary, btnQuiet } from '../../components/buttonStyles'
import { promptPwaInstall, usePwaState, type PwaState } from '../../pwa/pwaStore'
import { applySiteSettings, refreshSiteSettings, useSiteSettings } from '../../site/siteStore'
import { Badge } from '../../components/PageElements'
import { Field, Panel } from '../../components/SettingsFields'

function errorMessage(error: unknown): string {
  if (error instanceof ApiError) {
    if (error.status === 403) return '需要管理员权限才能修改实例站点设置。'
    if (error.status === 413) return '图标文件超过 4MB 上限，请压缩后重试。'
    try {
      const body = JSON.parse(error.body) as { error?: string; message?: string }
      if (typeof body.error === 'string' && body.error) return body.error
      if (typeof body.message === 'string' && body.message) return body.message
    } catch {
      /* Fallback to generic status text when non-JSON body is returned. */
    }
    return `保存失败（HTTP ${error.status}）`
  }
  return error instanceof Error ? error.message : '操作失败，请稍后重试。'
}

function pwaStatusText(pwa: PwaState): { label: string; tone: 'accent' | 'neutral'; detail: string } {
  if (pwa.desktopShell) {
    return {
      label: '桌面客户端',
      tone: 'neutral',
      detail: '当前正在桌面客户端中运行；用浏览器访问同一站点地址时，可将本实例安装为 PWA 应用。',
    }
  }
  if (pwa.installed) {
    return {
      label: '已以应用模式运行',
      tone: 'accent',
      detail: '当前窗口已通过 PWA 独立模式启动。修改实例名称或图标后，浏览器会随清单自动刷新或可在重新安装后同步。',
    }
  }
  if (pwa.canInstall) {
    return {
      label: '可一键安装',
      tone: 'accent',
      detail: '浏览器已就绪，点击下方按钮即可将当前实例安装到桌面或主屏幕，像原生应用一样独立启动。',
    }
  }
  if (!pwa.secureContext) {
    return {
      label: '需 HTTPS 或 localhost',
      tone: 'neutral',
      detail: '浏览器仅在 HTTPS 域名或 localhost 环境下开放 PWA 安装，请通过 HTTPS 反向代理或本机地址访问。',
    }
  }
  if (pwa.platform === 'android-chromium') {
    return {
      label: 'Android 安装到桌面',
      tone: 'neutral',
      detail: '在 Android Chrome / Edge 中点击右上角菜单「⋮ → 添加到主屏幕 / 安装应用」即可将当前实例直接安装到桌面，无需下载 APK。',
    }
  }
  if (pwa.platform === 'android-other') {
    return {
      label: 'Android 浏览器安装',
      tone: 'neutral',
      detail: '推荐使用 Android Chrome 或 Edge 访问当前站点，通过浏览器菜单「添加到主屏幕 / 安装应用」直接安装到桌面，无需下载 APK。',
    }
  }
  if (pwa.platform === 'ios-safari') {
    return {
      label: 'Safari 手动安装',
      tone: 'neutral',
      detail: '在 iPhone / iPad Safari 中点击底部「分享」按钮，再选择「添加到主屏幕」即可安装为独立应用。',
    }
  }
  if (pwa.platform === 'macos-safari') {
    return {
      label: 'Safari 添加到程序坞',
      tone: 'neutral',
      detail: '在 macOS Safari 中点击菜单栏「文件 → 添加到程序坞」或地址栏分享按钮即可安装为独立应用。',
    }
  }
  if (pwa.platform === 'chromium') {
    return {
      label: '支持浏览器安装',
      tone: 'neutral',
      detail: '如果浏览器未主动弹出安装提示，可点击地址栏右侧的安装图标，或在浏览器菜单中选择「安装应用 / 投放、保存和分享 → 安装」。',
    }
  }
  return {
    label: '支持 PWA 清单',
    tone: 'neutral',
    detail: '当前站点已提供完整的 Web App Manifest 与图标，可使用支持 PWA 的浏览器（Chrome、Edge、Safari 等）直接安装。',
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

  const [nameInput, setNameInput] = useState(site.customName ?? site.name)
  const [savingName, setSavingName] = useState(false)
  const [uploadingIcon, setUploadingIcon] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [statusMsg, setStatusMsg] = useState<string | null>(null)

  const syncedServerNameRef = useRef(site.customName ?? site.name)

  useEffect(() => {
    void refreshSiteSettings()
  }, [])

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
      notify('success', nextValue ? `实例名称已更新为「${updated.name}」` : `已恢复默认名称「${updated.defaultName}」`)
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
      const updated = applySiteSettings(await uploadSiteIcon(prepared))
      notify('success', updated.customIcon ? '站点图标已更新，并同步至浏览器标签与 PWA 清单' : '站点图标已更新')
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
      notify('success', '已恢复默认站点图标')
    } catch (err) {
      notify('error', errorMessage(err))
    } finally {
      setUploadingIcon(false)
    }
  }

  const handleInstallPwa = async () => {
    const outcome = await promptPwaInstall()
    if (outcome === 'accepted') {
      notify('success', `已开始安装「${site.name}」PWA 应用`)
    } else if (outcome === 'unavailable') {
      notify('error', '当前浏览器暂未提供一键安装弹窗，请使用浏览器地址栏或菜单中的安装入口。')
    }
  }

  const pwaInfo = pwaStatusText(pwa)

  return (
    <Panel title="实例站点">
      <p className="text-sm leading-relaxed text-muted">
        自定义当前实例的命名与站点图标，立即同步到浏览器标签页、收藏夹及 PWA 安装清单。
      </p>

      <div className="sl-site__preview" aria-label="站点品牌预览">
        <div className="sl-site__preview-icon">
          <img src={site.iconUrl} alt={previewName} width={48} height={48} />
        </div>
        <div className="sl-site__preview-meta">
          <div className="sl-site__preview-title">
            <span>{previewName}</span>
            {site.customName && <Badge tone="accent">自定义名称</Badge>}
            {site.customIcon && <Badge>自定义图标</Badge>}
          </div>
          <p className="sl-site__preview-sub">
            浏览器标签与 PWA 独立应用将使用此名称与图标
          </p>
        </div>
      </div>

      <form className="sl-site__card" onSubmit={event => void handleSaveName(event)}>
        <Field
          label="实例名称"
          hint={nameTooLong
            ? `实例名称不能超过 ${MAX_SITE_NAME_LENGTH} 个字符（当前 ${nameLength}）。`
            : `用于浏览器标签、主界面与 PWA 应用名称；留空或恢复默认将使用「${site.defaultName}」。`}
        >
          <input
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
        </Field>
        <div className="sl-site__actions">
          {(site.customName || (trimmedDraft && trimmedDraft !== site.defaultName)) && (
            <button
              type="button"
              className={btnQuiet()}
              disabled={busy}
              onClick={() => void handleResetName()}
            >
              恢复默认名称
            </button>
          )}
          <button
            type="submit"
            className={btnPrimary()}
            disabled={busy || nameTooLong || !nameChanged}
          >
            {savingName ? '保存中…' : '保存名称'}
          </button>
        </div>
      </form>

      <div className="sl-site__card">
        <div className="sl-site__icon-row">
          <button
            type="button"
            className="sl-site__icon-trigger"
            aria-label={site.customIcon ? '更换站点图标' : '上传站点图标'}
            disabled={busy}
            onClick={() => fileRef.current?.click()}
          >
            <img src={site.iconUrl} alt="" width={64} height={64} />
          </button>
          <div className="sl-site__icon-body">
            <p className="sl-settings-field__label">站点图标</p>
            <p className="sl-settings-field__hint">
              支持 PNG、JPEG、WebP、GIF 或 SVG（4MB 以内）。上传时自动居中裁切为方图并生成 192×192 与 512×512 PNG 供站点图标与 PWA 使用。
            </p>
            <div className="sl-site__icon-actions">
              <button
                type="button"
                className={btnPrimary('ui-btn--sm')}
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
          </div>
          <input
            ref={fileRef}
            type="file"
            accept="image/png,image/jpeg,image/webp,image/gif,image/svg+xml"
            hidden
            onChange={event => void handleIconSelect(event)}
          />
        </div>
      </div>

      <div className="sl-site__card sl-site__pwa">
        <div className="sl-site__pwa-head">
          <div className="min-w-0">
            <div className="sl-site__pwa-title">
              <p className="sl-settings-field__label">PWA 应用安装</p>
              <Badge tone={pwaInfo.tone === 'accent' ? 'accent' : 'default'}>{pwaInfo.label}</Badge>
            </div>
            <p className="sl-settings-field__hint">{pwaInfo.detail}</p>
          </div>
          {pwa.canInstall && !pwa.installed && !pwa.desktopShell && (
            <button
              type="button"
              className={btnPrimary()}
              disabled={pwa.installing}
              onClick={() => void handleInstallPwa()}
            >
              <AppIcon name="download" size={15} />
              {pwa.installing ? '正在打开安装…' : `安装「${site.name}」`}
            </button>
          )}
        </div>
        <div className="sl-site__pwa-meta">
          <span>独立窗口模式（standalone）</span>
          <span>动态清单：<code>/api/site/manifest.webmanifest</code></span>
          <span>离线提示保护：{pwa.swRegistered ? '已激活' : pwa.desktopShell ? '桌面端免启用' : '待浏览器就绪'}</span>
        </div>
      </div>

      {statusMsg && !error && (
        <p className="sl-site__status" role="status">{statusMsg}</p>
      )}
      {error && (
        <p className="sl-deploy__error" role="alert">{error}</p>
      )}
    </Panel>
  )
}
