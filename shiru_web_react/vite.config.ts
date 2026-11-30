import tailwindcss from '@tailwindcss/vite'
import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

export default defineConfig({
  plugins: [react(), tailwindcss()],
  server: {
    // Forward API calls to the Rust server, so the app can just fetch('/articles')
    proxy: {
      '/articles': 'http://localhost:3000',
      '/health': 'http://localhost:3000',
      '/thumb': 'http://localhost:3000',
      '/refresh': 'http://localhost:3000',
    },
  },
})
