/* Rukksh PWA Service Worker: network-first navigation with offline fallback, cache-first immutable assets, zero API interception. */
const CACHE_NAME = 'rukksh-pwa-v2'
const MAX_ASSET_ENTRIES = 80

const OFFLINE_HTML = `<!doctype html>
<html lang="zh-CN">
<head>
  <meta charset="UTF-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
  <title>连接已断开</title>
  <style>
    :root { color-scheme: light dark; }
    body {
      margin: 0;
      min-height: 100vh;
      display: grid;
      place-items: center;
      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif;
      background: #f6f8fa;
      color: #1f2328;
      padding: 24px;
    }
    @media (prefers-color-scheme: dark) {
      body { background: #101213; color: #e6edf3; }
      .card { background: #161b22; border-color: #30363d; }
      p { color: #8b949e; }
    }
    .card {
      max-width: 380px;
      width: 100%;
      padding: 28px 24px;
      border-radius: 14px;
      border: 1px solid #d1d9e0;
      background: #ffffff;
      text-align: center;
    }
    h1 { margin: 0 0 8px; font-size: 18px; }
    p { margin: 0 0 20px; font-size: 14px; line-height: 1.6; color: #59636e; }
    button {
      height: 36px;
      padding: 0 18px;
      border: 0;
      border-radius: 8px;
      background: #0969da;
      color: #ffffff;
      font-size: 14px;
      font-weight: 600;
      cursor: pointer;
    }
  </style>
</head>
<body>
  <main class="card">
    <h1>暂时无法连接到实例</h1>
    <p>请检查网络连接或确认服务已启动，然后重试。</p>
    <button type="button" onclick="location.reload()">重新加载</button>
  </main>
</body>
</html>`

self.addEventListener('install', event => {
  event.waitUntil(self.skipWaiting())
})

self.addEventListener('activate', event => {
  event.waitUntil(
    caches.keys()
      .then(keys => Promise.all(keys.filter(key => key.startsWith('rukksh-pwa-') && key !== CACHE_NAME).map(key => caches.delete(key))))
      .then(() => self.clients.claim()),
  )
})

async function trimCache(cache) {
  const keys = await cache.keys()
  if (keys.length <= MAX_ASSET_ENTRIES) return
  const excess = keys.slice(0, keys.length - MAX_ASSET_ENTRIES)
  await Promise.all(excess.map(req => cache.delete(req)))
}

self.addEventListener('fetch', event => {
  const { request } = event
  if (request.method !== 'GET') return

  const url = new URL(request.url)
  if (url.origin !== self.location.origin) return

  // Never intercept API, WebSocket, manifest, or service worker updates.
  if (
    url.pathname.startsWith('/api/')
    || url.pathname.startsWith('/ws/')
    || url.pathname === '/manifest.webmanifest'
    || url.pathname === '/sw.js'
  ) {
    return
  }

  // Hashed Vite assets under /assets/ are safe to serve cache-first.
  if (url.pathname.startsWith('/assets/')) {
    event.respondWith(
      caches.open(CACHE_NAME).then(async cache => {
        const cached = await cache.match(request)
        if (cached) return cached
        const response = await fetch(request)
        if (response && response.ok && response.type === 'basic') {
          void cache.put(request, response.clone()).then(() => trimCache(cache))
        }
        return response
      }),
    )
    return
  }

  // Document navigations stay network-first so SSO redirects and fresh deploys always apply.
  if (request.mode === 'navigate') {
    event.respondWith(
      fetch(request).catch(() => new Response(OFFLINE_HTML, {
        status: 200,
        headers: { 'Content-Type': 'text/html; charset=UTF-8' },
      })),
    )
  }
})
