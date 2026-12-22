import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import App from './App'
import i18n from './i18n'

// Сервера в тестах нет: fetch подменён. Каждый тест говорит, что «ответил сервер».
const fetchMock = vi.fn()

function respond(status: number, body?: unknown) {
  return Promise.resolve(new Response(body === undefined ? null : JSON.stringify(body), { status }))
}

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock)
  fetchMock.mockImplementation((url: string) => {
    if (url === '/api/v1/auth/me') return respond(200, { id: null, role: null, mustChangePassword: false })
    if (url === '/api/v1/consents/texts')
      return respond(200, [{ purpose: 'PROFILE', version: 1, textRu: 'Согласен на анкету', textKy: 'Анкетага макулмун' }])
    return respond(404, {})
  })
  window.history.pushState({}, '', '/')
})

afterEach(async () => {
  cleanup()
  fetchMock.mockReset()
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

test('ошибка входа показывается текстом на выбранном языке, а не кодом', async () => {
  window.history.pushState({}, '', '/login')
  render(<App />)
  fetchMock.mockImplementation((url: string) =>
    url === '/api/v1/auth/login'
      ? respond(429, { code: 'auth.too_many_attempts', retryAfterSeconds: 31 })
      : respond(200, { id: null, role: null, mustChangePassword: false }),
  )

  fireEvent.change(screen.getByLabelText('Телефон'), { target: { value: '0700123456' } })
  fireEvent.change(screen.getByLabelText('Пароль'), { target: { value: 'wrong-password' } })
  fireEvent.click(screen.getByRole('button', { name: 'Войти' }))

  expect((await screen.findByRole('alert')).textContent).toBe('Слишком много попыток. Подождите 31 с.')
  const [, options] = fetchMock.mock.calls.find(([url]) => url === '/api/v1/auth/login')!
  expect(JSON.parse(options.body)).toEqual({ phone: '0700123456', password: 'wrong-password' })
})

test('регистрация отправляет согласие и ведёт в кабинет', async () => {
  window.history.pushState({}, '', '/register')
  render(<App />)
  let registered = false
  fetchMock.mockImplementation((url: string) => {
    if (url === '/api/v1/auth/register') {
      registered = true
      return respond(201, { id: 7, role: 'PARTICIPANT', mustChangePassword: false })
    }
    if (url === '/api/v1/auth/me')
      return respond(200, registered ? { id: 7, role: 'PARTICIPANT', mustChangePassword: false } : { id: null, role: null })
    if (url === '/api/v1/consents/texts')
      return respond(200, [{ purpose: 'PROFILE', version: 1, textRu: 'Согласен на анкету', textKy: 'Анкетага макулмун' }])
    return respond(200, [])
  })

  fireEvent.change(screen.getByLabelText(/Код приглашения/), { target: { value: 'ABCD2345' } })
  fireEvent.change(screen.getByLabelText('Телефон'), { target: { value: '0700123456' } })
  fireEvent.change(screen.getByLabelText(/Пароль/), { target: { value: 'long-password-1' } })
  fireEvent.click(screen.getByLabelText('Мне есть 18 лет'))
  fireEvent.click(screen.getByLabelText('Я сейчас не в браке'))
  fireEvent.click(await screen.findByLabelText('Согласен на анкету'))
  fireEvent.click(screen.getByRole('button', { name: 'Создать аккаунт' }))

  expect(await screen.findByText('Вы вошли как участник.')).toBeTruthy()
  const [, options] = fetchMock.mock.calls.find(([url]) => url === '/api/v1/auth/register')!
  expect(JSON.parse(options.body)).toMatchObject({ inviteCode: 'ABCD2345', forRelative: false, consents: ['PROFILE'] })
})
