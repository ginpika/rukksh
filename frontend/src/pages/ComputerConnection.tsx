import { useEffect, useRef, useState } from 'react'
import { requestJson } from '../api/client'
import { apiFetch } from '../api/desktop'
import { terminalError } from '../api/terminal'
import { AppIcon } from '../components/AppIcon'
import FloatWindow from '../components/FloatWindow'

type Status = { desktopLocal: boolean; chromeConnected: boolean; windowCapture: boolean }
type CopyTarget = 'url' | 'extensions' | null

function PairSteps({
  copiedTarget,
  onCopyExtensions,
}: {
  copiedTarget: CopyTarget
  onCopyExtensions: () => void
}) {
  return (
    <ol className="workspace-computer__steps">
      <li>
        <span>点击下方「下载扩展」，解压得到 <code>rukksh-chrome-extension</code> 文件夹。</span>
      </li>
      <li>
        <span className="workspace-computer__step-inline">
          在个人 Chrome 地址栏打开 <code>chrome://extensions</code>
          <button
            type="button"
            className="workspace-computer__copy-chip"
            onClick={onCopyExtensions}
          >
            <AppIcon name={copiedTarget === 'extensions' ? 'check' : 'copy'} size={13} />
            {copiedTarget === 'extensions' ? '已复制' : '复制'}
          </button>
          ，开启右上角「开发者模式」，点击「加载已解压的扩展程序」选中该文件夹。
        </span>
      </li>
      <li>
        <span>点击下方「生成连接地址」，复制地址后粘贴到 Chrome 工具栏的 Rukksh 扩展弹窗中并点击「连接」。</span>
      </li>
    </ol>
  )
}

