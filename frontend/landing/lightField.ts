import fragment from './light.frag?raw'

export interface Scene {
  width: number
  height: number
  x: number
  buttonY: number
  y: number
  left: number
  right: number
}

interface Field {
  draw: (scene: Scene, time: number, lens: { x: number, y: number, strength: number }) => void
  dispose: () => void
}

const vertex = `#version 300 es
void main() {
  vec2 p = vec2(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0);
  gl_Position = vec4(p, 0.0, 1.0);
}`

export function createLightField(canvas: HTMLCanvasElement): Field {
  const gl = canvas.getContext('webgl2', { alpha: false, antialias: false, depth: false })
  if (!gl) return canvasField(canvas)
  const program = gl.createProgram()!
  for (const [kind, source] of [[gl.VERTEX_SHADER, vertex], [gl.FRAGMENT_SHADER, fragment]] as const) {
    const shader = gl.createShader(kind)!
    gl.shaderSource(shader, source)
    gl.compileShader(shader)
    gl.attachShader(program, shader)
    gl.deleteShader(shader)
  }
  gl.linkProgram(program)
  if (!gl.getProgramParameter(program, gl.LINK_STATUS)) {
    console.warn('Light shader unavailable', gl.getProgramInfoLog(program))
    gl.deleteProgram(program)
    // The canvas is already bound to WebGL. Paint the fallback on a sibling.
    const fallback = document.createElement('canvas')
    canvas.after(fallback)
    const field = canvasField(fallback)
    return { draw: field.draw, dispose: () => fallback.remove() }
  }

  gl.useProgram(program)
  // Shuffle once, so each strand gets a distinct start time for the whole entrance.
  const delays = Array.from({ length: 6 }, (_, i) => i * .3)
  for (let i = delays.length - 1; i > 0; i--) {
    const j = Math.floor(Math.random() * (i + 1))
    const delay = delays[i]
    delays[i] = delays[j]
    delays[j] = delay
  }
  gl.uniform1fv(gl.getUniformLocation(program, 'strandDelay[0]'), delays)
  const [screen, source, frame, clock, cursor] = ['screen', 'source', 'frame', 'clock', 'cursor']
    .map(name => gl.getUniformLocation(program, name))
  return {
    draw(s, time, lens) {
      gl.viewport(0, 0, canvas.width, canvas.height)
      gl.uniform4f(screen, s.width, s.height, canvas.width, canvas.height)
      gl.uniform2f(source, s.x, s.buttonY)
      gl.uniform3f(frame, s.left, s.y, s.right)
      gl.uniform1f(clock, time)
      gl.uniform3f(cursor, lens.x, lens.y, lens.strength)
      gl.drawArrays(gl.TRIANGLES, 0, 3)
    },
    dispose: () => gl.deleteProgram(program),
  }
}

// A continuous light and falling dust for browsers without WebGL 2.
function canvasField(canvas: HTMLCanvasElement): Field {
  const c = canvas.getContext('2d')
  return {
    draw({ width, height, x, y, left, right }, time) {
      if (!c) return
      if (canvas.width < width) canvas.width = Math.ceil(width)
      if (canvas.height < height) canvas.height = Math.ceil(height)
      c.setTransform(canvas.width / width, 0, 0, canvas.height / height, 0, 0)
      c.clearRect(0, 0, width, height)
      c.beginPath()
      c.moveTo(x, 0)
      c.lineTo(x, y)
      c.moveTo(left, height)
      c.lineTo(left, y + 18)
      c.quadraticCurveTo(left, y, left + 18, y)
      c.lineTo(right - 18, y)
      c.quadraticCurveTo(right, y, right, y + 18)
      c.lineTo(right, height)
      c.shadowColor = '#c49aff'
      c.strokeStyle = '#f8eeff'
      c.lineWidth = Math.min(width / 80, 14)
      for (const blur of [80, 35, 14]) {
        c.shadowBlur = blur
        c.stroke()
      }
      c.shadowBlur = 0
      c.fillStyle = '#e5ddff9c'
      for (let i = 0; i < 440; i++) {
        const t = (i * .618 + time * (.23 + (i % 19) * .011)) % 1
        const dx = Math.sin(i * 41) * (i % 85)
        if (i % 3) c.fillRect(x + dx, t * y, 1, 1)
        else {
          const side = i % 2 ? left - Math.abs(dx) * .42 : right + Math.abs(dx) * .42
          c.fillRect(side, y + t * (height - y), 1, 3)
        }
      }
    },
    dispose: () => {},
  }
}
