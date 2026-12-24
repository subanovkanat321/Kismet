import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import App from '../App'
import i18n from '../i18n'

// Страница фото: согласие «Фото» спрашиваем до выбора файла, а выбранный файл не теряем.
// Сервера нет: fetch подменён, каждый тест сам говорит, что «ответил сервер».
const fetchMock = vi.fn()

function respond(status: number, body?: unknown) {
  return Promise.resolve(new Response(body === undefined ? null : JSON.stringify(body), { status }))
}

/** Запрос не дошёл до сервера: так fetch сообщает, что связи нет. */
function offline() {
  return Promise.reject(new TypeError('Failed to fetch'))
}

/** Ответ сервера, который тест выдаёт сам, когда захочет: запрос до этого «в пути». */
function deferred() {
  let resolve: (response: Response) => void = () => undefined
  const promise = new Promise<Response>((done) => (resolve = done))
  const answer = (status: number, body?: unknown) => resolve(new Response(body === undefined ? null : JSON.stringify(body), { status }))
  return { promise, answer }
}

const participant = { id: 7, role: 'PARTICIPANT', mustChangePassword: false }
const profile = {
  id: 5,
  status: 'DRAFT',
  hidden: false,
  returnReason: null,
  access: 'OWNER',
  claimed: true,
  claimExpiresAt: null,
  edits: null,
  fields: { name: 'Айбек' },
}
const consentNeeded = 'Чтобы загрузить фото, нужно согласие «Фото».'
const UPLOAD = '/api/v1/profiles/5/photos?selfie=false'
type Routes = (url: string, options?: RequestInit) => Promise<Response> | undefined

/** Общие ответы для участника с черновиком анкеты №5; routes отвечает на то, что важно тесту. */
function server(routes: Routes) {
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    const own = routes(url, options)
    if (own) return own
    if (url === '/api/v1/auth/me') return respond(200, participant)
    if (url === '/api/v1/notifications/unread') return respond(200, { unread: 0 })
    if (url === '/api/v1/profiles/5') return respond(200, profile)
    return respond(200, [])
  })
}

function open(path: string) {
  window.history.pushState({}, '', path)
  render(<App />)
}

function requestsTo(url: string, method: string) {
  return fetchMock.mock.calls.filter(([calledUrl, options]) => calledUrl === url && options?.method === method)
}

/** Имена файлов, которые ушли на сервер. */
function uploaded() {
  return requestsTo(UPLOAD, 'POST').map(([, options]) => ((options.body as FormData).get('file') as File).name)
}

function choose(input: HTMLElement, file: File) {
  fireEvent.change(input, { target: { files: [file] } })
}

const photo = () => new File(['фото'], 'я.jpg', { type: 'image/jpeg' })

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock)
  vi.stubGlobal('scrollTo', vi.fn())
})

afterEach(async () => {
  cleanup()
  fetchMock.mockReset()
  await i18n.changeLanguage('ru')
})

// Раньше о согласии говорил только сервер — уже получив весь файл: фото уходило зря
test('согласия на фото нет: страница просит его до выбора файла, и файл уходит один раз', async () => {
  let consents = ['PROFILE']
  let photos: unknown[] = []
  server((url, options) => {
    if (url === '/api/v1/consents') return respond(200, consents.map((purpose) => ({ purpose })))
    if (url === '/api/v1/consents/PHOTO' && options?.method === 'PUT') {
      consents = ['PROFILE', 'PHOTO']
      return respond(204)
    }
    if (url === UPLOAD && options?.method === 'POST') {
      // Так отвечает сервер: без согласия файл не принят
      if (!consents.includes('PHOTO')) return respond(409, { code: 'consent.photo_required' })
      photos = [{ id: 1, selfie: false, present: true }]
      return respond(201, photos[0])
    }
    if (url === '/api/v1/profiles/5/photos') return respond(200, photos)
    return undefined
  })
  open('/profile/5/photos')

  const add = (await screen.findByLabelText('Добавить фото')) as HTMLInputElement
  expect(await screen.findByText(consentNeeded)).toBeTruthy()
  // Пока согласия нет, файл не выбрать — ни фото, ни селфи
  expect(add.disabled).toBe(true)
  expect((screen.getByLabelText('Сделать или выбрать селфи') as HTMLInputElement).disabled).toBe(true)

  const give = screen.getByRole('button', { name: 'Согласиться' })
  fireEvent.click(give)
  fireEvent.click(give)
  await waitFor(() => expect(add.disabled).toBe(false))
  expect(requestsTo('/api/v1/consents/PHOTO', 'PUT')).toHaveLength(1)
  expect(screen.queryByText(consentNeeded)).toBeNull()

  choose(add, photo())
  expect(await screen.findByRole('img', { name: 'Ваше фото 1' })).toBeTruthy()
  expect(uploaded()).toEqual(['я.jpg'])
})

