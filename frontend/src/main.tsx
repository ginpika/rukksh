import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { initAppearance } from './appearance'
import { initSiteSettings } from './site/siteStore'
import { initPwa } from './pwa/pwaStore'
import { trackPageHistory } from './shell/pageHistory'
import './index.css'
import './foundation.css'
import './components/rukkshAppearance.css'
import App from './App.tsx'

// 首帧前应用持久化主题与站点元信息，并尽早挂载 PWA 安装监听与 Service Worker
initAppearance()
initSiteSettings()
// The static Pages preview must never install the application worker at the host root.
if (import.meta.env.MODE !== 'pages') initPwa()
trackPageHistory()

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App />
  </StrictMode>,
)
