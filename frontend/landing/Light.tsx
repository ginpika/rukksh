import { useEffect, useRef } from 'react'
import { createLightField, type Scene } from './lightField'

export function Light() {
  const sky = useRef<HTMLCanvasElement>(null)
  useEffect(() => {
    const canvas = sky.current!
    const header = canvas.closest('header')!
    const button = header.querySelector('.download')!
    const demo = document.getElementById('demo')!
    const reduced = matchMedia('(prefers-reduced-motion: reduce)')
    let field = createLightField(canvas)
    let scene: Scene
    let visible = false
    let frame = 0
    let last = 0
    let time = 0
    const pointer = { x: 0, y: 0, active: false }
    const lens = { x: 0, y: 0, strength: 0 }

    function move(event: PointerEvent) {
      if (event.pointerType !== 'mouse' || reduced.matches) return
      const box = canvas.getBoundingClientRect()
      pointer.x = event.clientX - box.left
      pointer.y = event.clientY - box.top
      pointer.active = true
    }
    function leave() { pointer.active = false }

    function tick(now: number) {
      if (now - last >= 15) {
        const dt = last ? Math.min(now - last, 100) / 1000 : 0
        time += dt
        last = now
        const follow = lens.strength < .01 ? 1 : 1 - Math.exp(-dt * 10)
        lens.x += (pointer.x - lens.x) * follow
        lens.y += (pointer.y - lens.y) * follow
        lens.strength += (Number(pointer.active) - lens.strength) * (1 - Math.exp(-dt * 5))
        field.draw(scene, time, lens)
      }
      frame = requestAnimationFrame(tick)
    }
    function sync() {
      cancelAnimationFrame(frame)
      last = 0
      if (!scene) return
      if (reduced.matches) {
        time = Math.max(time, 7)
        lens.strength = 0
        leave()
        field.draw(scene, time, lens)
      } else if (visible && !document.hidden && !demo.querySelector('.wide')) {
        frame = requestAnimationFrame(tick)
      }
    }
    const resize = new ResizeObserver(() => {
      const box = canvas.getBoundingClientRect()
      const target = button.getBoundingClientRect()
      const rim = demo.getBoundingClientRect()
      scene = {
        width: box.width, height: box.height,
        x: target.left + target.width / 2 - box.left, buttonY: target.bottom - box.top,
        y: rim.top - box.top, left: rim.left - box.left, right: rim.right - box.left,
      }
      const ratio = Math.min(devicePixelRatio, 1.5, 1680 / box.width)
      canvas.width = Math.round(box.width * ratio)
      canvas.height = Math.round(box.height * ratio)
      canvas.parentElement!.style.setProperty('--source', scene.x + 'px')
      sync()
    })
    const viewport = new IntersectionObserver(([entry]) => {
      visible = entry.isIntersecting
      sync()
    })
    function restore() {
      field = createLightField(canvas)
      sync()
    }
    const lost = (e: Event) => { e.preventDefault(); cancelAnimationFrame(frame) }
    const expanded = new MutationObserver(sync)
    expanded.observe(demo.querySelector('.demo-window')!, { attributes: true, attributeFilter: ['class'] })
    resize.observe(canvas)
    resize.observe(button)
    resize.observe(demo)
    viewport.observe(canvas)
    header.addEventListener('pointermove', move)
    header.addEventListener('pointerleave', leave)
    canvas.addEventListener('webglcontextlost', lost)
    canvas.addEventListener('webglcontextrestored', restore)
    reduced.addEventListener('change', sync)
    document.addEventListener('visibilitychange', sync)
    return () => {
      cancelAnimationFrame(frame)
      field.dispose()
      expanded.disconnect()
      resize.disconnect()
      viewport.disconnect()
      header.removeEventListener('pointermove', move)
      header.removeEventListener('pointerleave', leave)
      canvas.removeEventListener('webglcontextlost', lost)
      canvas.removeEventListener('webglcontextrestored', restore)
      reduced.removeEventListener('change', sync)
      document.removeEventListener('visibilitychange', sync)
    }
  }, [])
  return <div className="sky" aria-hidden="true"><canvas ref={sky}/></div>
}