// Согласие могли отозвать на другом устройстве, а список согласий мог не загрузиться: тогда о
// согласии говорит сервер, уже получив файл. Выбирать то же фото второй раз человек не должен
test('сервер не принял фото без согласия: после согласия то же фото уходит само', async () => {
  let consent = false
  let photos: unknown[] = []
  server((url, options) => {
    if (url === '/api/v1/consents') return offline()
    if (url === '/api/v1/consents/PHOTO' && options?.method === 'PUT') {
      consent = true
      return respond(204)
    }
    if (url === UPLOAD && options?.method === 'POST') {
      if (!consent) return respond(409, { code: 'consent.photo_required' })
      photos = [{ id: 1, selfie: false, present: true }]
      return respond(201, photos[0])
    }
    if (url === '/api/v1/profiles/5/photos') return respond(200, photos)
    return undefined
  })
  open('/profile/5/photos')

  const add = (await screen.findByLabelText('Добавить фото')) as HTMLInputElement
  // О согласии страница не знает — выбрать файл можно
  expect(add.disabled).toBe(false)
  choose(add, photo())

  expect(await screen.findByText(consentNeeded)).toBeTruthy()
  // Это не ошибка, а вопрос: красного сообщения нет
  expect(screen.queryByRole('alert')).toBeNull()
  fireEvent.click(screen.getByRole('button', { name: 'Согласиться' }))

  expect(await screen.findByRole('img', { name: 'Ваше фото 1' })).toBeTruthy()
  // Второй раз ушёл тот же файл, хотя человек выбирал его один раз
  expect(uploaded()).toEqual(['я.jpg', 'я.jpg'])
  expect(screen.queryByText(consentNeeded)).toBeNull()
})

test('список согласий ответил с опозданием: согласие, данное за это время, он не отменяет', async () => {
  // Список согласий завис: о согласии страница узнаёт от сервера, когда тот не принял файл
  const consentsList = deferred()
  let consented = false
  let photos: unknown[] = []
  server((url, options) => {
    if (url === '/api/v1/consents') return consentsList.promise
    if (url === '/api/v1/consents/PHOTO' && options?.method === 'PUT') {
      consented = true
      return respond(204)
    }
    if (url === UPLOAD && options?.method === 'POST') {
      if (!consented) return respond(409, { code: 'consent.photo_required' })
      photos = [{ id: 1, selfie: false, present: true }]
      return respond(201, photos[0])
    }
    if (url === '/api/v1/profiles/5/photos') return respond(200, photos)
    return undefined
  })
  open('/profile/5/photos')

  choose(await screen.findByLabelText('Добавить фото'), photo())
  expect(await screen.findByText(consentNeeded)).toBeTruthy()
  fireEvent.click(screen.getByRole('button', { name: 'Согласиться' }))
  expect(await screen.findByRole('img', { name: 'Ваше фото 1' })).toBeTruthy()

  // Теперь приходит старый ответ: в нём согласия «Фото» ещё нет
  await act(async () => {
    consentsList.answer(200, [{ purpose: 'PROFILE' }])
    await new Promise((resolve) => setTimeout(resolve, 20))
  })

  expect(screen.queryByText(consentNeeded)).toBeNull()
  expect((screen.getByLabelText('Добавить фото') as HTMLInputElement).disabled).toBe(false)
})

test('фото, список просмотров, анкета и согласия запрашиваются одновременно, а заголовок виден сразу', async () => {
  const photos = deferred()
  server((url) => (url === '/api/v1/profiles/5/photos' ? photos.promise : undefined))
  open('/profile/5/photos')

  // Список фото ещё в пути, а остальное уже запрошено
  await waitFor(() => expect(requestsTo('/api/v1/consents', 'GET')).toHaveLength(1))
  expect(requestsTo('/api/v1/profiles/5/photo-views', 'GET')).toHaveLength(1)
  expect(requestsTo('/api/v1/profiles/5', 'GET')).toHaveLength(1)
  expect(screen.getByRole('heading', { level: 1, name: 'Фото' })).toBeTruthy()

  await act(async () => photos.answer(200, []))
  expect(await screen.findByLabelText('Добавить фото')).toBeTruthy()
})
