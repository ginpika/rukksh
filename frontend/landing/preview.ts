import icon from '../public/icon-128x128.png'
import welcome from '../public/config/welcome.json'
import { demoApi } from './fixtures'

// The app normally contains wheel events inside its own scroll panes. While
// embedded, pass vertical wheel/trackpad motion to the landing page instead.
const demoWindow = window.frameElement?.closest('.demo-window')
if (demoWindow) {
  window.addEventListener('wheel', event => {
    if (demoWindow.classList.contains('wide') || event.ctrlKey || event.metaKey || !event.deltaY) return
    event.preventDefault()
    event.stopPropagation()
    const unit = event.deltaMode === WheelEvent.DOM_DELTA_PAGE ? window.parent.innerHeight
      : event.deltaMode === WheelEvent.DOM_DELTA_LINE ? 16 : 1
    window.parent.scrollBy({ top: event.deltaY * unit, behavior: 'instant' })
  }, { capture: true, passive: false })
}

// Use disposable preferences even when Pages shares its origin with other sites.
function ephemeralStorage(): Storage {
  const values = new Map<string, string>()
  return {
    get length() { return values.size },
    clear: () => values.clear(),
    getItem: key => values.get(key) ?? null,
    setItem: (key, value) => { values.set(key, String(value)) },
    removeItem: key => { values.delete(key) },
    key: index => [...values.keys()][index] ?? null,
  }
}
for (const name of ['localStorage', 'sessionStorage']) {
  Object.defineProperty(window, name, { value: ephemeralStorage() })
}
localStorage.setItem('rukksh.theme.v4', JSON.stringify({ v: 4, themeId: 'old', schemeMode: 'dark' }))
localStorage.setItem('rukksh.agent.lastSession', 'orbit')
const site = { name: 'Rukksh', defaultName: 'Rukksh', customIcon: true, iconVersion: 'preview',
  iconUrl: new URL(icon, location.href).pathname }
localStorage.setItem('rukksh.site.v1', JSON.stringify(site))

const fetchAsset = window.fetch.bind(window)
window.fetch = async (input, init) => {
  const url = new URL(input instanceof Request ? input.url : input, location.href)
  if (url.origin === location.origin) {
    if (url.pathname === '/api/site') return Response.json(site)
    if (url.pathname.startsWith('/api/')) return demoApi(new Request(input, init))
    if (url.pathname.endsWith('/config/welcome.json')) return Response.json(welcome)
    if (url.pathname.endsWith('.json') && (!init?.method || init.method === 'GET')) return fetchAsset(input, init)
  }
  return Response.json({ message: '演示环境不连接外部服务' }, { status: 403 })
}

// Install the fake transport before any application module reads its preferences.
void import('../src/main')
