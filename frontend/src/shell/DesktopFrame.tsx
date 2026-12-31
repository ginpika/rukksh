/** 桌面无边框窗口只提供拖拽、缩放与系统按钮，所有路由共用同一布局。 */
import { AppIcon } from '../components/AppIcon'
import { useAppearance } from '../appearance'
import { useEffect, useLayoutEffect, useState, type ReactNode } from 'react'
import {
  closeWindow,
  isWindowFullscreen,
  isWindowMaximized,
  minimizeWindow,
  resizeWindow,
  setWindowTheme,
  toggleMaximizeWindow,
} from '../api/desktop'
import './desktopFrame.css'

/** 窗缘热区方位，取值与 plugin:window|start_resize_dragging 的 ResizeDirection 一致 */
const EDGES = [
  'North',
  'South',
  'West',
  'East',
  'NorthWest',
  'NorthEast',
  'SouthWest',
  'SouthEast',
] as const

export function DesktopFrame({ children }: { children: ReactNode }) {
  const [maximized, setMaximized] = useState(false)
  const [fullscreen, setFullscreen] = useState(false)
  const { scheme } = useAppearance()
  const platform = typeof navigator !== 'undefined' ? navigator.platform : ''
  const mac = /Mac/i.test(platform)
  const windows = /^Win/i.test(platform)
  const platformClass = mac ? ' df--mac' : windows ? ' df--windows' : ''

  /* 页面整体让出底色（见 desktopFrame.css 的 body[data-df]）：窗口是透明的，桌面要从
     外壳的圆角外透出来。用 layout effect 赶在首帧前挂上，
     免得先闪一帧不透明的 --c-bg */
  useLayoutEffect(() => {
    document.body.dataset.df = 'on'
    /* 首帧骨架（index.html 预置）到位即撤：形状与外壳一致，撤下时看不出变化。
       先挂 data-df 把底让给桌面、再撤骨架，中间不会闪出一帧不透明底 */
    document.getElementById('rukksh-df-skeleton')?.remove()
    document.documentElement.classList.remove(
      'rukksh-df-skeleton',
      'rukksh-df-conversation',
      'rukksh-df-mac',
      'rukksh-df-windows',
    )
    return () => {
      delete document.body.dataset.df
    }
  }, [])

  /* macOS 原生窗口外观跟随应用明暗档同步，保证失焦灰态与系统边框配色一致 */
  useEffect(() => {
    if (mac) setWindowTheme(scheme)
  }, [mac, scheme])

  /* macOS 退出全屏的 resize 可能仍读到全屏状态，动画完成后由原生窗口通知复核。 */
  useEffect(() => {
    let revision = 0
    const sync = () => {
      const current = ++revision
      const state = mac ? isWindowFullscreen() : isWindowMaximized()
      state.then((next) => {
        if (current !== revision) return
        if (mac) setFullscreen(next)
        else setMaximized(next)
      })
    }
    sync()
    window.addEventListener('resize', sync)
    if (mac) window.addEventListener('rukksh:fullscreenchange', sync)
    return () => {
      revision++
      window.removeEventListener('resize', sync)
      if (mac) window.removeEventListener('rukksh:fullscreenchange', sync)
    }
  }, [mac])

  return (
    <div
      className={`df${platformClass}${maximized ? ' df--maximized' : ''}${fullscreen ? ' df--fullscreen' : ''}`}
    >
      <div className="df__stage">
        <div className="df__titlebar">
          <div className="df__drag" data-tauri-drag-region />
          {!mac && (
            <div className="df__win">
              <button
                type="button"
                className="df__wbtn df__wbtn--minimize"
                title="最小化"
                aria-label="最小化"
                onClick={minimizeWindow}
              >
                <AppIcon name="minimize" />
              </button>
              <button
                type="button"
                className="df__wbtn df__wbtn--maximize"
                title={maximized ? '还原' : '最大化'}
                aria-label={maximized ? '还原' : '最大化'}
                onClick={() => toggleMaximizeWindow().then(setMaximized)}
              >
                {maximized ? (
                  <AppIcon name="restore" />
                ) : (
                  <AppIcon name="square" />
                )}
              </button>
              <button
                type="button"
                className="df__wbtn df__wbtn--close"
                title="关闭"
                aria-label="关闭"
                onClick={closeWindow}
              >
                <AppIcon name="close" />
              </button>
            </div>
          )}
        </div>

        <div className="df__view">{children}</div>
      </div>

      {/* 窗缘热区：非 macOS 无边框窗口系统不再给缩放热区，这里补一圈透明热区；macOS 由原生窗口负责 */}
      {!mac && (
        <div className="df__resize" aria-hidden="true">
          {EDGES.map((dir) => (
            <i
              key={dir}
              data-dir={dir}
              onPointerDown={(e) => {
                if (e.button !== 0) return
                e.preventDefault()
                resizeWindow(dir)
              }}
            />
          ))}
        </div>
      )}
    </div>
  )
}
