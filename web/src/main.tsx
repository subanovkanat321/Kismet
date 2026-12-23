import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
// Шрифты лежат вместе с сайтом, а не на чужом сервере: быстрее и никто не видит, кто заходил.
import '@fontsource-variable/onest'
// Оформление ставится до первой отрисовки, поэтому модуль подключён раньше остальных
import './theme'
import './i18n'
import './index.css'
import App from './App.tsx'

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App />
  </StrictMode>,
)
