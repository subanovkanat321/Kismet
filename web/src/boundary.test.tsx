import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import App from './App'

// Код страниц кабинета и панели менеджера — отдельные файлы. Здесь они «не скачиваются»: так бывает
// без связи и после обновления сайта, когда вкладка открыта давно, а прежних файлов на сервере уже нет.
vi.mock('./pages/app', () => {
  throw new Error('файл не скачался')
})
vi.mock('./admin/Admin', () => {
  throw new Error('файл не скачался')
})

const fetchMock = vi.fn()
const reload = vi.fn()

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock)
  vi.stubGlobal('scrollTo', vi.fn())
  // Обновление страницы в тесте не настоящее: проверяем только, что кнопка его просит.
  // Всё остальное об адресе страницы отвечает настоящий браузер теста
  const real = window.location
  const withReload = new Proxy(
    {},
    {
      get(_, key) {
        if (key === 'reload') return reload
        const value: unknown = Reflect.get(real, key)
        return typeof value === 'function' ? value.bind(real) : value
      },
      set: (_, key, value) => Reflect.set(real, key, value),
    },
  )
  vi.stubGlobal('location', withReload)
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
  reload.mockReset()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

test('код страницы кабинета не скачался: вместо белого листа — сообщение и кнопка, шапка и меню на месте', async () => {
  window.history.pushState({}, '', '/cabinet')
  render(<App />)

  expect((await screen.findByRole('alert')).textContent).toBe('Страница не открылась. Проверьте связь и обновите страницу.')
  // Рамка кабинета цела: логотип и разделы на месте
  expect(screen.getAllByRole('link', { name: 'Настройки' }).length).toBeGreaterThan(0)

  fireEvent.click(screen.getByRole('button', { name: 'Обновить страницу' }))
  expect(reload).toHaveBeenCalledTimes(1)
})

test('код панели менеджера не скачался: сообщение и кнопка, а не белый лист', async () => {
  window.history.pushState({}, '', '/admin')
  render(<App />)

  expect((await screen.findByRole('alert')).textContent).toBe('Страница не открылась. Проверьте связь и обновите страницу.')
  expect(screen.getByRole('button', { name: 'Обновить страницу' })).toBeTruthy()
})
