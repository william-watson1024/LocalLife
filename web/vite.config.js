import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath, URL } from 'node:url'

export default defineConfig({
  plugins: [vue()],
  resolve: { alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) } },
  test: {
    environment: 'jsdom',
    include: ['test/**/*.spec.js'],
    restoreMocks: true,
    clearMocks: true
  },
  server: {
    port: 5173,
    proxy: {
      // Python Agent service owns /api/agent; everything else stays on the Java backend.
      '/api/agent': { target: 'http://127.0.0.1:8000', changeOrigin: true },
      '/api': { target: 'http://127.0.0.1:8080', changeOrigin: true }
    }
  }
})