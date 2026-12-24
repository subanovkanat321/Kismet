import { cleanup, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import App from '../App'

// Код страниц кабинета — отдельный кусок. Здесь он «скачивается» при первом обращении к файлу
// pages/app: отмечаем этот момент. Тест в файле один: файл загружается один раз.
const code = vi.hoisted(() => ({ asked: false }))
vi.mock('../pages/app', async (original) => {
  code.asked = true
  return await original()
})

const fetchMock = vi.fn()

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock)
  vi.stubGlobal('scrollTo', vi.fn())
})

afterEach(() => {
  cleanup()
  fetchMock.mockReset()
})

test('код страниц кабинета скачивается сразу, не дожидаясь ответа «кто вошёл»', async () => {
  let answer: (response: Response) => void = () => undefined
  fetchMock.mockImplementation((url: string) => {
    if (url === '/api/v1/auth/me') return new Promise<Response>((resolve) => (answer = resolve))
    return Promise.resolve(new Response('[]', { status: 200 }))
  })
  window.history.pushState({}, '', '/cabinet')
  render(<App />)

  // Сервер ещё не сказал, кто вошёл, а код кабинета уже запрошен: два запроса идут одновременно
  await waitFor(() => expect(code.asked).toBe(true))
  expect(screen.queryByRole('heading', { level: 1 })).toBeNull()

  answer(new Response(JSON.stringify({ id: 7, role: 'PARTICIPANT', mustChangePassword: false }), { status: 200 }))
  expect(await screen.findByRole('heading', { name: 'Заполните анкету' })).toBeTruthy()
})
