import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter } from 'react-router'
import Layout from './components/Layout'
import './index.css'

// Offline support (public/sw.js). Not in development: it would cache Vite's dev files.
if (import.meta.env.PROD && 'serviceWorker' in navigator) {
  window.addEventListener('load', () => navigator.serviceWorker.register('/sw.js'))
}

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <BrowserRouter>
      {/* The pages and their addresses are in Layout */}
      <Layout />
    </BrowserRouter>
  </StrictMode>,
)
