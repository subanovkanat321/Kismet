import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
// Шрифты лежат вместе с сайтом, а не на чужом сервере: быстрее и никто не видит, кто заходил.
import '@fontsource-variable/onest'
// Оформление ставится до первой отрисовки, поэтому модуль подключён раньше остальных
import './theme'
import { ready } from './i18n'
import './index.css'
import App from './App.tsx'

// Рисуем, когда словарь выбранного языка на месте: киргизский скачивается отдельным файлом
// (см. i18n/index.ts). Раньше начинать незачем: без словаря показать всё равно нечего
void ready.then(() => {
  createRoot(document.getElementById('root')!).render(
    <StrictMode>
      <App />
    </StrictMode>,
  )
})
