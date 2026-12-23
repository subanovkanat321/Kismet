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

// Найдено при проверке сервера: файл чуть больше лимита уходил целиком, и ответа человек ждал минуту
test('слишком большой файл не отправляется: сразу ошибка «файл слишком большой»', async () => {
  const big = new File([new Uint8Array(12 * 1024 * 1024)], 'big.jpg', { type: 'image/jpeg' })

  await expect(api.upload('/api/v1/profiles/7/photos', big)).rejects.toMatchObject({ status: 413, code: 'http.413' })

  expect(fetchMock).not.toHaveBeenCalled()
})

test('обычный файл отправляется', async () => {
  document.cookie = 'XSRF-TOKEN=known; path=/'
  fetchMock.mockImplementation(() => Promise.resolve(new Response('{"id":5}', { status: 200 })))

  const saved = await api.upload<{ id: number }>('/api/v1/profiles/7/photos', new File(['x'], 'face.jpg', { type: 'image/jpeg' }))

  expect(saved.id).toBe(5)
  expect(fetchMock.mock.calls[0][1].body.get('file').name).toBe('face.jpg')
})
