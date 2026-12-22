import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, expect, test } from 'vitest'
import App from './App'
import i18n from './i18n'

afterEach(async () => {
  cleanup()
  await i18n.changeLanguage('ru')
})

test('по умолчанию русский, кнопка переключает на киргизский и запоминает выбор', async () => {
  render(<App />)
  expect(screen.getByText('Знакомства для брака')).toBeTruthy()

  fireEvent.click(screen.getByRole('button', { name: 'Кыргызча' }))

  expect(await screen.findByText('Нике үчүн таанышуу')).toBeTruthy()
  expect(document.documentElement.lang).toBe('ky')
  expect(localStorage.getItem('kismet.language')).toBe('ky')
})
