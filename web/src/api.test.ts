import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { api, onUnauthorized } from './api'

const fetchMock = vi.fn()

/** Сервер молчит: запрос кончается, только когда его оборвут — как настоящий fetch. */
function hang(_url: string, options?: RequestInit) {
  return new Promise<Response>((_resolve, reject) => {
    const stop = () => reject(new DOMException('aborted', 'AbortError'))
    if (options?.signal?.aborted) stop()
    options?.signal?.addEventListener('abort', stop)
  })
}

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
  vi.useRealTimers()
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

  await api.post('/api/v1/auth/reset', { email: 'anna@example.kg' })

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

// На плохой связи запрос «зависает»: без своего таймера экран ждал бы ответа минутами
test('сервер молчит дольше 30 секунд — запрос обрывается с ошибкой «нет связи»', async () => {
  vi.useFakeTimers()
  fetchMock.mockImplementation(hang)

  let failure: unknown
  api.get('/api/v1/profiles').catch((error: unknown) => (failure = error))
  await vi.advanceTimersByTimeAsync(29_000)
  expect(failure).toBeUndefined()
  await vi.advanceTimersByTimeAsync(1_000)

  expect(failure).toMatchObject({ status: 0, code: 'network' })
})

test('ожидание токена CSRF входит в те же 30 секунд', async () => {
  vi.useFakeTimers()
  fetchMock.mockImplementation(hang)

  let failure: unknown
  api.post('/api/v1/auth/logout').catch((error: unknown) => (failure = error))
  await vi.advanceTimersByTimeAsync(30_000)

  expect(failure).toMatchObject({ status: 0, code: 'network' })
})

test('связь оборвалась на середине ответа — это тоже «нет связи», а не непонятная ошибка', async () => {
  const cut = new ReadableStream({
    start(controller) {
      controller.error(new TypeError('terminated'))
    },
  })
  fetchMock.mockImplementation(() => Promise.resolve(new Response(cut, { status: 200 })))

  await expect(api.get('/api/v1/profiles')).rejects.toMatchObject({ status: 0, code: 'network' })
})

test('запрос можно отменить самому: он кончается ошибкой «aborted», а не «нет связи»', async () => {
  fetchMock.mockImplementation(hang)
  const stop = new AbortController()

  const pending = api.get('/api/v1/profiles', { signal: stop.signal })
  stop.abort()

  await expect(pending).rejects.toMatchObject({ status: 0, code: 'aborted' })
})

test('keepalive передаётся в fetch: такой запрос дойдёт, даже если страницу закрыли', async () => {
  document.cookie = 'XSRF-TOKEN=known; path=/'
  fetchMock.mockImplementation(() => Promise.resolve(new Response('{"id":5}', { status: 200 })))

  await api.put('/api/v1/profiles/5', { name: 'Айбек' }, { keepalive: true })

  expect(fetchMock.mock.calls[0][1].keepalive).toBe(true)
})

test('ответ «нужно войти» (401 auth.required) сообщается подписчикам, неверный пароль — нет', async () => {
  document.cookie = 'XSRF-TOKEN=known; path=/'
  const lost = vi.fn()
  const unsubscribe = onUnauthorized(lost)
  try {
    fetchMock.mockImplementation(() => Promise.resolve(new Response('{"code":"auth.invalid"}', { status: 401 })))
    await expect(api.post('/api/v1/auth/login', {})).rejects.toMatchObject({ status: 401, code: 'auth.invalid' })
    expect(lost).not.toHaveBeenCalled()

    fetchMock.mockImplementation(() => Promise.resolve(new Response('{"code":"auth.required"}', { status: 401 })))
    await expect(api.get('/api/v1/profiles')).rejects.toMatchObject({ status: 401, code: 'auth.required' })
    expect(lost).toHaveBeenCalledTimes(1)

    // Отправка файла идёт своей дорогой, но о пропавшем входе сообщает так же
    const photo = new File(['x'], 'face.jpg', { type: 'image/jpeg' })
    await expect(api.upload('/api/v1/profiles/7/photos', photo)).rejects.toMatchObject({ code: 'auth.required' })
    expect(lost).toHaveBeenCalledTimes(2)
  } finally {
    unsubscribe()
  }

  await expect(api.get('/api/v1/profiles')).rejects.toMatchObject({ code: 'auth.required' })
  expect(lost).toHaveBeenCalledTimes(2)
})
