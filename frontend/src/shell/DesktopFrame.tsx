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
  const mac = typeof navigator !== 'undefined' && /Mac/i.test(navigator.platform)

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
    )
    return () => {
      delete document.body.dataset.df
    }
  }, [])

  /* macOS 原生窗口外观跟随应用明暗档同步，保证失焦灰态与系统边框配色一致 */
  useEffect(() => {
    if (mac) setWindowTheme(scheme)
  }, [mac, scheme])

  /* 最大化 / macOS 全屏状态可能被系统拖拽 / 双击 / 贴边 / 原生绿灯改变，靠 resize 事件回读 */
  useEffect(() => {
    let alive = true
    const sync = () => {
      if (!mac) {
        isWindowMaximized().then((next) => {
          if (alive) setMaximized(next)
        })
        return
      }
      isWindowFullscreen().then((next) => {
        if (alive) setFullscreen(next)
      })
    }
    sync()
    window.addEventListener('resize', sync)
    return () => {
      alive = false
      window.removeEventListener('resize', sync)
    }
  }, [mac])

  return (
    <div
      className={`df${maximized ? ' df--maximized' : ''}${fullscreen ? ' df--fullscreen' : ''}${mac ? ' df--mac' : ''}`}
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
