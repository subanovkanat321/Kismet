import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import App from './App'
import { BRAND } from './brandName'

// Связь пропала и вернулась. Код страниц кабинета и панели менеджера — отдельные файлы;
// net.online решает, «скачиваются» ли они. Обычный React.lazy запомнил бы неудачу навсегда:
// раздел не открывался бы и со связью, пока человек не обновит страницу
const net = vi.hoisted(() => ({ online: false }))
vi.mock('./pages/app', async (importOriginal) => {
  if (!net.online) throw new Error('файл не скачался')
  return importOriginal()
})
vi.mock('./admin/Admin', async (importOriginal) => {
  if (!net.online) throw new Error('файл не скачался')
  return importOriginal()
})

const fetchMock = vi.fn()
const pageFailed = 'Страница не открылась. Проверьте связь и обновите страницу.'

/** Перейти по адресу внутри уже открытого сайта — как кнопкой «Назад» в браузере. */
function go(path: string) {
  act(() => {
    window.history.pushState({}, '', path)
    window.dispatchEvent(new PopStateEvent('popstate'))
  })
}

beforeEach(() => {
  net.online = false
  vi.stubGlobal('fetch', fetchMock)
  vi.stubGlobal('scrollTo', vi.fn())
  // React сам пишет пойманную ошибку в консоль; в выводе тестов она не нужна
  vi.spyOn(console, 'error').mockImplementation(() => undefined)
  fetchMock.mockImplementation((url: string) =>
    Promise.resolve(
      new Response(JSON.stringify(url === '/api/v1/auth/me' ? { id: 7, role: 'PARTICIPANT', mustChangePassword: false } : []), {
        status: 200,
      }),
    ),
  )
})

afterEach(() => {
  cleanup()
  fetchMock.mockReset()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

test('код раздела не скачался, а потом связь вернулась: раздел открывается при следующем заходе, без обновления страницы', async () => {
  window.history.pushState({}, '', '/cabinet')
  render(<App />)
  expect((await screen.findByRole('alert')).textContent).toBe(pageFailed)

  // Связи всё ещё нет: другой раздел тоже не открылся
  fireEvent.click(screen.getAllByRole('link', { name: 'Настройки' })[0])
  await waitFor(() => expect(window.location.pathname).toBe('/settings'))
  expect((await screen.findByRole('alert')).textContent).toBe(pageFailed)

  // Связь вернулась. Человек возвращается в раздел, который не открылся первым
  net.online = true
  fireEvent.click(screen.getAllByRole('link', { name: 'Кабинет' })[0])

  expect(await screen.findByRole('heading', { name: 'Заполните анкету' })).toBeTruthy()
  expect(screen.queryByRole('alert')).toBeNull()
})

test('панель менеджера не открылась: «Назад» возвращает прежнюю страницу; связь вернулась — панель открывается', async () => {
  window.history.pushState({}, '', '/rules')
  render(<App />)
  expect(await screen.findByRole('heading', { level: 1, name: `Правила ${BRAND}` })).toBeTruthy()

  go('/admin')
  expect((await screen.findByRole('alert')).textContent).toBe(pageFailed)

  // «Назад»: сообщение не остаётся на месте всего сайта
  go('/rules')
  expect(await screen.findByRole('heading', { level: 1, name: `Правила ${BRAND}` })).toBeTruthy()
  expect(screen.queryByRole('alert')).toBeNull()

  net.online = true
  go('/admin')
  expect(await screen.findByRole('heading', { level: 1, name: 'Вход для менеджеров' })).toBeTruthy()
  expect(screen.queryByRole('alert')).toBeNull()
})
