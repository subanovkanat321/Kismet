import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { api } from './api'
import App from './App'
import i18n from './i18n'
import { BRAND } from './brandName'

// Вход и выход, когда что-то идёт не так: сервер не ответил, вход пропал, выйти не получилось.
// Сервера нет: fetch подменён, каждый тест сам говорит, что «ответил сервер».
const fetchMock = vi.fn()

function respond(status: number, body?: unknown) {
  return Promise.resolve(new Response(body === undefined ? null : JSON.stringify(body), { status }))
}

/** Запрос не дошёл до сервера: так fetch сообщает, что связи нет. */
function offline() {
  return Promise.reject(new TypeError('Failed to fetch'))
}

const nobody = { id: null, role: null, mustChangePassword: false }
const participant = { id: 7, role: 'PARTICIPANT', mustChangePassword: false }
const noConnection = 'Нет связи с сервером. Проверьте интернет и попробуйте ещё раз.'
const signInExpired = 'Вход устарел. Войдите снова.'
type Routes = (url: string, options?: RequestInit) => Promise<Response> | undefined

/** routes отвечает на то, что важно тесту; остальное — пустые списки, как у нового участника. */
function server(routes: Routes) {
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    const own = routes(url, options)
    if (own) return own
    if (url === '/api/v1/notifications/unread') return respond(200, { unread: 0 })
    return respond(200, [])
  })
}

function open(path: string) {
  window.history.pushState({}, '', path)
  render(<App />)
}

