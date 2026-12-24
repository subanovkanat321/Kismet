import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import App from '../App'
import i18n from '../i18n'

// Автосохранение анкеты: что уходит на сервер, когда человек печатает, уходит со страницы или
// теряет связь. Сервера нет: fetch подменён, каждый тест сам говорит, что «ответил сервер».
const fetchMock = vi.fn()
// Настоящий setTimeout запоминаем до подмены таймеров: по нему ждём ответы «сервера»
const realSetTimeout = globalThis.setTimeout

function respond(status: number, body?: unknown) {
  return Promise.resolve(new Response(body === undefined ? null : JSON.stringify(body), { status }))
}

/** Запрос не дошёл до сервера: так fetch сообщает, что связи нет. */
function offline() {
  return Promise.reject(new TypeError('Failed to fetch'))
}

const participant = { id: 7, role: 'PARTICIPANT', mustChangePassword: false }
const noConnection = 'Нет связи с сервером. Проверьте интернет и попробуйте ещё раз.'
const profile = {
  id: 5,
  status: 'DRAFT',
  hidden: false,
  returnReason: null,
  access: 'OWNER',
  claimed: true,
  claimExpiresAt: null,
  edits: null,
  fields: { name: 'Айбек', about: null },
}
type Routes = (url: string, options?: RequestInit) => Promise<Response> | undefined

/** Общие ответы для участника с черновиком анкеты №5; routes отвечает на то, что важно тесту. */
function server(routes: Routes = () => undefined) {
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    const own = routes(url, options)
    if (own) return own
    if (url === '/api/v1/auth/me') return respond(200, participant)
    if (url === '/api/v1/notifications/unread') return respond(200, { unread: 0 })
    if (url === '/api/v1/profiles/5') return respond(200, profile)
    return respond(200, [])
  })
}

/** Запросы сохранения анкеты: что в них ушло. */
function saves() {
  return fetchMock.mock.calls
    .filter(([url, options]) => url === '/api/v1/profiles/5' && options?.method === 'PUT')
    .map(([, options]) => ({ ...options, fields: JSON.parse(options.body) }))
}

function requestsTo(url: string, method: string) {
  return fetchMock.mock.calls.filter(([calledUrl, options]) => calledUrl === url && options?.method === method)
}

/**
 * Дождаться, пока проверка пройдёт. Обычные findBy… и waitFor здесь не годятся: внутри они
 * ждут через setTimeout, а он в этих тестах подменён и сам не идёт.
 */
async function until<T>(check: () => T): Promise<T> {
  for (let attempt = 0; ; attempt++) {
    try {
      return check()
    } catch (error) {
      if (attempt >= 200) throw error
    }
    await act(() => new Promise<void>((resolve) => realSetTimeout(resolve, 5)))
  }
}

/** Открыть анкету и дождаться, пока она загрузится. */
async function openProfile() {
  window.history.pushState({}, '', '/profile/5')
  render(<App />)
  return (await until(() => screen.getByLabelText('Имя'))) as HTMLInputElement
}

function type(input: HTMLInputElement, value: string) {
  fireEvent.change(input, { target: { value } })
}

/** Прошло столько-то времени: срабатывают паузы автосохранения и повторов. */
async function pass(ms: number) {
  await act(() => vi.advanceTimersByTimeAsync(ms))
}

/** Ответ сервера, который тест выдаёт сам, когда захочет: запрос до этого «в пути». */
function deferred() {
  let resolve: (response: Response) => void = () => undefined
  const promise = new Promise<Response>((done) => (resolve = done))
  const answer = (status: number, body?: unknown) => resolve(new Response(body === undefined ? null : JSON.stringify(body), { status }))
  return { promise, answer }
}

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock)
  vi.stubGlobal('scrollTo', vi.fn())
  // Часы в руках теста: паузы автосохранения и повторов он проматывает сам (pass), а не ждёт секундами
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
  // Токен CSRF уже есть, как у человека, который открыл страницу: лишних запросов за ним нет
  document.cookie = 'XSRF-TOKEN=test; path=/'
})

