import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { api } from './api'

const fetchMock = vi.fn()

function clearCookies() {
  for (const cookie of document.cookie.split('; ')) {
    const name = cookie.split('=')[0]
    if (name) document.cookie = `${name}=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/`
  }
}

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock)
  clearCookies()
})

afterEach(() => {
  fetchMock.mockReset()
  clearCookies()
})

// Сбой, найденный в браузере: форму отправили раньше, чем сервер успел выдать токен CSRF,
// и сервер ответил «нет доступа».
test('если токена CSRF ещё нет, перед отправкой формы он запрашивается у сервера', async () => {
  fetchMock.mockImplementation((url: string) => {
    if (url === '/api/v1/auth/me') document.cookie = 'XSRF-TOKEN=fresh%2Ftoken; path=/'
    return Promise.resolve(new Response(null, { status: 204 }))
  })

  await api.post('/api/v1/auth/reset', { phone: '0700123456' })

  expect(fetchMock.mock.calls.map(([url]) => url)).toEqual(['/api/v1/auth/me', '/api/v1/auth/reset'])
  expect(fetchMock.mock.calls[1][1].headers['X-XSRF-TOKEN']).toBe('fresh/token')
})

test('если токен уже есть, лишнего запроса нет', async () => {
  document.cookie = 'XSRF-TOKEN=known; path=/'
  fetchMock.mockImplementation(() => Promise.resolve(new Response(null, { status: 204 })))

  await api.post('/api/v1/auth/logout')

  expect(fetchMock.mock.calls.map(([url]) => url)).toEqual(['/api/v1/auth/logout'])
  expect(fetchMock.mock.calls[0][1].headers['X-XSRF-TOKEN']).toBe('known')
})

test('чтение данных токена не требует', async () => {
  fetchMock.mockImplementation(() => Promise.resolve(new Response('[]', { status: 200 })))

  await api.get('/api/v1/profiles')

  expect(fetchMock.mock.calls.map(([url]) => url)).toEqual(['/api/v1/profiles'])
})
