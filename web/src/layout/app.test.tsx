import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import App from '../App'
import i18n from '../i18n'

// Число непрочитанных сообщений в меню кабинета. Сервера нет: fetch подменён.
const fetchMock = vi.fn()

function respond(status: number, body?: unknown) {
  return Promise.resolve(new Response(body === undefined ? null : JSON.stringify(body), { status }))
}

const participant = { id: 7, role: 'PARTICIPANT', mustChangePassword: false }
type Routes = (url: string, options?: RequestInit) => Promise<Response> | undefined

function server(routes: Routes) {
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    const own = routes(url, options)
    if (own) return own
    if (url === '/api/v1/auth/me') return respond(200, participant)
    return respond(200, [])
  })
}

function open(path: string) {
  window.history.pushState({}, '', path)
  render(<App />)
}

/** Число у слова «Сообщения» в меню: в верхнем и в нижней панели на телефоне оно одно и то же. */
function badges() {
  const links = [...document.querySelectorAll('.site-nav a[href="/inbox"], .tabbar a[href="/inbox"]')]
  return links.map((link) => link.querySelector('.badge')?.textContent ?? null)
}

const asked = (url: string) => fetchMock.mock.calls.filter(([calledUrl]) => calledUrl === url).length

// Часы теста: «прошла минута» — без ожидания
let now = 1_800_000_000_000
// Вкладка на экране или спрятана
let visibility: DocumentVisibilityState = 'visible'

function setVisibility(state: DocumentVisibilityState) {
  visibility = state
  act(() => {
    document.dispatchEvent(new Event('visibilitychange'))
  })
}

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock)
  vi.stubGlobal('scrollTo', vi.fn())
  vi.spyOn(Date, 'now').mockImplementation(() => now)
  Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => visibility })
})

afterEach(async () => {
  cleanup()
  fetchMock.mockReset()
  vi.restoreAllMocks()
  visibility = 'visible'
  // Свой ответ «видна ли вкладка» убираем: дальше отвечает сам браузер
  Reflect.deleteProperty(document, 'visibilityState')
  await i18n.changeLanguage('ru')
})

test('число непрочитанных — один лёгкий запрос при входе в кабинет, а не список сообщений при каждом переходе', async () => {
  server((url) => (url === '/api/v1/notifications/unread' ? respond(200, { unread: 2 }) : undefined))
  open('/settings')
  await waitFor(() => expect(badges()).toEqual(['2', '2']))

  fireEvent.click(screen.getAllByRole('link', { name: 'Кабинет' })[0])
  expect(await screen.findByRole('heading', { name: 'Заполните анкету' })).toBeTruthy()
  fireEvent.click(screen.getAllByRole('link', { name: 'Мои пары' })[0])
  expect(await screen.findByRole('heading', { level: 1, name: 'Мои пары' })).toBeTruthy()

  expect(badges()).toEqual(['2', '2'])
  expect(asked('/api/v1/notifications/unread')).toBe(1)
  // Сам список сообщений нужен только странице «Сообщения»
  expect(asked('/api/v1/notifications')).toBe(0)
})

test('числу больше минуты: при переходе оно спрашивается снова, а на спрятанной вкладке — только когда человек вернулся', async () => {
  let unread = 1
  server((url) => (url === '/api/v1/notifications/unread' ? respond(200, { unread }) : undefined))
  open('/settings')
  await waitFor(() => expect(badges()).toEqual(['1', '1']))

  // Минута прошла, пришло ещё одно сообщение — переход между разделами обновляет число
  now += 61_000
  unread = 2
  fireEvent.click(screen.getAllByRole('link', { name: 'Кабинет' })[0])
  await waitFor(() => expect(badges()).toEqual(['2', '2']))
  expect(asked('/api/v1/notifications/unread')).toBe(2)

  // Вкладка спрятана: число никто не видит, сервер не спрашиваем
  setVisibility('hidden')
  now += 5 * 60_000
  unread = 3
  fireEvent.click(screen.getAllByRole('link', { name: 'Мои пары' })[0])
  expect(await screen.findByRole('heading', { level: 1, name: 'Мои пары' })).toBeTruthy()
  expect(asked('/api/v1/notifications/unread')).toBe(2)

  // Человек вернулся на вкладку — число обновилось само
  setVisibility('visible')
  await waitFor(() => expect(badges()).toEqual(['3', '3']))
  expect(asked('/api/v1/notifications/unread')).toBe(3)
})