function ComputerConnectionWindow({ onClose }: { onClose: () => void }) {
  const [status, setStatus] = useState<Status | null>(null)
  const [connection, setConnection] = useState('')
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(true)
  const [copiedTarget, setCopiedTarget] = useState<CopyTarget>(null)
  const copyTimer = useRef<number | null>(null)

  useEffect(() => {
    let active = true
    requestJson<Status>('/api/computer')
      .then(next => { if (active) setStatus(next) })
      .catch((failure: unknown) => { if (active) setError(terminalError(failure)) })
      .finally(() => { if (active) setBusy(false) })
    return () => { active = false }
  }, [])

  // 生成连接地址后自动轮询连接状态，用户切到 Chrome 点击连接后无需手动刷新。
  useEffect(() => {
    if (!connection || !status?.desktopLocal || status.chromeConnected) return
    let active = true
    const timer = window.setInterval(() => {
      requestJson<Status>('/api/computer')
        .then(next => {
          if (!active) return
          setStatus(next)
          if (next.chromeConnected) setConnection('')
        })
        .catch(() => {})
    }, 2500)
    return () => {
      active = false
      window.clearInterval(timer)
    }
  }, [connection, status?.desktopLocal, status?.chromeConnected])

  useEffect(() => {
    return () => {
      if (copyTimer.current !== null) window.clearTimeout(copyTimer.current)
    }
  }, [])

  async function refreshStatus() {
    const next = await requestJson<Status>('/api/computer')
    setStatus(next)
    if (next.chromeConnected) setConnection('')
  }

  async function run(action: () => Promise<void>) {
    setBusy(true)
    setError('')
    try {
      await action()
    } catch (failure) {
      setError(terminalError(failure))
    } finally {
      setBusy(false)
    }
  }

  async function pair() {
    const result = await requestJson<{ connectionUrl: string }>('/api/computer/chrome/pair', { method: 'POST' })
    setConnection(result.connectionUrl)
    setCopiedTarget(null)
    await refreshStatus()
  }

  async function disconnect() {
    await requestJson('/api/computer/chrome/connection', { method: 'DELETE' })
    setConnection('')
    setCopiedTarget(null)
    await refreshStatus()
  }

  async function downloadExtension() {
    const response = await apiFetch('/api/computer/chrome/extension', { credentials: 'same-origin' })
    if (!response.ok) throw new Error('扩展下载失败，请重新组装后端运行时后重试')
    const url = URL.createObjectURL(await response.blob())
    const link = document.createElement('a')
    link.href = url
    link.download = 'rukksh-chrome-extension.zip'
    link.click()
    window.setTimeout(() => URL.revokeObjectURL(url), 1000)
  }

  async function copyText(text: string, target: Exclude<CopyTarget, null>) {
    if (!navigator.clipboard?.writeText) {
      setError('当前环境无法自动复制，请手动选中文本复制。')
      return
    }
    try {
      await navigator.clipboard.writeText(text)
      setError('')
      setCopiedTarget(target)
      if (copyTimer.current !== null) window.clearTimeout(copyTimer.current)
      copyTimer.current = window.setTimeout(() => setCopiedTarget(null), 2000)
    } catch {
      setError('复制失败，请手动选中文本复制。')
    }
  }

  const personalEnabled = Boolean(status?.desktopLocal && status.chromeConnected)
  const waitingForPair = Boolean(status?.desktopLocal && !status.chromeConnected && connection)

  return (
    <FloatWindow title="浏览器与本机窗口" width={640} onClose={onClose}>
      <div className="workspace-computer">
        <div className="workspace-computer__toolbar">
          <p>选择 Agent 在对话中访问网页的方式，以及是否允许后台截取本机应用窗口。</p>
          <button type="button" className="workspace-button" disabled={busy} onClick={() => void run(refreshStatus)}>
            <AppIcon name="refresh" />刷新状态
          </button>
        </div>

        <div className="workspace-computer__tip">
          <AppIcon name="about" size={15} />
          <p>
            <strong>和「Dashboard 内置浏览器」有什么区别？</strong>
            {' '}平时查资料、看公开网页、需要实时观看画面或开启「AI 随行」接管时，直接用 Dashboard 里的内置浏览器即可；只有需要<strong>沿用你系统个人 Chrome 的登录状态</strong>，或截取本机其他应用窗口时，才需要在这里配置。
          </p>
        </div>

        {error && <p className="workspace-computer__error" role="alert">{error}</p>}
        {!status && busy && <p role="status">正在读取当前环境状态…</p>}

        {status && (
          <div className="workspace-computer__sections">
            <section className="workspace-computer__section workspace-computer__section--featured">
              <div className="workspace-computer__heading">
                <div className="workspace-computer__title-group">
                  <AppIcon name="globe" size={16} />
                  <h3>个人 Chrome（系统浏览器）</h3>
                </div>
                <span
                  className="workspace-label workspace-label--status"
                  data-enabled={personalEnabled}
                >
                  <span className="workspace-status-dot" data-enabled={personalEnabled} />
                  {!status.desktopLocal
                    ? '仅桌面端本机模式'
                    : status.chromeConnected
                      ? '已连接'
                      : waitingForPair
                        ? '等待扩展连入'
                        : '未连接'}
                </span>
              </div>

              <div className="workspace-computer__tags">
                <span>复用你的登录态</span>
                <span>后台独立标签页</span>
                <span>桌面端专属</span>
              </div>

              <p>
                通过扩展让 Agent 操作你操作系统里正在运行的 Chrome，适合需要登录账号的内网、后台或网页任务。
              </p>

              <ul className="workspace-computer__boundaries">
                <li><strong>不打扰当前操作</strong>：不会移动鼠标、不切前台窗口，也不碰你原有的标签页。</li>
                <li><strong>不导出凭证</strong>：Cookie 和密码始终留在 Chrome 里，仅在扩展创建的后台标签页内操作。</li>
                <li><strong>随时接管</strong>：你一旦主动切到 Agent 打开的标签页，控制权就会立刻交还给你；不支持直接对标签页截图。</li>
              </ul>

              {!status.desktopLocal ? (
                <p className="workspace-computer__notice">
                  当前为 Web / 远程模式，为保护本机浏览器安全已禁用。请在本机启动桌面端并进入「本机模式」后进行配对。
                </p>
              ) : (
                <>
                  {!status.chromeConnected ? (
                    <div className="workspace-computer__guide">
                      <p className="workspace-computer__guide-title">首次使用只需 3 步</p>
                      <PairSteps
                        copiedTarget={copiedTarget}
                        onCopyExtensions={() => void copyText('chrome://extensions', 'extensions')}
                      />
                    </div>
                  ) : (
                    <p className="workspace-computer__notice workspace-computer__notice--ok">
                      已与你的个人 Chrome 建立连接。重启桌面端或手动断开后才需要重新配对。
                    </p>
                  )}

                  <div className="workspace-computer__actions">
                    <button type="button" className="workspace-button" disabled={busy} onClick={() => void run(downloadExtension)}>
                      <AppIcon name="download" />下载扩展
                    </button>
                    <button
                      type="button"
                      className={`workspace-button${status.chromeConnected ? '' : ' workspace-button--primary'}`}
                      disabled={busy}
                      onClick={() => void run(pair)}
                    >
                      <AppIcon name="link" />{status.chromeConnected ? '重新配对' : '生成连接地址'}
                    </button>
                    {status.chromeConnected && (
                      <button type="button" className="workspace-button" disabled={busy} onClick={() => void run(disconnect)}>
                        断开连接
                      </button>
                    )}
                  </div>

                  {connection && (
                    <div className="workspace-computer__address">
                      <div className="workspace-computer__address-head">
                        <label htmlFor="workspace-computer-pair-url">
                          连接地址（10 分钟内有效，仅限本机扩展使用）
                        </label>
                        <button
                          type="button"
                          className="workspace-computer__copy-chip"
                          onClick={() => void copyText(connection, 'url')}
                        >
                          <AppIcon name={copiedTarget === 'url' ? 'check' : 'copy'} size={13} />
                          {copiedTarget === 'url' ? '已复制' : '复制地址'}
                        </button>
                      </div>
                      <textarea
                        id="workspace-computer-pair-url"
                        readOnly
                        rows={2}
                        value={connection}
                        onFocus={event => event.target.select()}
                      />
                      {waitingForPair && (
                        <span className="workspace-computer__hint">
                          正在等待扩展连入… 在 Chrome 扩展弹窗点「连接」后，这里会自动更新为「已连接」。
                        </span>
                      )}
                    </div>
                  )}

                  {status.chromeConnected && (
                    <details className="workspace-computer__help">
                      <summary>重新安装或查看配对步骤</summary>
                      <PairSteps
                        copiedTarget={copiedTarget}
                        onCopyExtensions={() => void copyText('chrome://extensions', 'extensions')}
                      />
                    </details>
                  )}
                </>
              )}
            </section>

            <section className="workspace-computer__section">
              <div className="workspace-computer__heading">
                <div className="workspace-computer__title-group">
                  <AppIcon name="site" size={16} />
                  <h3>后台隔离浏览器（无需配对）</h3>
                </div>
                <span className="workspace-label workspace-label--status" data-enabled="true">
                  <span className="workspace-status-dot" data-enabled="true" />
                  始终可用
                </span>
              </div>
              <p>
                后端单独运行的无界面浏览器：完全空白、不带任何登录状态，也没有实时画面预览。未连接个人 Chrome 时，对话中的浏览器操作工具会默认使用它来打开公开网页、填表或截屏；如需一边看画面一边和 Agent 协作，请直接使用 Dashboard 里的内置浏览器。
              </p>
            </section>

            <section className="workspace-computer__section">
              <div className="workspace-computer__heading">
                <div className="workspace-computer__title-group">
                  <AppIcon name="snapshot" size={16} />
                  <h3>指定窗口截图</h3>
                </div>
                <span
                  className="workspace-label workspace-label--status"
                  data-enabled={Boolean(status.desktopLocal && status.windowCapture)}
                >
                  <span className="workspace-status-dot" data-enabled={Boolean(status.desktopLocal && status.windowCapture)} />
                  {!status.desktopLocal
                    ? '仅桌面端本机模式'
                    : status.windowCapture
                      ? '已就绪'
                      : '当前不可用'}
                </span>
              </div>
              <p>
                在对话中点名某个应用窗口，让 Agent 后台截取该窗口画面（不切前台、不移动鼠标），适合直接把其他软件的界面或报错发给 Agent 分析。
              </p>
              <p className="workspace-computer__meta">
                {!status.desktopLocal
                  ? 'Web / 远程模式无法读取本机桌面窗口。'
                  : status.windowCapture
                    ? '需要支持图像输入的模型；首次使用系统可能要求屏幕录制权限；窗口关闭或最小化时无法截取。'
                    : '当前运行环境不支持窗口截图，请使用 Windows / macOS 桌面端本机模式。'}
              </p>
            </section>
          </div>
        )}
      </div>
    </FloatWindow>
  )
}

export default function ComputerConnection() {
  const [open, setOpen] = useState(false)
  return (
    <>
      <button type="button" className="workspace-button" onClick={() => setOpen(true)}>
        <AppIcon name="globe" />浏览器与窗口
      </button>
      {open && <ComputerConnectionWindow onClose={() => setOpen(false)} />}
    </>
  )
}
