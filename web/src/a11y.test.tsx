import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import App from './App'
import i18n from './i18n'
import { Modal } from './ui'
import { BRAND } from './brandName'

// Клавиатура и программы чтения с экрана: куда встаёт фокус после перехода и после закрытия
// окна и как называется вкладка браузера.
// Сервера нет: fetch подменён, каждый тест сам говорит, что «ответил сервер».
const fetchMock = vi.fn()

function respond(status: number, body?: unknown) {
  return Promise.resolve(new Response(body === undefined ? null : JSON.stringify(body), { status }))
}

/** Ответ сервера, который тест выдаёт сам, когда захочет: запрос до этого «в пути». */
function deferred() {
  let resolve: (response: Response) => void = () => undefined
  const promise = new Promise<Response>((done) => (resolve = done))
  const answer = (status: number, body?: unknown) => resolve(new Response(body === undefined ? null : JSON.stringify(body), { status }))
  return { promise, answer }
}

const nobody = { id: null, role: null, mustChangePassword: false }
const participant = { id: 7, role: 'PARTICIPANT', mustChangePassword: false }
type Routes = (url: string, options?: RequestInit) => Promise<Response> | undefined

/** Общие ответы; routes отвечает на то, что важно тесту. me — кто вошёл. */
function server(me: unknown, routes: Routes = () => undefined) {
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    const own = routes(url, options)
    if (own) return own
    if (url === '/api/v1/auth/me') return respond(200, me)
    if (url === '/api/v1/notifications/unread') return respond(200, { unread: 0 })
    return respond(200, [])
  })
}

function open(path: string) {
  window.history.pushState({}, '', path)
  render(<App />)
}

/** Нажать ссылку или кнопку так, как это делает человек: в браузере фокус сначала встаёт на неё. */
function press(element: HTMLElement) {
  element.focus()
  fireEvent.click(element)
}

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

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock)
  vi.stubGlobal('scrollTo', vi.fn())
})

afterEach(async () => {
  cleanup()
  fetchMock.mockReset()
  await i18n.changeLanguage('ru')
})

test('переход по ссылке: вкладка называет новую страницу, фокус встаёт на её заголовок', async () => {
  server(nobody)
  open('/')
  // Сайт только что открыли: во вкладке имя сайта и девиз, фокус никто не трогал
  expect(document.title).toBe(`${BRAND} — Знакомства для брака`)
  expect(document.activeElement).toBe(document.body)

  press(screen.getAllByRole('link', { name: 'Правила' })[0])

  const heading = await screen.findByRole('heading', { level: 1, name: `Правила ${BRAND}` })
  await waitFor(() => expect(document.activeElement).toBe(heading))
  expect(document.title).toBe(`Правила — ${BRAND}`)
  // Клавишей Tab на заголовок не попасть: фокус на него ставит только сам сайт
  expect(heading.getAttribute('tabindex')).toBe('-1')
})

test('ссылка на блок страницы («/#how») фокус на заголовок не переносит', async () => {
  server(nobody)
  open('/')
  const how = screen.getAllByRole('link', { name: 'Как это работает' })[0]

  // Блок той же страницы
  press(how)
  await waitFor(() => expect(window.location.hash).toBe('#how'))
  expect(document.activeElement).toBe(how)

  press(screen.getAllByRole('link', { name: 'Правила' })[0])
  await waitFor(() => expect(document.activeElement).toBe(screen.getByRole('heading', { level: 1 })))

  // Блок другой страницы: человек просил этот блок, а не начало главной
  press(how)
  await waitFor(() => expect(document.title).toBe(`${BRAND} — Знакомства для брака`))
  expect(window.location.pathname + window.location.hash).toBe('/#how')
  expect(document.activeElement).toBe(how)
})

// Экран может смениться и без смены адреса (панель менеджера: форма входа и разделы — на одном
// адресе). Раньше вкладка называлась один раз, по первому заголовку, и дальше не менялась
test('заголовок сменился, а адрес остался прежним: вкладка названа по новому заголовку', async () => {
  server(nobody)
  open('/login')
  const heading = await screen.findByRole('heading', { level: 1, name: 'Вход' })
  await waitFor(() => expect(document.title).toBe(`Вход — ${BRAND}`))

  // Как если бы страница показала на том же адресе другой экран
  act(() => {
    heading.textContent = 'Код из приложения'
  })

  await waitFor(() => expect(document.title).toBe(`Код из приложения — ${BRAND}`))
})

