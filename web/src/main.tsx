import '@fontsource-variable/archivo/wdth.css'
import './styles.css'
import { lazy, StrictMode, Suspense } from 'react'
import { createRoot } from 'react-dom/client'
import { App } from './ui/App'

// GraphiQL and its editor are several times larger than the rest, so they load only on their own page.
const Playground = lazy(() => import('./playground/Playground'))

const isPlayground = location.pathname.replace(/\/$/, '') === '/playground'

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    {isPlayground ? <Suspense fallback={<p className="empty">Loading the playground</p>}><Playground /></Suspense> : <App />}
  </StrictMode>,
)