afterEach(async () => {
  cleanup()
  vi.useRealTimers()
  fetchMock.mockReset()
  document.cookie = 'XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/'
  await i18n.changeLanguage('ru')
})

test('изменение сохраняется само после паузы: уходит вся анкета, запрос переживёт закрытие страницы', async () => {
  server((url, options) => (url === '/api/v1/profiles/5' && options?.method === 'PUT' ? respond(200, profile) : undefined))
  const name = await openProfile()

  type(name, 'Айбек Асанов')
  expect(screen.getByText('Сохраняем…')).toBeTruthy()
  await pass(799)
  expect(saves()).toHaveLength(0)
  await pass(1)

  expect(saves()).toHaveLength(1)
  expect(saves()[0].fields).toEqual({ name: 'Айбек Асанов', about: null })
  expect(saves()[0].keepalive).toBe(true)
  expect(await until(() => screen.getByText('Сохранено'))).toBeTruthy()
})

// Поле появилось по просьбе владельца: кандидату нужно знать, на каком языке с человеком разговаривать
test('язык общения — один из двух вариантов; выбор сохраняется вместе с анкетой', async () => {
  server((url, options) => (url === '/api/v1/profiles/5' && options?.method === 'PUT' ? respond(200, profile) : undefined))
  await openProfile()

  const group = screen.getByRole('radiogroup', { name: 'На каком языке удобнее общаться' })
  const choices = within(group).getAllByRole('radio') as HTMLInputElement[]
  expect(choices.map((choice) => choice.value)).toEqual(['RUSSIAN', 'KYRGYZ'])
  // Человеку сказано, кто увидит ответ
  expect(within(group).getByText(/Это увидят кандидаты/)).toBeTruthy()
  fireEvent.click(within(group).getByRole('radio', { name: 'Кыргызский' }))
  await pass(800)

  expect(saves()).toHaveLength(1)
  expect(saves()[0].fields).toEqual({ name: 'Айбек', about: null, preferredLanguage: 'KYRGYZ' })
})

// Раньше уход со страницы отменял ожидающее сохранение, хотя на экране было «Сохраняем…»
test('человек изменил поле и сразу ушёл на другую страницу — изменение всё равно отправлено', async () => {
  server((url, options) => (url === '/api/v1/profiles/5' && options?.method === 'PUT' ? respond(200, profile) : undefined))
  const name = await openProfile()

  type(name, 'Айбек Асанов')
  fireEvent.click(screen.getAllByRole('link', { name: 'Кабинет' })[0])

  await until(() => expect(saves()).toHaveLength(1))
  expect(saves()[0].fields.name).toBe('Айбек Асанов')
  expect(await until(() => screen.getByRole('heading', { name: 'Заполните анкету' }))).toBeTruthy()
  // Пауза автосохранения больше ничего не шлёт: всё уже отправлено
  await pass(5_000)
  expect(saves()).toHaveLength(1)
})

// На телефоне сайт чаще не закрывают, а сворачивают — и браузер может выгрузить его молча
test('вкладку скрыли сразу после изменения — оно отправлено тут же, а закрытие следом второй запрос не шлёт', async () => {
  server((url, options) => (url === '/api/v1/profiles/5' && options?.method === 'PUT' ? respond(200, profile) : undefined))
  const name = await openProfile()
  const visibility = vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('hidden')

  type(name, 'Айбек Асанов')
  document.dispatchEvent(new Event('visibilitychange'))

  // Пауза автосохранения ещё не прошла (часы в тесте стоят), а запрос уже ушёл
  await until(() => expect(saves()).toHaveLength(1))
  expect(saves()[0].fields.name).toBe('Айбек Асанов')
  expect(saves()[0].keepalive).toBe(true)

  window.dispatchEvent(new Event('pagehide'))
  await pass(5_000)
  expect(saves()).toHaveLength(1)
  visibility.mockRestore()
})