test('сайт сам увёл на страницу входа: вкладка названа, фокус остался на месте; язык меняет название', async () => {
  server(nobody)
  open('/cabinet')

  const heading = await screen.findByRole('heading', { level: 1, name: 'Вход' })
  expect(window.location.pathname).toBe('/login')
  await waitFor(() => expect(document.title).toBe(`Вход — ${BRAND}`))
  // Человек ещё ничего не нажимал — перешёл не он
  expect(document.activeElement).toBe(document.body)

  const kyrgyz = screen.getByRole('button', { name: 'Кыр' })
  press(kyrgyz)
  await waitFor(() => expect(document.title).toBe(`Кирүү — ${BRAND}`))
  // Смена языка — не переход: фокус остаётся на кнопке языка
  expect(document.activeElement).toBe(kyrgyz)
  expect(heading.textContent).toBe('Кирүү')
})

test('страница ждёт данные: фокус встаёт на заголовок, когда он появился', async () => {
  const loading = deferred()
  server(participant, (url) => {
    if (url === '/api/v1/profiles/5/questions') {
      return respond(200, { items: [], total: 0, answered: 0, religionConsentNeeded: false, ownerOnlyHidden: false, edits: null })
    }
    if (url === '/api/v1/profiles/5') return loading.promise
    return undefined
  })
  open('/profile/5/test')

  press((await screen.findAllByRole('link', { name: 'Анкета' }))[0])
  // Анкета ещё загружается: заголовка нет, во вкладке имя сайта
  await waitFor(() => expect(document.title).toBe(`${BRAND} — Знакомства для брака`))
  expect(window.location.pathname).toBe('/profile/5')
  expect(screen.queryByRole('heading', { level: 1 })).toBeNull()

  await act(async () => loading.answer(200, profile))

  const heading = await screen.findByRole('heading', { level: 1, name: 'Анкета №5' })
  await waitFor(() => expect(document.activeElement).toBe(heading))
  expect(document.title).toBe(`Анкета №5 — ${BRAND}`)
})

// Вкладку и историю браузера видно и чужим глазам: имени человека там быть не должно
test('кабинет во вкладке назван «Кабинет», а не приветствием с именем', async () => {
  server(participant, (url) => (url === '/api/v1/profiles' ? respond(200, [profile]) : undefined))
  open('/cabinet')

  expect(await screen.findByRole('heading', { level: 1, name: 'Здравствуйте, Айбек!' })).toBeTruthy()
  await waitFor(() => expect(document.title).toBe(`Кабинет — ${BRAND}`))
})

test('окно с вопросом закрыли — фокус возвращается на кнопку, которая его открыла', async () => {
  const pair = {
    id: 3,
    stage: 'ENGAGED',
    otherNumber: 12,
    other: null,
    photoIds: [],
    match: null,
    phone: null,
    companionPhone: null,
    askMet: false,
    myMetAnswer: null,
  }
  server(participant, (url) => (url === '/api/v1/pairs' ? respond(200, [pair]) : undefined))
  open('/pairs')

  const opener = await screen.findByRole('button', { name: 'Мы расстались' })
  press(opener)
  const dialog = await screen.findByRole('dialog', { name: 'Сватовство не состоялось?' })
  // Браузер, открывая окно, ставит фокус на первую кнопку в нём. jsdom таких окон не знает — ставим сами
  const cancel = within(dialog).getByRole('button', { name: 'Отмена' })
  cancel.focus()
  fireEvent.click(cancel)

  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
  expect(document.activeElement).toBe(opener)
})

// Раньше id заголовка был один на все окна: второе окно называлось бы заголовком первого
test('два окна сразу: каждое названо своим заголовком', () => {
  render(
    <>
      <Modal title="Первое окно" onClose={() => undefined}>
        <p>Текст первого</p>
      </Modal>
      <Modal title="Второе окно" onClose={() => undefined}>
        <p>Текст второго</p>
      </Modal>
    </>,
  )

  expect(within(screen.getByRole('dialog', { name: 'Первое окно' })).getByText('Текст первого')).toBeTruthy()
  expect(within(screen.getByRole('dialog', { name: 'Второе окно' })).getByText('Текст второго')).toBeTruthy()
})
