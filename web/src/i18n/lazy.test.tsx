import { act, cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import App from '../App'
import i18n from './index'

// Киргизский словарь — отдельный файл: он скачивается, только когда понадобился.
// Первый тест должен идти первым в файле: после него словарь уже загружен.
const fetchMock = vi.fn()

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock)
  vi.stubGlobal('scrollTo', vi.fn())
  fetchMock.mockImplementation(() =>
    Promise.resolve(new Response(JSON.stringify({ id: null, role: null, mustChangePassword: false }), { status: 200 })),
  )
})

afterEach(async () => {
  cleanup()
  fetchMock.mockReset()
  vi.restoreAllMocks()
  await i18n.changeLanguage('ru')
})

function open(path: string) {
  window.history.pushState({}, '', path)
  render(<App />)
}

test('киргизский словарь не загружен, пока сайт на русском; «Кыр» сначала скачивает его и только потом меняет язык', async () => {
  open('/login')
  expect(i18n.hasResourceBundle('ky', 'translation')).toBe(false)
  // Файл шрифта с буквами ң, ө, ү русскому сайту не нужен
  const letters = () => document.head.querySelectorAll('link[rel="preload"][as="font"][href*="cyrillic-ext"]')
  expect(letters()).toHaveLength(0)

  fireEvent.click(screen.getByRole('button', { name: 'Кыр' }))
  // Словарь ещё в пути: страница остаётся русской — без пустых мест и имён ключей
  expect(screen.getByRole('heading', { level: 1 }).textContent).toBe('Вход')
  expect(i18n.language).toBe('ru')

  expect(await screen.findByRole('heading', { level: 1, name: 'Кирүү' })).toBeTruthy()
  expect(i18n.hasResourceBundle('ky', 'translation')).toBe(true)
  expect(document.documentElement.lang).toBe('ky')
  // Вместе со словарём браузер начал качать и эти буквы — один раз
  expect(letters()).toHaveLength(1)
  expect(letters()[0].getAttribute('crossorigin')).toBe('anonymous')
})

// В режиме «инкогнито» некоторые браузеры запрещают хранилище. Выбор языка тогда не запомнится,
// но сам язык должен переключиться
test('хранилище в браузере запрещено: язык всё равно переключается', async () => {
  vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
    throw new DOMException('The operation is insecure.', 'SecurityError')
  })
  open('/login')

  await act(() => i18n.changeLanguage('ky'))

  expect(screen.getByRole('heading', { level: 1 }).textContent).toBe('Кирүү')
})