test('страницу закрыли сразу после изменения — оно отправлено тут же', async () => {
  server((url, options) => (url === '/api/v1/profiles/5' && options?.method === 'PUT' ? respond(200, profile) : undefined))
  const name = await openProfile()

  type(name, 'Айбек Асанов')
  window.dispatchEvent(new Event('pagehide'))

  await until(() => expect(saves()).toHaveLength(1))
  expect(saves()[0].fields.name).toBe('Айбек Асанов')
  expect(saves()[0].keepalive).toBe(true)
})

test('вкладка снова на экране — это не уход: автосохранение ждёт свою паузу', async () => {
  server((url, options) => (url === '/api/v1/profiles/5' && options?.method === 'PUT' ? respond(200, profile) : undefined))
  const name = await openProfile()

  type(name, 'Айбек Асанов')
  // visibilityState в тестах — «visible»: событие сообщает, что вкладку показали
  document.dispatchEvent(new Event('visibilitychange'))
  await pass(799)
  expect(saves()).toHaveLength(0)
  await pass(1)
  expect(saves()).toHaveLength(1)
})

// Сервер заменяет анкету целиком: два запроса, дошедшие не по порядку, оставили бы старый черновик
test('в пути всегда один запрос: следующий уходит только после ответа и везёт последний черновик', async () => {
  const first = deferred()
  const second = deferred()
  const answers = [first.promise, second.promise]
  server((url, options) => (url === '/api/v1/profiles/5' && options?.method === 'PUT' ? answers.shift() : undefined))
  const name = await openProfile()

  type(name, 'Айбек А')
  await pass(800)
  expect(saves()).toHaveLength(1)

  // Первый запрос ещё в пути, а человек печатает дальше — пауза проходит дважды
  type(name, 'Айбек Ас')
  await pass(800)
  type(name, 'Айбек Асанов')
  await pass(800)
  expect(saves()).toHaveLength(1)
  expect(screen.getByText('Сохраняем…')).toBeTruthy()

  await act(async () => first.answer(200, profile))
  await until(() => expect(saves()).toHaveLength(2))
  expect(saves()[1].fields.name).toBe('Айбек Асанов')
  // Ответ на первый запрос — ещё не «Сохранено»: на экране уже другой текст
  expect(screen.getByText('Сохраняем…')).toBeTruthy()

  await act(async () => second.answer(200, profile))
  expect(await until(() => screen.getByText('Сохранено'))).toBeTruthy()
  expect(saves()).toHaveLength(2)
})

test('человек уходит, пока в пути старый черновик: тот запрос отменён, отправлен последний', async () => {
  // Первый запрос сохранения остаётся в пути до конца теста, остальным сервер отвечает сразу
  const stuck = [new Promise<Response>(() => undefined)]
  server((url, options) => {
    if (url === '/api/v1/profiles/5' && options?.method === 'PUT') return stuck.shift() ?? respond(200, profile)
    return undefined
  })
  const name = await openProfile()

  type(name, 'Айбек А')
  await pass(800)
  type(name, 'Айбек Асанов')
  fireEvent.click(screen.getAllByRole('link', { name: 'Кабинет' })[0])

  await until(() => expect(saves()).toHaveLength(2))
  expect((saves()[0].signal as AbortSignal).aborted).toBe(true)
  expect(saves()[1].fields.name).toBe('Айбек Асанов')
})

test('нет связи: «Не сохранено», запрос повторяется сам, а кнопка «Повторить» шлёт его сразу', async () => {
  let online = false
  server((url, options) => {
    if (url === '/api/v1/profiles/5' && options?.method === 'PUT') return online ? respond(200, profile) : offline()
    return undefined
  })
  const name = await openProfile()

  type(name, 'Айбек Асанов')
  await pass(800)
  expect(await until(() => screen.getByText('Не сохранено'))).toBeTruthy()
  expect(screen.getByRole('alert').textContent).toBe(noConnection)
  expect(saves()).toHaveLength(1)

  // Первый повтор — через две секунды, второй — ещё через пять
  await pass(2_000)
  await until(() => expect(saves()).toHaveLength(2))
  expect(await until(() => screen.getByText('Не сохранено'))).toBeTruthy()
  await pass(5_000)
  await until(() => expect(saves()).toHaveLength(3))
  expect(await until(() => screen.getByText('Не сохранено'))).toBeTruthy()

  online = true
  fireEvent.click(screen.getByRole('button', { name: 'Повторить' }))
  expect(await until(() => screen.getByText('Сохранено'))).toBeTruthy()
  expect(saves()).toHaveLength(4)
  expect(saves()[3].fields.name).toBe('Айбек Асанов')
  expect(screen.queryByRole('button', { name: 'Повторить' })).toBeNull()
  expect(screen.queryByRole('alert')).toBeNull()
  // Сохранено — повторять больше нечего
  await pass(60_000)
  expect(saves()).toHaveLength(4)
})

