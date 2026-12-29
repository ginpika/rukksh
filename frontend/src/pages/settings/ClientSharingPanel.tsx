import { useEffect, useState } from 'react'
import { AlertCircle, ExternalLink } from 'lucide-react'
import { clientContext, clientSharing, openStorageSettings, type ClientContext, type ClientSharing } from '../../api/clientEnvironment'
import { isDesktopShell } from '../../api/desktop'
import { Switch } from '../../components/Switch'
import { Panel } from '../../components/SettingsFields'

type SharingError = {
  title: string
  detail: string
  canOpenSettings: boolean
}

function classifySharingError(error: unknown, mode: 'load' | 'save', macDesktop: boolean): SharingError {
  const message = error instanceof Error ? error.message : typeof error === 'string' ? error : ''
  if (/not allowed by acl|not allowed on|不支持设备信息|allow-desktop-client/i.test(message)) {
    return {
      title: mode === 'load' ? '无法读取共享设置' : '未能保存共享设置',
      detail: '当前桌面客户端未授权设备信息接口，请更新或重启 Rukksh 后重试。',
      canOpenSettings: false,
    }
  }
  if (/仅限当前实例|实例不可用/.test(message)) {
    return {
      title: '当前页面无法访问设备信息',
      detail: '请返回 Rukksh 启动页并重新进入当前实例后再试。',
      canOpenSettings: false,
    }
  }
  return {
    title: mode === 'load' ? '无法读取共享设置' : '未能保存共享设置',
    detail: macDesktop
      ? '请检查「系统设置 → 隐私与安全性 → 文件与文件夹」中的权限，配置完成后重启 Rukksh。'
      : '请检查本地存储权限或浏览器隐私设置，完成后重启或刷新 Rukksh。',
    canOpenSettings: macDesktop,
  }
}

function LocalPreview() {
  const [data, setData] = useState<ClientContext>()
  useEffect(() => {
    let active = true
    void clientContext().then(value => { if (active) setData(value) })
    return () => { active = false }
  }, [])
  if (!data) return null
  const values = [
    data.share.basic && (data.client === 'desktop' ? '桌面端' : '网页端'),
    [data.browser, data.browserVersion].filter(Boolean).join(' '),
    [data.os, data.osVersion].filter(Boolean).join(' '),
    data.timeZone, data.family, data.model, data.chip, data.architecture,
    data.logicalProcessors && `${data.logicalProcessors} 个逻辑核心`,
    data.share.proxy && (data.proxySignal === 'system' ? '系统代理已配置'
      : data.proxySignal === 'environment' ? '已设置代理环境变量' : '代理状态未知'),
    data.share.ip && '连接 IP 由服务器补充',
  ].filter(Boolean)
  return (
    <div className="rounded-lg border border-line px-4 py-3" aria-live="polite">
      <p className="text-xs font-semibold text-muted">本机预览</p>
      <p className="mt-1 break-words text-sm leading-relaxed text-fg">{values.join(' · ')}</p>
    </div>
  )
}

export default function ClientSharingPanel() {
  const [sharing, setSharing] = useState<ClientSharing>()
  const [saving, setSaving] = useState(false)
  const [openingSettings, setOpeningSettings] = useState(false)
  const [settingsNote, setSettingsNote] = useState('')
  const [error, setError] = useState<SharingError | null>(null)
  const desktop = isDesktopShell()
  const macDesktop = desktop && typeof navigator !== 'undefined' && /Mac/i.test(navigator.platform)
  useEffect(() => {
    clientSharing()
      .then(setSharing)
      .catch(err => setError(classifySharingError(err, 'load', macDesktop)))
  }, [macDesktop])

  async function update(key: keyof ClientSharing, checked: boolean) {
    if (!sharing || saving) return
    setSaving(true)
    setError(null)
    setSettingsNote('')
    try {
      setSharing(await clientSharing({ ...sharing, [key]: checked }))
    } catch (err) {
      setError(classifySharingError(err, 'save', macDesktop))
    } finally {
      setSaving(false)
    }
  }

  async function handleOpenSettings() {
    if (openingSettings) return
    setOpeningSettings(true)
    setSettingsNote('')
    try {
      await openStorageSettings()
      setSettingsNote('已打开系统设置。完成权限配置后，请重启 Rukksh。')
    } catch (err) {
      const msg = err instanceof Error ? err.message : typeof err === 'string' ? err : ''
      setSettingsNote(msg || '无法直接打开系统设置，请手动前往「系统设置 → 隐私与安全性 → 文件与文件夹」。')
    } finally {
      setOpeningSettings(false)
    }
  }

  const items: [keyof ClientSharing, string, string][] = [
    ['basic', '基本信息', '共享时区、客户端、浏览器与操作系统。智能体默认按设备时区查询待办，关闭后按服务器时区查询。'],
    ['hardware', '详细硬件', desktop
      ? '共享处理器架构和逻辑核心数。macOS 还可提供电脑型号和芯片名称。'
      : '共享浏览器提供的处理器架构、逻辑核心数和设备型号。网页通常无法识别 Mac 的具体机型和芯片。'],
    ['proxy', '代理线索', desktop
      ? '检查代理环境变量和 macOS 系统代理开关。只共享配置线索，无法确认本次连接是否经过代理。'
      : '网页无法读取系统代理设置。使用桌面端可共享代理配置线索。'],
    ['ip', '连接 IP', '共享服务器或受信网关看到的 IP。本机部署通常只显示回环地址。'],
  ]
  return (
    <Panel title="设备信息">
      {error && (
        <div role="alert" className="sl-client-alert">
          <AlertCircle className="sl-client-alert__icon" size={16} aria-hidden="true" />
          <div className="sl-client-alert__body">
            <p className="sl-client-alert__title">{error.title}</p>
            <p className="sl-client-alert__detail">{error.detail}</p>
            {error.canOpenSettings && (
              <div className="sl-client-alert__actions">
                <button
                  type="button"
                  className="ui-btn ui-btn--sm sl-client-alert__btn"
                  disabled={openingSettings}
                  onClick={() => void handleOpenSettings()}
                >
                  <ExternalLink size={13} aria-hidden="true" />
                  <span>{openingSettings ? '正在打开…' : '打开系统设置'}</span>
                </button>
              </div>
            )}
            {settingsNote && <p className="sl-client-alert__note">{settingsNote}</p>}
          </div>
        </div>
      )}
      <p className="text-sm leading-relaxed text-muted">
        所选信息随单聊和群聊消息发送到服务器，智能体调用工具时会提供给当前模型。回复中提及的信息会随对话保存。
      </p>
      <div className="divide-y divide-line">
        {items.map(([key, title, hint]) => (
          <div key={key} className="flex items-center justify-between gap-4 py-4">
            <div className="min-w-0">
              <p className="text-base font-semibold text-fg">{title}</p>
              <p className="mt-1 text-sm leading-relaxed text-muted">{hint}</p>
            </div>
            <Switch ariaLabel={title} checked={!!sharing?.[key]} disabled={!sharing || saving || (key === 'proxy' && !desktop)}
              onChange={checked => void update(key, checked)} />
          </div>
        ))}
      </div>
      {sharing && !saving && Object.values(sharing).some(Boolean) && (
        <LocalPreview key={JSON.stringify(sharing)} />
      )}
      <p className="mt-3 text-sm text-muted">设置保存在当前{desktop ? '客户端' : '浏览器'}，仅对本站生效，从下一条消息开始应用。</p>
    </Panel>
  )
}