test('вопрос о числе не дошёл до сервера: при следующем переходе он задаётся снова, а не через минуту', async () => {
  let online = false
  server((url) => {
    if (url !== '/api/v1/notifications/unread') return undefined
    return online ? respond(200, { unread: 2 }) : Promise.reject(new TypeError('Failed to fetch'))
  })
  open('/settings')
  expect(await screen.findByRole('heading', { level: 1 })).toBeTruthy()
  await waitFor(() => expect(asked('/api/v1/notifications/unread')).toBe(1))
  // Отказ дошёл до страницы
  await act(() => new Promise((resolve) => setTimeout(resolve, 20)))
  expect(badges()).toEqual([null, null])

  // Связь вернулась через несколько секунд — минуты ждать не нужно
  online = true
  now += 5_000
  fireEvent.click(screen.getAllByRole('link', { name: 'Мои пары' })[0])

  await waitFor(() => expect(badges()).toEqual(['2', '2']))
  expect(asked('/api/v1/notifications/unread')).toBe(2)
})

test('сообщения прочитаны на другом устройстве: открытый список убирает число в меню, сервер ни о чём не спрашивая', async () => {
  server((url) => {
    // Меню успело узнать о двух новых сообщениях…
    if (url === '/api/v1/notifications/unread') return respond(200, { unread: 2 })
    // …а к открытию списка их уже прочитали в другом месте
    if (url === '/api/v1/notifications') {
      const item = { id: 1, code: 'profile.approved', subject: 5, createdAt: '2027-01-10T08:00:00Z', read: true }
      return respond(200, { unread: 0, items: [item] })
    }
    return undefined
  })
  open('/settings')
  await waitFor(() => expect(badges()).toEqual(['2', '2']))

  fireEvent.click(screen.getAllByRole('link', { name: /Сообщения/ })[0])
  expect(await screen.findByText('Ваша анкета одобрена.')).toBeTruthy()

  await waitFor(() => expect(badges()).toEqual([null, null]))
  expect(asked('/api/v1/notifications/unread')).toBe(1)
  expect(asked('/api/v1/notifications/read')).toBe(0)
})

test('страница «Сообщения» убирает число сама, и опоздавший ответ о числе его не возвращает', async () => {
  let late: (response: Response) => void = () => undefined
  let read = false
  server((url, options) => {
    // Ответ на вопрос «сколько непрочитанных» задержался в пути
    if (url === '/api/v1/notifications/unread') return new Promise<Response>((resolve) => (late = resolve))
    if (url === '/api/v1/notifications/read' && options?.method === 'POST') {
      read = true
      return respond(204)
    }
    if (url === '/api/v1/notifications') {
      const item = { id: 1, code: 'profile.approved', subject: 5, createdAt: '2027-01-10T08:00:00Z', read }
      return respond(200, { unread: read ? 0 : 1, items: [item] })
    }
    return undefined
  })
  open('/inbox')

  expect(await screen.findByText('Ваша анкета одобрена.')).toBeTruthy()
  await waitFor(() => expect(read).toBe(true))

  // Ответ на старый вопрос пришёл уже после того, как сообщения прочитаны
  const stale = new Response(JSON.stringify({ unread: 1 }), { status: 200 })
  late(stale)
  await waitFor(() => expect(stale.bodyUsed).toBe(true))
  await act(() => new Promise((resolve) => setTimeout(resolve, 0)))

  expect(badges()).toEqual([null, null])
  // Число убрано без нового вопроса серверу: список запрошен один раз, число — один раз
  expect(asked('/api/v1/notifications')).toBe(1)
  expect(asked('/api/v1/notifications/unread')).toBe(1)
})
