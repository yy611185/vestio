import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

export default defineConfig({
  envPrefix: 'VITE_', // 包含构建时注入的 VITE_APP_VERSION
  plugins: [react()],
  build: {
    rollupOptions: {
      output: {
        manualChunks: { react: ['react', 'react-dom/client'] },
      },
    },
  },
  server: { proxy: { '/api/': 'http://127.0.0.1:8000', '/mcp': 'http://127.0.0.1:8001' } },
})
