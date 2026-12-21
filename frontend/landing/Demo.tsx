import { useEffect, useRef, useState } from 'react'
import { Maximize2, Minimize2, RotateCcw } from 'lucide-react'
import './demo.css'

export function Demo({ zh }: { zh: boolean }) {
  const [generation, reset] = useState(0)
  const [wide, expand] = useState(false)
  const frame = useRef<HTMLIFrameElement>(null)
  const title = 'DEMO'
  const resize = wide ? zh ? '还原' : 'Restore' : zh ? '放大演示' : 'Expand demo'
  const reload = zh ? '重置演示' : 'Reset demo'

  useEffect(() => {
    if (!wide) return
    const exit = (e: KeyboardEvent) => {
      if (e.key === 'Escape' && !e.defaultPrevented) expand(false)
    }
    const child = frame.current?.contentWindow
    window.addEventListener('keydown', exit)
    child?.addEventListener('keydown', exit)
    return () => {
      window.removeEventListener('keydown', exit)
      child?.removeEventListener('keydown', exit)
    }
  }, [wide, generation])

  return <section className="demo-slot" id="demo" aria-label={title}>
    <div className={'demo-window' + (wide ? ' wide' : '')}>
      <div className="demo-bar">
        <span><i/>{title}</span>
        <button className="icon" title={reload} aria-label={reload} onClick={() => reset(n => n + 1)}><RotateCcw/></button>
        <button className="icon" title={resize} aria-label={resize} onClick={() => expand(!wide)}>
          {wide ? <Minimize2/> : <Maximize2/>}
        </button>
      </div>
      <iframe key={generation} ref={frame} title="Rukksh" src="./demo.html"
        allow="microphone 'none'; camera 'none'; geolocation 'none'" />
    </div>
  </section>
}
