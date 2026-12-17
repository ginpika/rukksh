import { useEffect, useState } from 'react'
import { clientContext, clientSharing, type ClientContext, type ClientSharing } from '../../api/clientEnvironment'
import { isDesktopShell } from '../../api/desktop'
import { Switch } from '../../components/Switch'
import { settingsKit as kit } from './SettingsKit'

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
  const [error, setError] = useState('')
  const desktop = isDesktopShell()
  useEffect(() => {
    clientSharing().then(setSharing).catch(() => setError('无法读取共享设置，请检查本地存储权限或更新客户端。'))
  }, [])

  async function update(key: keyof ClientSharing, checked: boolean) {
    if (!sharing || saving) return
    setSaving(true)
    setError('')
    try {
      setSharing(await clientSharing({ ...sharing, [key]: checked }))
    } catch {
      setError('未能保存，请重试。')
    } finally {
      setSaving(false)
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
    <kit.Panel title="设备信息">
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
      {error && <p role="alert" className="text-sm text-danger">{error}</p>}
    </kit.Panel>
  )
}
