import { fileURLToPath } from 'node:url'
import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

export default defineConfig({
  base: './',
  mode: 'pages',
  plugins: [react()],
  build: {
    license: { fileName: 'licenses.txt' },
    rolldownOptions: {
      input: ['index.html', 'demo.html'].map(file => fileURLToPath(new URL(file, import.meta.url))),
    },
  },
})