function signIn() {
  fireEvent.change(screen.getByLabelText('Почта'), { target: { value: 'anna@example.kg' } })
  fireEvent.change(screen.getByLabelText('Пароль'), { target: { value: 'long-password-1' } })
  fireEvent.click(screen.getByRole('button', { name: 'Войти' }))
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

test('сервер не ответил, кто вошёл: кабинет не уводит на вход, а показывает ошибку и «Повторить»', async () => {
  let answer: () => Promise<Response> = offline
  server((url) => (url === '/api/v1/auth/me' ? answer() : undefined))
  open('/cabinet')

  expect((await screen.findByRole('alert')).textContent).toBe(noConnection)
  expect(window.location.pathname).toBe('/cabinet')

  // Сбой сервера (идёт обновление) — тоже не ответ «никто не вошёл»
  answer = () => respond(502)
  fireEvent.click(screen.getByRole('button', { name: 'Повторить' }))
  expect((await screen.findByRole('alert')).textContent).toBe('Сайт обновляется. Попробуйте ещё раз через минуту.')
  expect(window.location.pathname).toBe('/cabinet')

  answer = () => respond(200, participant)
  fireEvent.click(screen.getByRole('button', { name: 'Повторить' }))
  expect(await screen.findByRole('heading', { name: 'Заполните анкету' })).toBeTruthy()
  expect(window.location.pathname).toBe('/cabinet')
})

test('кто вошёл, сервер говорит в ответе на вход: кабинет открывается, даже если на «кто я» он уже не отвечает', async () => {
  let online = true
  server((url) => {
    if (url === '/api/v1/auth/login') {
      online = false
      return respond(200, participant)
    }
    if (url === '/api/v1/auth/me') return online ? respond(200, nobody) : offline()
    return undefined
  })
  open('/login')
  signIn()

  // Раньше после входа уходил ещё один запрос «кто я», и без ответа на него кабинет не открывался
  expect(await screen.findByRole('heading', { name: 'Заполните анкету' })).toBeTruthy()
  expect(window.location.pathname).toBe('/cabinet')
  expect(screen.queryByRole('alert')).toBeNull()
})

// Такого ответа сервер давать не должен, но если он пришёл, сайт спрашивает «кто я», как раньше
test('в ответе на вход не сказано, кто вошёл, и на «кто я» сервер не отвечает: в кабинете ошибка и «Повторить», а не снова форма входа', async () => {
  let loggedIn = false
  let online = true
  server((url) => {
    if (url === '/api/v1/auth/login') {
      loggedIn = true
      online = false
      return respond(204)
    }
    if (url === '/api/v1/auth/me') return online ? respond(200, loggedIn ? participant : nobody) : offline()
    return undefined
  })
  open('/login')
  signIn()

  expect((await screen.findByRole('alert')).textContent).toBe(noConnection)
  expect(window.location.pathname).toBe('/cabinet')

  online = true
  fireEvent.click(screen.getByRole('button', { name: 'Повторить' }))
  expect(await screen.findByRole('heading', { name: 'Заполните анкету' })).toBeTruthy()
})

test('вход пропал посреди работы: человек попадает на страницу входа, а после входа — туда, где был', async () => {
  let signedIn = true
  server((url) => {
    if (url === '/api/v1/auth/login') {
      signedIn = true
      return respond(200, participant)
    }
    if (url === '/api/v1/auth/me') return respond(200, signedIn ? participant : nobody)
    return signedIn ? undefined : respond(401, { code: 'auth.required' })
  })
  open('/settings')
  expect(await screen.findByRole('heading', { level: 1, name: 'Настройки' })).toBeTruthy()

  // Вход закрыли с другого устройства: следующий же запрос получает ответ «нужно войти»
  signedIn = false
  fireEvent.change(screen.getByLabelText('Текущий пароль'), { target: { value: 'old-password-1' } })
  fireEvent.change(screen.getByLabelText(/^Новый пароль/), { target: { value: 'new-password-2' } })
  fireEvent.click(screen.getByRole('button', { name: 'Сохранить' }))

  expect(await screen.findByRole('heading', { name: 'Вход' })).toBeTruthy()
  expect(window.location.pathname).toBe('/login')
  // Человек нажал «Сохранить», а оказался на странице входа — она говорит почему
  expect(screen.getByRole('alert').textContent).toBe(signInExpired)

  signIn()
  expect(await screen.findByRole('heading', { level: 1, name: 'Настройки' })).toBeTruthy()
  expect(window.location.pathname).toBe('/settings')

  // Человек снова вошёл — причина забыта: страница входа, открой он её ещё раз, о ней не напомнит
  act(() => {
    window.history.pushState({}, '', '/login')
    window.dispatchEvent(new PopStateEvent('popstate'))
  })
  expect(await screen.findByRole('heading', { name: 'Вход' })).toBeTruthy()
  expect(screen.queryByText(signInExpired)).toBeNull()
})

test('человек не входил или вышел сам: страница входа не говорит, что вход устарел', async () => {
  let signedIn = false
  server((url) => {
    if (url === '/api/v1/auth/login') {
      signedIn = true
      return respond(200, participant)
    }
    if (url === '/api/v1/auth/logout') {
      signedIn = false
      return respond(204)
    }
    if (url === '/api/v1/auth/me') return respond(200, signedIn ? participant : nobody)
    return signedIn ? undefined : respond(401, { code: 'auth.required' })
  })
  // Кабинет открыли не войдя: сайт сам ведёт на страницу входа, но вход не «устарел» — его не было
  open('/settings')
  expect(await screen.findByRole('heading', { name: 'Вход' })).toBeTruthy()
  expect(screen.queryByText(signInExpired)).toBeNull()

  signIn()
  fireEvent.click(await screen.findByRole('button', { name: 'Выйти' }))
  expect(await screen.findByRole('heading', { level: 1, name: 'Знакомства для семьи, а не для переписки' })).toBeTruthy()
  // Ответ на запрос, отправленный ещё до выхода, пришёл после него: «нужно войти» — уже не новость
  await act(() => api.get('/api/v1/consents').catch(() => undefined))

  fireEvent.click(within(screen.getByRole('banner')).getAllByRole('link', { name: 'Войти' })[0])
  expect(await screen.findByRole('heading', { name: 'Вход' })).toBeTruthy()
  expect(screen.queryByText(signInExpired)).toBeNull()
})

// Раньше это была голая страница: ни логотипа, ни языка — непонятно, на каком человек сайте
test('сервер не ответил, кто вошёл: у страницы с ошибкой шапка сайта — логотип ведёт на главную, язык можно сменить', async () => {
  server((url) => (url === '/api/v1/auth/me' ? offline() : undefined))
  open('/cabinet')
  expect((await screen.findByRole('alert')).textContent).toBe(noConnection)

  const header = within(screen.getByRole('banner'))
  expect(header.getByRole('link', { name: BRAND }).getAttribute('href')).toBe('/')
  // Разделов кабинета в шапке нет: мы не знаем, кто вошёл и что ему можно
  expect(header.queryByRole('navigation')).toBeNull()

  fireEvent.click(header.getByRole('button', { name: 'Кыр' }))
  // Киргизский словарь скачивается отдельно, поэтому текст меняется не в ту же секунду
  await waitFor(() =>
    expect(screen.getByRole('alert').textContent).toBe('Сервер менен байланыш жок. Интернетти текшерип, кайра аракет кылыңыз.'),
  )
})

// Страница открылась на плохой связи: первый ответ «никто не вошёл» задержался и пришёл уже после входа
test('поздний ответ на старый вопрос «кто я» не отменяет вход', async () => {
  let late: (response: Response) => void = () => undefined
  let asked = 0
  let loggedIn = false
  server((url) => {
    if (url === '/api/v1/auth/login') {
      loggedIn = true
      return respond(200, participant)
    }
    if (url === '/api/v1/auth/me') {
      asked++
      if (asked === 1) return new Promise<Response>((resolve) => (late = resolve))
      return respond(200, loggedIn ? participant : nobody)
    }
    return undefined
  })
  open('/login')
  signIn()
  expect(await screen.findByRole('heading', { name: 'Заполните анкету' })).toBeTruthy()

  const stale = new Response(JSON.stringify(nobody), { status: 200 })
  late(stale)
  await waitFor(() => expect(stale.bodyUsed).toBe(true))
  await act(() => new Promise((resolve) => setTimeout(resolve, 0)))

  expect(window.location.pathname).toBe('/cabinet')
  expect(screen.getByRole('heading', { name: 'Заполните анкету' })).toBeTruthy()
})

test('выйти не получилось: об этом сказано у кнопки, человек остаётся вошедшим', async () => {
  let online = false
  let signedIn = true
  server((url) => {
    if (url === '/api/v1/auth/logout') {
      if (!online) return offline()
      signedIn = false
      return respond(204)
    }
    if (url === '/api/v1/auth/me') return respond(200, signedIn ? participant : nobody)
    return undefined
  })
  open('/settings')

  fireEvent.click(await screen.findByRole('button', { name: 'Выйти' }))
  expect((await screen.findByRole('alert')).textContent).toBe(noConnection)
  expect(window.location.pathname).toBe('/settings')
  expect(screen.getByRole('heading', { level: 1, name: 'Настройки' })).toBeTruthy()

  // Связь вернулась: выход проходит, человек на главной — а не на странице входа
  online = true
  fireEvent.click(screen.getByRole('button', { name: 'Выйти' }))
  expect(await screen.findByRole('heading', { level: 1, name: 'Знакомства для семьи, а не для переписки' })).toBeTruthy()
  expect(window.location.pathname).toBe('/')
})

test('после удаления аккаунта человек на главной, и она подтверждает, что данные стёрты', async () => {
  server((url) => {
    if (url === '/api/v1/auth/account/delete') return respond(204)
    if (url === '/api/v1/auth/me') return respond(200, participant)
    return undefined
  })
  open('/settings')

  fireEvent.click(await screen.findByRole('button', { name: 'Удалить аккаунт' }))
  const dialog = await screen.findByRole('dialog')
  fireEvent.change(within(dialog).getByLabelText('Введите пароль, чтобы подтвердить'), { target: { value: 'long-password-1' } })
  const confirm = within(dialog).getByRole('button', { name: 'Удалить навсегда' })
  fireEvent.click(confirm)
  // Второе нажатие, пока сервер не ответил, ничего не отправляет
  fireEvent.click(confirm)

  expect((await screen.findByRole('status')).textContent).toBe('Аккаунт удалён. Ваши данные стёрты.')
  expect(window.location.pathname).toBe('/')
  expect(fetchMock.mock.calls.filter(([url]) => url === '/api/v1/auth/account/delete')).toHaveLength(1)
})
