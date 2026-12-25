import { act, cleanup, fireEvent, render, renderHook, screen, waitFor, within } from '@testing-library/react'
import { useState } from 'react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import App from './App'
import i18n from './i18n'
import { useBusy } from './ui'

// Двойное нажатие. На медленной связи ответа нет несколько секунд, и человек нажимает ещё раз:
// кнопка, которая отправляет запрос, не должна отправить его дважды.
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

const nobody = { id: null, role: null, mustChangePassword: false }
const participant = { id: 7, role: 'PARTICIPANT', mustChangePassword: false }
const consentTexts = [
  { purpose: 'RELIGION', version: 1, textRu: 'Согласен на ответы о религии', textKy: 'Дин жөнүндө жоопторго макулмун' },
  { purpose: 'PROFILE', version: 1, textRu: 'Согласен на анкету', textKy: 'Анкетага макулмун' },
]
type Routes = (url: string, options?: RequestInit) => Promise<Response> | undefined

/** Общие ответы для вошедшего участника; routes отвечает на то, что важно тесту. */
function server(routes: Routes) {
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    const own = routes(url, options)
    if (own) return own
    if (url === '/api/v1/auth/me') return respond(200, participant)
    if (url === '/api/v1/notifications') return respond(200, { items: [], unread: 0 })
    if (url === '/api/v1/notifications/unread') return respond(200, { unread: 0 })
    if (url === '/api/v1/consents/texts') return respond(200, consentTexts)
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

function disabled(button: HTMLElement) {
  return (button as HTMLButtonElement).disabled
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

test('пока действие выполняется, второй запуск ничего не делает — даже без отрисовки между ними', async () => {
  const { result } = renderHook(() => useBusy())
  let calls = 0
  let finish: () => void = () => undefined
  const slow = () => {
    calls++
    return new Promise<void>((resolve) => (finish = resolve))
  }

  // Два запуска подряд: экран ещё не успел узнать, что кнопка занята
  let runs: Promise<void>[] = []
  act(() => {
    runs = [result.current[1](slow), result.current[1](slow)]
  })
  expect(calls).toBe(1)
  expect(result.current[0]).toBe(true)

  await act(async () => {
    finish()
    await Promise.all(runs)
  })
  expect(result.current[0]).toBe(false)

  // Действие кончилось — следующее нажатие снова работает
  await act(() =>
    result.current[1](async () => {
      calls++
    }),
  )
  expect(calls).toBe(2)
  expect(result.current[0]).toBe(false)
})

/** Кнопка, которая на время запроса выключена, — как почти все кнопки сайта. */
function SlowButton({ action, label = 'Отправить', after = label }: { action: () => Promise<void>; label?: string; after?: string }) {
  const [busy, run] = useBusy()
  const [done, setDone] = useState(false)
  return (
    <>
      <button type="button" disabled={busy} onClick={() => void run(async () => (await action(), setDone(true)))}>
        {done ? after : label}
      </button>
      <input aria-label="Поле рядом" />
    </>
  )
}

// Браузер снимает фокус с кнопки, которая стала выключенной, и сам его не возвращает (в тестах это
// повторяет src/test-setup.ts). Без возврата фокуса человек с клавиатурой после каждого нажатия
// начинал бы путь по странице сначала
test('кнопка на время запроса выключена и теряет фокус: после ответа фокус снова на ней', async () => {
  let finish: () => void = () => undefined
  render(<SlowButton action={() => new Promise<void>((resolve) => (finish = resolve))} />)
  const button = screen.getByRole('button', { name: 'Отправить' })
  button.focus()
  fireEvent.click(button)
  await waitFor(() => expect(document.activeElement).toBe(document.body))
  expect(disabled(button)).toBe(true)

  await act(async () => finish())

  await waitFor(() => expect(document.activeElement).toBe(button))
  expect(disabled(button)).toBe(false)
})

test('действие не удалось: фокус всё равно возвращается на кнопку', async () => {
  let fail: (reason: Error) => void = () => undefined
  render(<SlowButton action={() => new Promise<void>((_resolve, reject) => (fail = reject)).catch(() => undefined)} />)
  const button = screen.getByRole('button', { name: 'Отправить' })
  button.focus()
  fireEvent.click(button)
  await waitFor(() => expect(document.activeElement).toBe(document.body))

  await act(async () => fail(new Error('сбой')))

  await waitFor(() => expect(document.activeElement).toBe(button))
})

// Фокус возвращается в той же отрисовке, в которой кнопка включилась. Когда он возвращался
// отложенно, следующее нажатие успевало вклиниться между «кнопка включена» и «фокус на ней» — и
// фокус уходил уже с него. Наблюдатель срабатывает сразу за изменением страницы, раньше всего отложенного
test('кнопка снова включилась — фокус на ней в то же мгновение', async () => {
  let finish: () => void = () => undefined
  render(<SlowButton action={() => new Promise<void>((resolve) => (finish = resolve))} />)
  const button = screen.getByRole('button', { name: 'Отправить' })
  button.focus()
  fireEvent.click(button)
  await waitFor(() => expect(document.activeElement).toBe(document.body))
  const seen: (Element | null)[] = []
  const observer = new MutationObserver(() => {
    if (!disabled(button)) seen.push(document.activeElement)
  })
  observer.observe(button, { attributes: true, attributeFilter: ['disabled'] })

  finish()
  await waitFor(() => expect(seen.length).toBeGreaterThan(0))
  observer.disconnect()

  expect(seen[0]).toBe(button)
})

test('на месте нажатой кнопки теперь другая: фокус на неё сам не встаёт', async () => {
  let finish: () => void = () => undefined
  render(<SlowButton action={() => new Promise<void>((resolve) => (finish = resolve))} label="Обменяться телефонами" after="Отозвать согласие" />)
  const button = screen.getByRole('button', { name: 'Обменяться телефонами' })
  button.focus()
  fireEvent.click(button)
  await waitFor(() => expect(document.activeElement).toBe(document.body))

  await act(async () => finish())

  // Та же кнопка на странице, но надпись и смысл у неё уже другие: второе нажатие Enter не должно
  // тут же отменить сделанное
  expect(await screen.findByRole('button', { name: 'Отозвать согласие' })).toBe(button)
  expect(disabled(button)).toBe(false)
  expect(document.activeElement).toBe(document.body)
})

test('пока шёл запрос, человек перешёл в другое поле: фокус у него не отбирают', async () => {
  let finish: () => void = () => undefined
  render(<SlowButton action={() => new Promise<void>((resolve) => (finish = resolve))} />)
  const button = screen.getByRole('button', { name: 'Отправить' })
  button.focus()
  fireEvent.click(button)
  await waitFor(() => expect(document.activeElement).toBe(document.body))
  const field = screen.getByLabelText('Поле рядом')
  field.focus()

  await act(async () => finish())

  await waitFor(() => expect(disabled(button)).toBe(false))
  expect(document.activeElement).toBe(field)
})

test('вход: форма, отправленная дважды, уходит один раз; после отказа фокус снова на «Войти»', async () => {
  server((url, options) => {
    if (url === '/api/v1/auth/me') return respond(200, nobody)
    if (url === '/api/v1/auth/login' && options?.method === 'POST') return respond(401, { code: 'auth.invalid' })
    return undefined
  })
  open('/login')
  fireEvent.change(await screen.findByLabelText('Почта'), { target: { value: 'aijana@example.kg' } })
  fireEvent.change(screen.getByLabelText('Пароль'), { target: { value: 'wrong-password-1' } })
  const enter = screen.getByRole('button', { name: 'Войти' })

  enter.focus()
  fireEvent.click(enter)
  // Нетерпеливый Enter в поле, пока ответа нет: форма отправляется ещё раз
  fireEvent.submit(enter.closest('form') as HTMLFormElement)

  expect((await screen.findByRole('alert')).textContent).toBe('Неверная почта или пароль.')
  expect(requestsTo('/api/v1/auth/login', 'POST')).toHaveLength(1)
  // Пока шёл запрос, кнопка была выключена и фокус потеряла; теперь он снова на ней
  await waitFor(() => expect(document.activeElement).toBe(enter))
})

test('кабинет: второе нажатие «Начать анкету» не создаёт вторую анкету', async () => {
  server((url, options) => (url === '/api/v1/profiles' && options?.method === 'POST' ? respond(201, { id: 9 }) : undefined))
  open('/cabinet')

  const start = await screen.findByRole('button', { name: /Начать анкету/ })
  fireEvent.click(start)
  fireEvent.click(start)

  await waitFor(() => expect(window.location.pathname).toBe('/profile/9'))
  expect(requestsTo('/api/v1/profiles', 'POST')).toHaveLength(1)
})

// Одинаковые анкеты родственника сервер не отсекает: вторая отправка создала бы вторую анкету
test('кабинет родственника: форма, отправленная дважды, создаёт одну анкету', async () => {
  server((url, options) => {
    if (url === '/api/v1/auth/me') return respond(200, { id: 8, role: 'REPRESENTATIVE', mustChangePassword: false })
    if (url === '/api/v1/profiles' && options?.method === 'POST') return respond(201, { id: 9 })
    return undefined
  })
  open('/cabinet')

  const phone = await screen.findByLabelText(/Телефон родственника/)
  fireEvent.change(phone, { target: { value: '0700123456' } })
  const form = phone.closest('form') as HTMLFormElement
  fireEvent.submit(form)
  fireEvent.submit(form)

  await waitFor(() => expect(window.location.pathname).toBe('/profile/9'))
  const created = requestsTo('/api/v1/profiles', 'POST')
  expect(created).toHaveLength(1)
  expect(JSON.parse(created[0][1].body)).toEqual({ ownerPhone: '0700123456' })
})

test('кандидаты: ответ уходит один раз, а карточка исчезает, даже если новый список не загрузился', async () => {
  const candidate = {
    profile: { number: 12, sex: 'FEMALE', age: 27, heightCm: 165 },
    match: { percent: 82, similar: [], different: [], talkAbout: [], redFlags: [] },
  }
  let answered = false
  server((url, options) => {
    if (url === '/api/v1/candidates/12/interest' && options?.method === 'POST') {
      answered = true
      return respond(200, { mutual: false })
    }
    if (url === '/api/v1/candidates') {
      if (answered) return offline()
      return respond(200, { state: 'READY', gate: { open: true, men: 40, women: 40, needed: 30 }, candidates: [candidate] })
    }
    if (url === '/api/v1/interests') return respond(200, { pending: [], limit: 5 })
    return undefined
  })
  open('/candidates')

  const interest = await screen.findByRole('button', { name: 'Мне интересно' })
  fireEvent.click(interest)
  fireEvent.click(interest)

  expect(await screen.findByText(/Ответ записан\. Если интерес взаимный, мы сообщим\./)).toBeTruthy()
  expect(requestsTo('/api/v1/candidates/12/interest', 'POST')).toHaveLength(1)
  // Список после ответа не загрузился, но человеку, которому уже ответили, ответить второй раз нельзя
  await waitFor(() => expect(requestsTo('/api/v1/candidates', 'GET')).toHaveLength(2))
  expect(screen.queryByRole('heading', { name: 'Анкета №12' })).toBeNull()
  expect(screen.queryByRole('button', { name: 'Мне интересно' })).toBeNull()
  expect(screen.getByText('Сейчас подходящих людей нет. Мы сообщим, когда они появятся.')).toBeTruthy()
})

test('сообщения: обжалование, отправленное дважды, уходит один раз', async () => {
  const penalty = {
    id: 4,
    profileId: 5,
    kind: 'WARNING',
    reason: 'PRESSURE',
    createdAt: '2026-12-01T10:00:00Z',
    until: null,
    appealUntil: '2099-01-01T00:00:00Z',
    appealText: null,
    appealStatus: null,
  }
  let appealed = false
  server((url, options) => {
    if (url === '/api/v1/penalties/4/appeal' && options?.method === 'POST') {
      appealed = true
      return respond(204)
    }
    if (url === '/api/v1/penalties') return respond(200, [appealed ? { ...penalty, appealStatus: 'PENDING' } : penalty])
    return undefined
  })
  open('/inbox')

  fireEvent.click(await screen.findByRole('button', { name: 'Обжаловать' }))
  const text = screen.getByLabelText('Почему вы не согласны')
  fireEvent.change(text, { target: { value: 'Я не согласен' } })
  const form = text.closest('form') as HTMLFormElement
  fireEvent.submit(form)
  fireEvent.submit(form)

  expect(await screen.findByText('Обжалование рассматривает главный менеджер.')).toBeTruthy()
  const sent = requestsTo('/api/v1/penalties/4/appeal', 'POST')
  expect(sent).toHaveLength(1)
  expect(JSON.parse(sent[0][1].body)).toEqual({ text: 'Я не согласен' })
})

test('настройки: согласие даётся одним запросом, пароль меняется одним запросом', async () => {
  let given = ['PROFILE']
  server((url, options) => {
    if (url === '/api/v1/consents') return respond(200, given.map((purpose) => ({ purpose })))
    if (url === '/api/v1/consents/RELIGION' && options?.method === 'PUT') {
      given = ['PROFILE', 'RELIGION']
      return respond(204)
    }
    if (url === '/api/v1/auth/password') return respond(204)
    return undefined
  })
  open('/settings')

  const give = await screen.findByRole('button', { name: 'Согласиться' })
  fireEvent.click(give)
  fireEvent.click(give)
  await waitFor(() => expect(screen.getAllByText('Дано')).toHaveLength(2))
  expect(requestsTo('/api/v1/consents/RELIGION', 'PUT')).toHaveLength(1)

  const current = screen.getByLabelText('Текущий пароль')
  fireEvent.change(current, { target: { value: 'old-password-1' } })
  fireEvent.change(screen.getByLabelText('Новый пароль'), { target: { value: 'new-password-1' } })
  const form = current.closest('form') as HTMLFormElement
  fireEvent.submit(form)
  fireEvent.submit(form)

  expect(await screen.findByText('Пароль изменён. На других устройствах нужно войти заново.')).toBeTruthy()
  expect(requestsTo('/api/v1/auth/password', 'POST')).toHaveLength(1)
})

test('анкета: «Временно скрыть анкету», нажатая дважды, отправляет один запрос', async () => {
  const profile = {
    id: 5,
    status: 'APPROVED',
    hidden: false,
    returnReason: null,
    access: 'OWNER',
    claimed: true,
    claimExpiresAt: null,
    edits: null,
    fields: { name: 'Айбек' },
  }
  server((url, options) => {
    if (url === '/api/v1/profiles/5/hidden' && options?.method === 'PUT') return respond(200, { ...profile, hidden: true })
    if (url === '/api/v1/profiles/5') return respond(200, profile)
    return undefined
  })
  open('/profile/5')

  const hide = await screen.findByRole('button', { name: 'Временно скрыть анкету' })
  fireEvent.click(hide)
  fireEvent.click(hide)

  expect(await screen.findByRole('button', { name: 'Снова показывать анкету' })).toBeTruthy()
  const sent = requestsTo('/api/v1/profiles/5/hidden', 'PUT')
  expect(sent).toHaveLength(1)
  expect(JSON.parse(sent[0][1].body)).toEqual({ hidden: true })
})

// Согласий на странице анкеты два (религия и здоровье), и дать их можно подряд, не дожидаясь ответа
test('анкета: согласие уходит одним запросом, а два разных согласия подряд остаются оба', async () => {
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
  const religion = deferred()
  const health = deferred()
  server((url, options) => {
    if (url === '/api/v1/profiles/5') return respond(200, profile)
    if (url === '/api/v1/consents') return respond(200, [{ purpose: 'PROFILE' }])
    if (url === '/api/v1/consents/RELIGION' && options?.method === 'PUT') return religion.promise
    if (url === '/api/v1/consents/HEALTH' && options?.method === 'PUT') return health.promise
    return undefined
  })
  open('/profile/5')

  const [giveReligion, giveHealth] = await screen.findAllByRole('button', { name: 'Согласиться' })
  fireEvent.click(giveReligion)
  fireEvent.click(giveReligion)
  fireEvent.click(giveHealth)
  await waitFor(() => expect(requestsTo('/api/v1/consents/HEALTH', 'PUT')).toHaveLength(1))
  expect(requestsTo('/api/v1/consents/RELIGION', 'PUT')).toHaveLength(1)

  await act(async () => {
    religion.answer(204)
    health.answer(204)
  })
  // Оба поля открылись: ответ на второе согласие не стёр первое
  expect(await screen.findByLabelText(/Есть ли что-то о здоровье/)).toBeTruthy()
  expect(screen.getByRole('group', { name: /Каким может быть отношение супруга к религии/ })).toBeTruthy()
  expect(screen.queryByRole('button', { name: 'Согласиться' })).toBeNull()
})

const claim = { profileNumber: 12, expiresAt: '2099-01-01T00:00:00Z' }

test('ссылка на анкету: и просьба о письме, и согласие, отправленные дважды, уходят по одному разу', async () => {
  let accepted = false
  server((url, options) => {
    if (url === '/api/v1/auth/me') return respond(200, accepted ? participant : nobody)
    if (url === '/api/v1/claims/abc') return respond(200, claim)
    if (url === '/api/v1/claims/abc/code' && options?.method === 'POST') return respond(204)
    if (url === '/api/v1/claims/abc/accept' && options?.method === 'POST') {
      accepted = true
      return respond(204)
    }
    return undefined
  })
  open('/claim/abc')

  // Второе письмо отменило бы код из первого — человек ввёл бы уже негодный
  const email = await screen.findByLabelText(/^Почта/)
  fireEvent.change(email, { target: { value: 'anna@example.kg' } })
  const first = email.closest('form') as HTMLFormElement
  fireEvent.submit(first)
  fireEvent.submit(first)

  const password = await screen.findByLabelText('Придумайте пароль')
  expect(requestsTo('/api/v1/claims/abc/code', 'POST')).toHaveLength(1)
  fireEvent.change(screen.getByLabelText(/^Код из письма/), { target: { value: '123456' } })
  fireEvent.change(password, { target: { value: 'long-password-1' } })
  fireEvent.click(screen.getByLabelText('Мне есть 18 лет'))
  fireEvent.click(screen.getByLabelText('Я сейчас не в браке'))
  fireEvent.click(screen.getByLabelText('Согласен на анкету'))
  const form = password.closest('form') as HTMLFormElement
  fireEvent.submit(form)
  fireEvent.submit(form)

  await waitFor(() => expect(window.location.pathname).toBe('/profile/12'))
  expect(requestsTo('/api/v1/claims/abc/accept', 'POST')).toHaveLength(1)
})

test('ссылка на анкету: пока идёт удаление, кнопки не работают — второй раз удалить нельзя', async () => {
  const declining = deferred()
  server((url, options) => {
    if (url === '/api/v1/auth/me') return respond(200, nobody)
    if (url === '/api/v1/claims/abc') return respond(200, claim)
    if (url === '/api/v1/claims/abc/decline' && options?.method === 'POST') return declining.promise
    return undefined
  })
  open('/claim/abc')

  const decline = await screen.findByRole('button', { name: 'Удалить анкету' })
  fireEvent.click(decline)
  fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Удалить анкету' }))
  await waitFor(() => expect(requestsTo('/api/v1/claims/abc/decline', 'POST')).toHaveLength(1))

  // Запрос в пути: ни удалить ещё раз, ни принять анкету, которую уже удаляют
  expect(disabled(decline)).toBe(true)
  expect(disabled(screen.getByRole('button', { name: 'Получить код на почту' }))).toBe(true)
  fireEvent.click(decline)
  expect(screen.queryByRole('dialog')).toBeNull()

  await act(async () => declining.answer(204))
  expect(await screen.findByText('Анкета удалена.')).toBeTruthy()
  expect(requestsTo('/api/v1/claims/abc/decline', 'POST')).toHaveLength(1)
})

test('новый пароль по коду из письма: и просьба о письме, и новый пароль, отправленные дважды, уходят по одному разу', async () => {
  server((url, options) => {
    if (url === '/api/v1/auth/me') return respond(200, nobody)
    if (url === '/api/v1/auth/reset/code' && options?.method === 'POST') return respond(204)
    if (url === '/api/v1/auth/reset' && options?.method === 'POST') return respond(204)
    return undefined
  })
  open('/reset')

  const email = screen.getByLabelText('Почта')
  fireEvent.change(email, { target: { value: 'anna@example.kg' } })
  const first = email.closest('form') as HTMLFormElement
  fireEvent.submit(first)
  fireEvent.submit(first)

  const code = await screen.findByLabelText(/^Код из письма/)
  expect(requestsTo('/api/v1/auth/reset/code', 'POST')).toHaveLength(1)
  fireEvent.change(code, { target: { value: '123456' } })
  fireEvent.change(screen.getByLabelText('Новый пароль'), { target: { value: 'long-password-1' } })
  const form = code.closest('form') as HTMLFormElement
  fireEvent.submit(form)
  fireEvent.submit(form)

  expect(await screen.findByText('Пароль изменён. Теперь войдите.')).toBeTruthy()
  expect(requestsTo('/api/v1/auth/reset', 'POST')).toHaveLength(1)
})

// От второго нажатия кнопка защищена, но остаётся плохая связь: запрос дошёл до сервера, а ответ
// потерялся. Человек видит «нет связи», нажимает ещё раз — и сервер отвечает «уже сделано».
// Это должно быть сказано понятно, а не словами «что-то пошло не так».
test('кабинет: анкета уже создана прошлым запросом — на экране понятный текст', async () => {
  server((url, options) =>
    url === '/api/v1/profiles' && options?.method === 'POST' ? respond(409, { code: 'profile.exists' }) : undefined,
  )
  open('/cabinet')

  fireEvent.click(await screen.findByRole('button', { name: /Начать анкету/ }))

  expect((await screen.findByRole('alert')).textContent).toBe('Анкета у вас уже есть. Обновите страницу, чтобы её увидеть.')
})

test('анкета: на проверку она уже ушла прошлым запросом — на экране понятный текст', async () => {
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
  server((url, options) => {
    if (url === '/api/v1/profiles/5/submit' && options?.method === 'POST') return respond(409, { code: 'profile.already_submitted' })
    if (url === '/api/v1/profiles/5') return respond(200, profile)
    return undefined
  })
  open('/profile/5')

  fireEvent.click(await screen.findByRole('button', { name: 'Отправить на проверку' }))

  expect((await screen.findByRole('alert')).textContent).toBe('Анкета уже отправлена на проверку.')
})
