import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

// 品牌信息来自仓库根目录 branding.json，构建期注入 index.html 的标题
const branding = JSON.parse(
  readFileSync(fileURLToPath(new URL('../branding.json', import.meta.url)), 'utf-8'),
)

// https://vite.dev/config/
export default defineConfig({
  // Unknown paths must not fall back to index.html. Browser navigation uses fragments.
  appType: 'mpa',
  plugins: [
    react(),
    {
      name: 'branding-title',
      transformIndexHtml(html) {
        return html.replaceAll('__BRAND_TITLE__', () => branding.displayName)
      },
    },
  ],
  server: {
    port: 5173,
    proxy: {
      // dev：前端同源走 /api，由 vite 代理到 rukksh backend
      '/api': {
        target: process.env.VITE_DEV_API ?? 'http://localhost:18081',
        changeOrigin: true,
      },
      '/manifest.webmanifest': {
        target: process.env.VITE_DEV_API ?? 'http://localhost:18081',
        changeOrigin: true,
      },
      '/ws': {
        target: process.env.VITE_DEV_API ?? 'http://localhost:18081',
        changeOrigin: true,
        ws: true,
      },
    },
    allowedHosts:[
      'local.rukksh.ginpika.cc'
    ]
  },
})