test('сервер не принял значение поля: ошибка стоит у поля, тот же черновик сам повторно не уходит', async () => {
  server((url, options) => {
    if (url === '/api/v1/profiles/5' && options?.method === 'PUT') {
      return respond(422, { code: 'validation.failed', errors: [{ field: 'name', code: 'too_long' }] })
    }
    return undefined
  })
  const name = await openProfile()

  type(name, 'Айбек'.repeat(30))
  await pass(800)
  expect(await until(() => screen.getByText('слишком длинно'))).toBeTruthy()
  expect(screen.getByText('Не сохранено')).toBeTruthy()

  await pass(60_000)
  fireEvent.click(screen.getAllByRole('link', { name: 'Кабинет' })[0])
  expect(await until(() => screen.getByRole('heading', { name: 'Заполните анкету' }))).toBeTruthy()
  expect(saves()).toHaveLength(1)
})

test('отправка на проверку сначала сохраняет несохранённое; второе нажатие ничего не шлёт', async () => {
  const order: string[] = []
  server((url, options) => {
    if (url === '/api/v1/profiles/5' && options?.method === 'PUT') {
      order.push('save')
      return respond(200, profile)
    }
    if (url === '/api/v1/profiles/5/submit') {
      order.push('submit')
      return respond(200, { ...profile, status: 'SUBMITTED' })
    }
    return undefined
  })
  const name = await openProfile()

  type(name, 'Айбек Асанов')
  const submit = screen.getByRole('button', { name: 'Отправить на проверку' })
  fireEvent.click(submit)
  fireEvent.click(submit)

  expect(await until(() => screen.getByText('Анкета на проверке. Менять её пока нельзя.'))).toBeTruthy()
  expect(order).toEqual(['save', 'submit'])
  expect(saves()[0].fields.name).toBe('Айбек Асанов')
})

test('сохранить не удалось — на проверку анкета не уходит, человек видит почему', async () => {
  server((url, options) => (url === '/api/v1/profiles/5' && options?.method === 'PUT' ? offline() : undefined))
  const name = await openProfile()

  type(name, 'Айбек Асанов')
  fireEvent.click(screen.getByRole('button', { name: 'Отправить на проверку' }))

  expect((await until(() => screen.getByRole('alert'))).textContent).toBe(noConnection)
  expect(screen.getByText('Не сохранено')).toBeTruthy()
  expect(requestsTo('/api/v1/profiles/5/submit', 'POST')).toHaveLength(0)
})

test('анкету удалили: несохранённое после этого на сервер не уходит', async () => {
  server((url, options) => (url === '/api/v1/profiles/5' && options?.method === 'DELETE' ? respond(204) : undefined))
  const name = await openProfile()

  type(name, 'Айбек Асанов')
  fireEvent.click(screen.getByRole('button', { name: 'Удалить анкету' }))
  const dialog = await until(() => screen.getByRole('dialog'))
  fireEvent.click(within(dialog).getByRole('button', { name: 'Удалить анкету' }))

  expect(await until(() => screen.getByRole('heading', { name: 'Заполните анкету' }))).toBeTruthy()
  await pass(5_000)
  expect(requestsTo('/api/v1/profiles/5', 'DELETE')).toHaveLength(1)
  expect(saves()).toHaveLength(0)
})
