import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

export default defineConfig({
  plugins: [react()],
  server: {
    host: '127.0.0.1',
    port: 5173,
    strictPort: true,
    // The server checks the Host header, so the proxy rewrites it.
    proxy: { '/graphql': { target: 'http://127.0.0.1:8787', changeOrigin: true } },
  },
  // Its `?worker` imports only mean something to Vite itself, so it must not be bundled ahead of time.
  optimizeDeps: { exclude: ['graphiql/setup-workers/vite', '@graphiql/react/setup-workers/vite'] },
  build: { outDir: 'dist', target: 'es2024' },
  worker: { format: 'es' },
})
