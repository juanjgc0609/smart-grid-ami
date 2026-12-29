import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

// npm run dev: servidor de desarrollo en :5173 con /api redirigido al backend (:8090).
// npm run build: deja el sitio compilado en ../src/main/resources/static (lo sirve Spring Boot).
export default defineConfig({
  plugins: [react()],
  build: {
    outDir: '../src/main/resources/static',
    emptyOutDir: true,
  },
  server: {
    proxy: {
      '/api': { target: 'http://127.0.0.1:8090', changeOrigin: false },
    },
  },
})
