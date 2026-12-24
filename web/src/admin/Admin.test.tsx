import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { api } from '../api'
import App from '../App'
import i18n from '../i18n'
import { BRAND } from '../brandName'

// Панель менеджера без сервера: fetch подменён. Таблица ниже — что «отвечает сервер» на чтение.
const fetchMock = vi.fn()
// Настоящий setTimeout запоминаем до подмены часов: по нему тест ждёт, пока часы в его руках
const realSetTimeout = globalThis.setTimeout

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

const chief = { id: 1, role: 'CHIEF_MANAGER', managesSex: null }
const manager = { id: 2, role: 'MANAGER', managesSex: 'FEMALE' }
const report = (id: number, from: number, to: number) => ({
  report: { id, reporterProfileId: from, targetProfileId: to, reason: 'PRESSURE', text: null, dueAt: '2026-12-23T10:00:00Z' },
  overdue: false,
  proposed: 'WARNING',
  earlier: [],
})

let server: Record<string, unknown>

function open(path: string) {
  window.history.pushState({}, '', path)
  render(<App />)
}

function posts(url: string) {
  return fetchMock.mock.calls
    .filter(([calledUrl, options]) => calledUrl === url && options?.method === 'POST')
    .map(([, options]) => (options.body ? JSON.parse(options.body) : undefined))
}

/** Запросы на чтение по адресу. */
function gets(url: string) {
  return fetchMock.mock.calls.filter(([calledUrl, options]) => calledUrl === url && options?.method === 'GET')
}

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock)
  vi.stubGlobal('scrollTo', vi.fn())
  // jsdom не умеет прокручивать ленту разделов
  Element.prototype.scrollTo = vi.fn()
  server = {
    '/api/v1/auth/me': { id: null, role: null, mustChangePassword: false },
    '/api/admin/v1/auth/me': chief,
    '/api/admin/v1/reviews': [],
    '/api/admin/v1/claims': [],
    '/api/admin/v1/pairs': [],
    '/api/admin/v1/reports': [],
    '/api/admin/v1/appeals': [],
    '/api/admin/v1/invite-requests': [],
    '/api/admin/v1/metrics': { approvedMen: 4, approvedWomen: 31, gateNeeded: 30, profiles: 40, submitted: 38, approved: 35 },
  }
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    if (options?.method === 'POST') return respond(200, {})
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
})

afterEach(async () => {
  cleanup()
  fetchMock.mockReset()
  await i18n.changeLanguage('ru')
})

test('вход менеджера: только почта и пароль, без второго шага; после входа открывается панель', async () => {
  server['/api/admin/v1/auth/me'] = { id: null, role: null, managesSex: null }
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    if (url === '/api/admin/v1/auth/login') return respond(200, chief)
    if (options?.method === 'POST') return respond(200, {})
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
  open('/admin')

  fireEvent.change(await screen.findByLabelText('Почта'), { target: { value: 'chief@example.kg' } })
  fireEvent.change(screen.getByLabelText('Пароль'), { target: { value: 'manager-password' } })
  // Других полей в форме нет: кода из приложения больше не спрашиваем
  expect(screen.getAllByRole('textbox')).toHaveLength(1)
  // Забытый пароль менеджер меняет на той же странице, что и участник, и возвращается в панель
  expect(screen.getByRole('link', { name: 'Забыли пароль?' }).getAttribute('href')).toBe('/reset?from=admin')
  fireEvent.click(screen.getByRole('button', { name: 'Войти' }))

  const today = await screen.findByRole('heading', { level: 1, name: 'Сегодня' })
  expect(posts('/api/admin/v1/auth/login')).toEqual([{ email: 'chief@example.kg', password: 'manager-password' }])
  expect(screen.getByRole('link', { name: 'Команда' })).toBeTruthy()
  // Раздела, где менеджер выдавал код для смены пароля, больше нет: код приходит человеку письмом
  expect(screen.queryByRole('link', { name: /Сброс пароля/ })).toBeNull()
  // Адрес тот же, а экран другой: вкладка названа по новому экрану, фокус — на его заголовке,
  // а не на исчезнувшей кнопке «Войти»
  await waitFor(() => expect(document.title).toBe(`Сегодня — ${BRAND}`))
  expect(document.activeElement).toBe(today)
})

test('в меню и на первой странице видно, сколько дел и сколько из них просрочено', async () => {
  server['/api/admin/v1/reviews'] = [{ id: 5, sex: 'MALE', dueAt: '2026-12-20T10:00:00Z', overdue: true }, { id: 6, sex: 'FEMALE', dueAt: '2026-12-30T10:00:00Z', overdue: false }]
  server['/api/admin/v1/pairs'] = [{ overdue: false }]
  open('/admin')

  const menu = await screen.findByRole('navigation', { name: 'Разделы панели' })
  expect(await within(menu).findByLabelText('дел: 2')).toBeTruthy()
  expect(within(menu).getByRole('link', { name: /Анкеты/ }).getAttribute('href')).toBe('/admin/reviews')

  const work = within(screen.getByRole('region', { name: 'Дела' }))
  expect(work.getByRole('link', { name: /Анкеты на проверке/ }).textContent).toContain('срок вышел: 1')
  expect(work.getByRole('link', { name: /Просьбы о помощи/ }).textContent).toContain('все в срок')
  // Обязательных звонков парам больше нет: в меню раздел называется по тому, что в нём осталось
  expect(within(menu).getByRole('link', { name: /Помощь парам/ }).getAttribute('href')).toBe('/admin/pairs')
  expect(work.getByRole('link', { name: /^Жалобы/ }).textContent).toContain('дел нет')
})

test('шкала открытия подбора: сколько одобренных анкет из нужного числа', async () => {
  open('/admin')

  const gate = await screen.findByRole('list', { name: 'Открытие подбора' })
  const [men, women] = within(gate).getAllByRole('listitem')
  expect(men.textContent).toBe('Парни4 из 30')
  expect(women.textContent).toBe('Девушки31 из 30набрано')
  expect(screen.getByText('Подбор откроется, когда наберётся по 30 одобренных анкет парней и девушек.')).toBeTruthy()

  // Полосы пути анкеты: число и доля от первого шага написаны текстом и видны всегда.
  // Глаз видит короткое «95%», программа чтения с экрана — полную фразу; она же в подсказке браузера.
  const path = screen.getByRole('list', { name: 'Путь анкеты' })
  const rows = within(path).getAllByRole('listitem')
  expect(rows.map((row) => row.textContent)).toEqual([
    'Создано40первый шаг',
    'Отправлено на проверку3895%95% от первого шага',
    'Одобрено сейчас3588%88% от первого шага',
  ])
  expect(rows.map((row) => row.title)).toEqual(['первый шаг', '95% от первого шага', '88% от первого шага'])
  expect(within(rows[1]).getByText('95%').getAttribute('aria-hidden')).toBe('true')
})

test('обычный менеджер не видит раздел «Команда», прямой адрес уводит на первую страницу', async () => {
  server['/api/admin/v1/auth/me'] = manager
  open('/admin/team')

  expect((await screen.findByRole('heading', { level: 1 })).textContent).toBe('Сегодня')
  expect(screen.queryByRole('link', { name: 'Команда' })).toBeNull()
  expect(screen.getByText('Ведёт анкеты: девушек')).toBeTruthy()
  // Обжалования видит только главный менеджер — обычный их даже не запрашивает
  expect(fetchMock.mock.calls.some(([url]) => url === '/api/admin/v1/appeals')).toBe(false)
})

test('заметка у каждой жалобы своя и уходит на сервер вместе с решением', async () => {
  server['/api/admin/v1/reports'] = [report(7, 11, 12), report(8, 13, 14)]
  open('/admin/reports')

  const [first, second] = (await screen.findAllByLabelText('Заметка')) as HTMLInputElement[]
  fireEvent.change(first, { target: { value: 'Переписка это не подтверждает' } })
  expect(second.value).toBe('')

  fireEvent.click(screen.getAllByRole('button', { name: 'Жалоба не подтвердилась' })[0])
  await waitFor(() => expect(posts('/api/admin/v1/reports/7/resolve')).toEqual([{ justified: false, note: 'Переписка это не подтверждает' }]))
  expect(posts('/api/admin/v1/reports/8/resolve')).toEqual([])
})

test('мера по жалобе применяется только после подтверждения', async () => {
  server['/api/admin/v1/reports'] = [report(7, 11, 12)]
  open('/admin/reports')

  fireEvent.click(await screen.findByRole('button', { name: 'Жалоба верна — применить меру' }))
  let dialog = await screen.findByRole('dialog')
  expect(within(dialog).getByRole('heading').textContent).toBe('Применить меру к анкете №12?')
  fireEvent.click(within(dialog).getByRole('button', { name: 'Отмена' }))
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
  expect(posts('/api/admin/v1/reports/7/resolve')).toEqual([])

  fireEvent.click(screen.getByRole('button', { name: 'Жалоба верна — применить меру' }))
  dialog = await screen.findByRole('dialog')
  fireEvent.click(within(dialog).getByRole('button', { name: 'Применить меру' }))
  await waitFor(() => expect(posts('/api/admin/v1/reports/7/resolve')).toEqual([{ justified: true, note: '' }]))
})

test('проверка анкеты: возраст рядом с датой рождения, одобрение — после подтверждения', async () => {
  server['/api/admin/v1/reviews/9'] = {
    id: 9,
    relativeStarted: true,
    hasHealthNote: false,
    fields: { name: 'Айжана', sex: 'FEMALE', birthDate: '2000-01-15', preferredLanguage: 'RUSSIAN' },
  }
  server['/api/admin/v1/profiles/9/photos'] = [{ id: 3, selfie: false, present: true }, { id: 4, selfie: true, present: true }]
  server['/api/admin/v1/profiles/9/test-check'] = { tooFast: true, sameAnswers: false, seconds: 40 }
  open('/admin/reviews/9')

  expect((await screen.findByRole('heading', { level: 1 })).textContent).toBe('Анкета №9')
  const age = new Date().getFullYear() - 2000 - (new Date() < new Date(new Date().getFullYear(), 0, 15) ? 1 : 0)
  expect(await screen.findByText(new RegExp(`^15\\.01\\.2000 · ${age} (год|года|лет)$`))).toBeTruthy()
  expect(screen.getByRole('img', { name: 'Селфи' }).getAttribute('src')).toBe('/api/admin/v1/photos/4')
  // Менеджер видит язык общения: на нём он и позвонит человеку
  expect(screen.getByText('На каком языке удобнее общаться').parentElement?.textContent).toBe('На каком языке удобнее общатьсяРусский')
  expect(screen.getByText('Анкету начал родственник; человек её принял.')).toBeTruthy()
  expect(screen.getByText('Тест пройден очень быстро (40 с). Возможно, человек отвечал не читая.')).toBeTruthy()

  fireEvent.click(screen.getByRole('button', { name: 'Одобрить' }))
  const dialog = await screen.findByRole('dialog')
  expect(posts('/api/admin/v1/reviews/9/approve')).toEqual([])
  fireEvent.click(within(dialog).getByRole('button', { name: 'Одобрить' }))
  await waitFor(() => expect(posts('/api/admin/v1/reviews/9/approve')).toHaveLength(1))
  // После решения менеджер возвращается к очереди
  expect(await screen.findByRole('heading', { level: 1, name: 'Анкеты на проверке' })).toBeTruthy()
})

// Первый пароль менеджеру задаёт главный: сменить его на свой можно в панели любому менеджеру
test('менеджер меняет свой пароль: оба пароля уходят на сервер, неверный текущий — понятный текст', async () => {
  server['/api/admin/v1/auth/me'] = manager
  let wrong = true
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    if (url === '/api/admin/v1/auth/password') {
      if (wrong) return respond(422, { status: 422, code: 'password.wrong' })
      return Promise.resolve(new Response(null, { status: 204 }))
    }
    if (options?.method === 'POST') return respond(200, {})
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
  open('/admin')

  fireEvent.click(await screen.findByRole('link', { name: 'Пароль и оформление' }))
  expect(await screen.findByRole('heading', { level: 1, name: 'Пароль и оформление' })).toBeTruthy()
  fireEvent.change(screen.getByLabelText('Текущий пароль'), { target: { value: 'given-by-chief-1' } })
  fireEvent.change(screen.getByLabelText(/^Новый пароль/), { target: { value: 'my-own-password-2' } })
  fireEvent.click(screen.getByRole('button', { name: 'Сохранить' }))
  expect((await screen.findByRole('alert')).textContent).toContain('Текущий пароль неверный')

  wrong = false
  fireEvent.click(screen.getByRole('button', { name: 'Сохранить' }))
  expect(await screen.findByText('Пароль изменён. На других устройствах нужно войти заново.')).toBeTruthy()
  expect(posts('/api/admin/v1/auth/password')).toEqual([
    { currentPassword: 'given-by-chief-1', newPassword: 'my-own-password-2' },
    { currentPassword: 'given-by-chief-1', newPassword: 'my-own-password-2' },
  ])
  // После успеха поля очищены
  expect((screen.getByLabelText('Текущий пароль') as HTMLInputElement).value).toBe('')
})

const noConnection = 'Нет связи с сервером. Проверьте интернет и попробуйте ещё раз.'
const nobody = { id: null, role: null, managesSex: null }

/** Перейти по адресу внутри уже открытого сайта — как кнопкой «назад» или ссылкой. */
function go(path: string) {
  act(() => {
    window.history.pushState({}, '', path)
    window.dispatchEvent(new PopStateEvent('popstate'))
  })
}

test('сервер не ответил, кто вошёл: панель не показывает форму входа, а даёт повторить', async () => {
  let online = false
  fetchMock.mockImplementation((url: string) => {
    if (url === '/api/admin/v1/auth/me' && !online) return Promise.reject(new TypeError('Failed to fetch'))
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
  open('/admin')

  expect((await screen.findByRole('alert')).textContent).toBe(noConnection)
  expect(screen.queryByLabelText('Пароль')).toBeNull()

  online = true
  fireEvent.click(screen.getByRole('button', { name: 'Повторить' }))
  const today = await screen.findByRole('heading', { level: 1, name: 'Сегодня' })
  // Кнопки «Повторить» больше нет: фокус не пропал, он на заголовке панели
  await waitFor(() => expect(document.activeElement).toBe(today))
})

test('вход пропал посреди работы: вместо ошибок в разделах — форма входа', async () => {
  let expired = false
  fetchMock.mockImplementation((url: string) => {
    if (expired) return url.endsWith('/auth/me') ? respond(200, nobody) : respond(401, { code: 'auth.required' })
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
  open('/admin')
  const menu = await screen.findByRole('navigation', { name: 'Разделы панели' })

  expired = true
  fireEvent.click(within(menu).getByRole('link', { name: /Анкеты/ }))

  const signIn = await screen.findByRole('heading', { level: 1, name: 'Вход для менеджеров' })
  // Форма появилась сама, посреди работы — она говорит почему
  expect(screen.getByRole('alert').textContent).toBe('Вход устарел. Войдите снова.')
  // Вкладка больше не называется разделом, которого на экране нет, а фокус — на заголовке формы
  await waitFor(() => expect(document.title).toBe(`Вход для менеджеров — ${BRAND}`))
  expect(document.activeElement).toBe(signIn)
})

test('после входа менеджера о нём знает и сайт: в шапке ссылка на панель, а не «Войти»', async () => {
  server['/api/admin/v1/auth/me'] = nobody
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    if (url === '/api/admin/v1/auth/login') {
      server['/api/v1/auth/me'] = { id: 1, role: 'CHIEF_MANAGER', mustChangePassword: false }
      return respond(200, chief)
    }
    if (options?.method === 'POST') return respond(200, {})
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
  open('/admin')

  fireEvent.change(await screen.findByLabelText('Почта'), { target: { value: 'chief@example.kg' } })
  fireEvent.change(screen.getByLabelText('Пароль'), { target: { value: 'manager-password' } })
  fireEvent.click(screen.getByRole('button', { name: 'Войти' }))
  expect(await screen.findByRole('heading', { level: 1, name: 'Сегодня' })).toBeTruthy()

  go('/')
  await waitFor(() => {
    const header = within(screen.getByRole('banner'))
    expect(header.getAllByRole('link', { name: 'Панель менеджера' }).length).toBeGreaterThan(0)
    expect(header.queryAllByRole('link', { name: 'Войти' })).toHaveLength(0)
  })
})

test('выйти из панели не получилось — об этом сказано; получилось — сайт тоже знает, что никто не вошёл', async () => {
  server['/api/v1/auth/me'] = { id: 1, role: 'CHIEF_MANAGER', mustChangePassword: false }
  let online = false
  fetchMock.mockImplementation((url: string) => {
    if (url === '/api/v1/auth/logout') {
      if (!online) return Promise.reject(new TypeError('Failed to fetch'))
      server['/api/v1/auth/me'] = { id: null, role: null, mustChangePassword: false }
      server['/api/admin/v1/auth/me'] = nobody
      return respond(204)
    }
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
  open('/admin')

  fireEvent.click(await screen.findByRole('button', { name: 'Выйти' }))
  expect((await screen.findByRole('alert')).textContent).toBe(noConnection)
  // Менеджер всё ещё в панели
  expect(screen.getByRole('heading', { level: 1, name: 'Сегодня' })).toBeTruthy()

  online = true
  fireEvent.click(screen.getByRole('button', { name: 'Выйти' }))
  expect(await screen.findByRole('heading', { level: 1, name: 'Вход для менеджеров' })).toBeTruthy()
  // Менеджер вышел сам: «вход устарел» ему не пишем — даже если после выхода пришёл ответ
  // «нужно войти» на запрос, отправленный ещё из панели
  fetchMock.mockImplementation((url: string) =>
    url === '/api/admin/v1/pairs' ? respond(401, { code: 'auth.required' }) : url in server ? respond(200, server[url]) : respond(404, {}),
  )
  await act(() => api.get('/api/admin/v1/pairs').catch(() => undefined))
  expect(screen.getByRole('heading', { level: 1, name: 'Вход для менеджеров' })).toBeTruthy()
  expect(screen.queryByText('Вход устарел. Войдите снова.')).toBeNull()

  fireEvent.click(screen.getByRole('link', { name: 'На сайт' }))
  await waitFor(() => {
    const header = within(screen.getByRole('banner'))
    expect(header.getAllByRole('link', { name: 'Войти' }).length).toBeGreaterThan(0)
    expect(header.queryAllByRole('link', { name: 'Панель менеджера' })).toHaveLength(0)
  })
})

// ── Числа в меню ────────────────────────────────────────────────────────────
// Список пар («/api/admin/v1/pairs») в этих тестах запрашивает только меню: по нему и считаем,
// сколько раз панель обновляла числа. Раздел «Пары» тесты не открывают.

test('числа в меню запрашиваются при открытии панели, а не при каждом переходе между разделами', async () => {
  open('/admin')
  const menu = await screen.findByRole('navigation', { name: 'Разделы панели' })
  await waitFor(() => expect(gets('/api/admin/v1/pairs')).toHaveLength(1))

  fireEvent.click(within(menu).getByRole('link', { name: 'Приглашения' }))
  expect(await screen.findByRole('heading', { level: 1, name: 'Коды приглашения' })).toBeTruthy()
  fireEvent.click(within(menu).getByRole('link', { name: 'Сегодня' }))
  expect(await screen.findByRole('heading', { level: 1, name: 'Сегодня' })).toBeTruthy()
  // Первая страница открылась второй раз и запросила свои данные — значит, всё, что панель
  // делает при переходе, уже сделано
  await waitFor(() => expect(gets('/api/admin/v1/metrics')).toHaveLength(2))

  expect(gets('/api/admin/v1/pairs')).toHaveLength(1)
})

test('после решения по анкете числа обновляются один раз, хотя менеджер ещё и переходит к очереди', async () => {
  server['/api/admin/v1/reviews/9'] = { id: 9, relativeStarted: false, hasHealthNote: false, fields: { name: 'Айжана', sex: 'FEMALE' } }
  server['/api/admin/v1/profiles/9/photos'] = []
  open('/admin/reviews/9')

  fireEvent.click(await screen.findByRole('button', { name: 'Одобрить' }))
  fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Одобрить' }))
  expect(await screen.findByRole('heading', { level: 1, name: 'Анкеты на проверке' })).toBeTruthy()
  // Очередь запросила свой список — переход закончен
  await waitFor(() => expect(gets('/api/admin/v1/claims').length).toBeGreaterThanOrEqual(3))

  // Открытие панели и одобрение; сам переход к очереди числа не запрашивает
  expect(gets('/api/admin/v1/pairs')).toHaveLength(2)
})

test('числа обновляются сами, когда им больше двух минут и панель на экране', async () => {
  /** Дождаться проверки без waitFor: он ждёт по часам, а часы в этом тесте подменены. */
  async function until(check: () => void) {
    for (let attempt = 0; ; attempt++) {
      try {
        return check()
      } catch (error) {
        if (attempt >= 200) throw error
      }
      await act(() => new Promise<void>((resolve) => realSetTimeout(resolve, 5)))
    }
  }
  const pass = (ms: number) => act(() => vi.advanceTimersByTimeAsync(ms))
  function setTab(state: 'visible' | 'hidden') {
    Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => state })
    act(() => {
      document.dispatchEvent(new Event('visibilitychange'))
    })
  }
  vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval', 'Date'] })
  try {
    open('/admin')
    await until(() => expect(gets('/api/admin/v1/pairs')).toHaveLength(1))

    // Прошло полторы минуты: числа ещё свежие
    await pass(90_000)
    expect(gets('/api/admin/v1/pairs')).toHaveLength(1)
    // Больше двух минут
    await pass(40_000)
    expect(gets('/api/admin/v1/pairs')).toHaveLength(2)

    // Вкладка скрыта: чисел никто не видит, запросов нет, сколько бы ни прошло
    setTab('hidden')
    await pass(10 * 60_000)
    expect(gets('/api/admin/v1/pairs')).toHaveLength(2)

    // Менеджер вернулся на вкладку — числа устарели, запрашиваем сразу
    setTab('visible')
    expect(gets('/api/admin/v1/pairs')).toHaveLength(3)
    // Ушёл и сразу вернулся: числа свежие, второй запрос не нужен
    setTab('hidden')
    setTab('visible')
    expect(gets('/api/admin/v1/pairs')).toHaveLength(3)
  } finally {
    vi.useRealTimers()
    Reflect.deleteProperty(document, 'visibilityState')
  }
})

/** Дождаться проверки без waitFor: он ждёт по часам, а часы в этих тестах подменены. */
async function untilTrue(check: () => void) {
  for (let attempt = 0; ; attempt++) {
    try {
      return check()
    } catch (error) {
      if (attempt >= 200) throw error
    }
    await act(() => new Promise<void>((resolve) => realSetTimeout(resolve, 5)))
  }
}

test('числа не загрузились: прежние остаются на экране, а панель спрашивает снова через полминуты, не через две', async () => {
  server['/api/admin/v1/reviews'] = [{ id: 5, sex: 'MALE', dueAt: '2026-12-30T10:00:00Z', overdue: false }]
  const pass = (ms: number) => act(() => vi.advanceTimersByTimeAsync(ms))
  vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval', 'Date'] })
  try {
    open('/admin')
    await untilTrue(() => expect(screen.getByRole('navigation', { name: 'Разделы панели' })).toBeTruthy())
    const menu = screen.getByRole('navigation', { name: 'Разделы панели' })
    await untilTrue(() => expect(within(menu).getByLabelText('дел: 1')).toBeTruthy())

    // Связь пропала: следующий запрос чисел срывается
    const working = fetchMock.getMockImplementation()
    fetchMock.mockImplementation((url: string, options?: RequestInit) =>
      url === '/api/admin/v1/pairs' ? respond(503) : (working?.(url, options) as Promise<Response>),
    )
    await pass(130_000)
    await untilTrue(() => expect(gets('/api/admin/v1/pairs')).toHaveLength(2))
    // Ответы (и отказ) дошли до страницы
    await act(() => new Promise<void>((resolve) => realSetTimeout(resolve, 30)))
    // Число, которое было на экране, не исчезло
    expect(within(menu).getByLabelText('дел: 1')).toBeTruthy()

    // Связь вернулась. Ждать ещё две минуты не нужно: неудачный запрос «свежим» не считается
    if (working) fetchMock.mockImplementation(working)
    server['/api/admin/v1/reviews'] = []
    await pass(30_000)
    await untilTrue(() => expect(gets('/api/admin/v1/pairs')).toHaveLength(3))
    await untilTrue(() => expect(within(menu).queryByLabelText('дел: 1')).toBeNull())
  } finally {
    vi.useRealTimers()
  }
})

test('числа не загрузились при открытии панели: первый же переход между разделами спрашивает их снова', async () => {
  server['/api/admin/v1/reviews'] = [{ id: 5, sex: 'MALE', dueAt: '2026-12-30T10:00:00Z', overdue: false }]
  let online = false
  const working = fetchMock.getMockImplementation()
  fetchMock.mockImplementation((url: string, options?: RequestInit) =>
    url === '/api/admin/v1/pairs' && !online ? Promise.reject(new TypeError('Failed to fetch')) : (working?.(url, options) as Promise<Response>),
  )
  open('/admin')
  const menu = await screen.findByRole('navigation', { name: 'Разделы панели' })
  await waitFor(() => expect(gets('/api/admin/v1/pairs')).toHaveLength(1))
  // Отказ дошёл до страницы: чисел нет
  await act(() => new Promise((resolve) => setTimeout(resolve, 30)))
  expect(within(menu).queryByLabelText('дел: 1')).toBeNull()

  // Связь вернулась, менеджер открыл другой раздел — таймера (полминуты) ждать не пришлось
  online = true
  fireEvent.click(within(menu).getByRole('link', { name: 'Приглашения' }))

  expect(await within(menu).findByLabelText('дел: 1')).toBeTruthy()
  expect(gets('/api/admin/v1/pairs')).toHaveLength(2)
})

test('старый запрос чисел ответил позже нового: на экране остаются числа нового', async () => {
  const one = [{ id: 5, sex: 'MALE', dueAt: '2026-12-30T10:00:00Z', overdue: false }]
  const two = [...one, { id: 6, sex: 'FEMALE', dueAt: '2026-12-30T10:00:00Z', overdue: false }]
  // Первый запрос очереди анкет завис; все следующие отвечают сразу
  const hung = deferred()
  const working = fetchMock.getMockImplementation()
  let asked = 0
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    if (url === '/api/admin/v1/reviews' && options?.method === 'GET') return ++asked === 1 ? hung.promise : respond(200, one)
    return working?.(url, options) as Promise<Response>
  })
  const pass = (ms: number) => act(() => vi.advanceTimersByTimeAsync(ms))
  vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval', 'Date'] })
  try {
    open('/admin')
    await untilTrue(() => expect(screen.getByRole('navigation', { name: 'Разделы панели' })).toBeTruthy())
    const menu = screen.getByRole('navigation', { name: 'Разделы панели' })
    await untilTrue(() => expect(gets('/api/admin/v1/reviews').length).toBeGreaterThanOrEqual(1))

    // Через две минуты числа запрошены снова, и этот запрос ответил: в очереди одна анкета
    await pass(130_000)
    await untilTrue(() => expect(within(menu).getByLabelText('дел: 1')).toBeTruthy())

    // Теперь отвечает первый, зависший: в нём очередь ещё из двух анкет
    hung.answer(200, two)
    await act(() => new Promise<void>((resolve) => realSetTimeout(resolve, 30)))
    expect(within(menu).getByLabelText('дел: 1')).toBeTruthy()
    expect(within(menu).queryByLabelText('дел: 2')).toBeNull()
  } finally {
    vi.useRealTimers()
  }
})

// ── Загрузка разделов ───────────────────────────────────────────────────────

test('жалобы с обжалованиями и анкета с подсказкой о тесте запрашиваются одновременно, а не по очереди', async () => {
  const reports = deferred()
  const review = deferred()
  server['/api/admin/v1/profiles/9/photos'] = []
  server['/api/admin/v1/profiles/9/test-check'] = { tooFast: true, sameAnswers: false, seconds: 40 }
  fetchMock.mockImplementation((url: string) => {
    if (url === '/api/admin/v1/reports') return reports.promise
    if (url === '/api/admin/v1/reviews/9') return review.promise
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
  open('/admin/reports')

  // Жалобы ещё в пути, а обжалования уже запрошены: один раз для чисел в меню, второй — разделом
  await waitFor(() => expect(gets('/api/admin/v1/appeals')).toHaveLength(2))
  await act(async () => reports.answer(200, [report(7, 11, 12)]))
  expect(await screen.findByText('Жалоба №7: анкета №11 на анкету №12')).toBeTruthy()

  go('/admin/reviews/9')
  // Анкета ещё в пути, а подсказка о тесте уже запрошена
  await waitFor(() => expect(gets('/api/admin/v1/profiles/9/test-check')).toHaveLength(1))
  await act(async () =>
    review.answer(200, { id: 9, relativeStarted: false, hasHealthNote: false, fields: { name: 'Айжана', sex: 'FEMALE' } }),
  )
  expect(await screen.findByText('Тест пройден очень быстро (40 с). Возможно, человек отвечал не читая.')).toBeTruthy()
})

// Заголовок берётся из адреса, а данные — из загрузки. Без перезагрузки менеджер одобрил бы
// анкету №10, глядя на данные анкеты №9
test('номер анкеты в адресе сменился на той же странице — на проверке открыта новая анкета, а не прежняя', async () => {
  const review = (id: number, name: string) => ({ id, relativeStarted: false, hasHealthNote: false, fields: { name, sex: 'FEMALE' } })
  server['/api/admin/v1/reviews/9'] = review(9, 'Айжана')
  server['/api/admin/v1/reviews/10'] = review(10, 'Бегимай')
  server['/api/admin/v1/profiles/9/photos'] = []
  server['/api/admin/v1/profiles/10/photos'] = []
  open('/admin/reviews/9')
  expect(await screen.findByText('Айжана')).toBeTruthy()

  go('/admin/reviews/10')

  expect(await screen.findByText('Бегимай')).toBeTruthy()
  expect(screen.queryByText('Айжана')).toBeNull()
  expect(screen.getByRole('heading', { level: 1 }).textContent).toBe('Анкета №10')
})

const call = (pairId: number, profileNumber: number, more: Record<string, unknown> = {}) => ({
  pairId,
  stage: 'MUTUAL',
  task: 'HELP',
  side: 'FEMALE',
  profileNumber,
  otherProfileNumber: 30,
  attempts: 0,
  dueAt: '2099-01-01T10:00:00Z',
  overdue: false,
  ...more,
})

// Каждое открытие дела сервер пишет в журнал, а ответы приходят не по порядку
test('дело пары: двойное нажатие «Открыть» — один запрос; запоздавший ответ не подменяет открытое дело', async () => {
  const first = deferred()
  const second = deferred()
  server['/api/admin/v1/pairs'] = [call(1, 21), call(2, 22)]
  fetchMock.mockImplementation((url: string) => {
    if (url === '/api/admin/v1/pairs/1?side=FEMALE') return first.promise
    if (url === '/api/admin/v1/pairs/2?side=FEMALE') return second.promise
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
  open('/admin/pairs')

  const [openFirst, openSecond] = await screen.findAllByRole('button', { name: 'Открыть' })
  fireEvent.click(openFirst)
  fireEvent.click(openFirst)
  // Менеджер передумал и открыл второе дело, пока первое ещё открывалось
  fireEvent.click(openSecond)
  await waitFor(() => expect(gets('/api/admin/v1/pairs/2?side=FEMALE')).toHaveLength(1))
  expect(gets('/api/admin/v1/pairs/1?side=FEMALE')).toHaveLength(1)

  // Пункта «brandNewItem» в словаре нет: вместо имени ключа называем раздел
  const flags = [{ section: 'FAMILY', questionId: null, item: 'brandNewItem' }]
  await act(async () => second.answer(200, { task: call(2, 22), name: 'Бегимай', phone: '+996700000002', relativeStarted: false, redFlags: flags }))
  expect(await screen.findByText('Бегимай')).toBeTruthy()
  expect(screen.getByText('В этих темах двое расходятся сильнее всего: Семья')).toBeTruthy()

  // Ответ на первое дело пришёл позже: на экране остаётся второе
  await act(async () => first.answer(200, { task: call(1, 21), name: 'Айжана', phone: '+996700000001', relativeStarted: false, redFlags: [] }))
  expect(screen.getByText('Бегимай')).toBeTruthy()
  expect(screen.queryByText('Айжана')).toBeNull()
})

/** Открыть единственное дело в списке: сервер отдаёт имя и телефон человека своей стороны. */
async function openTask(task: ReturnType<typeof call>) {
  server['/api/admin/v1/pairs'] = [task]
  server[`/api/admin/v1/pairs/${task.pairId}?side=FEMALE`] = { task, name: 'Айжана', phone: '+996700000001', relativeStarted: false, redFlags: [] }
  open('/admin/pairs')
  fireEvent.click(await screen.findByRole('button', { name: 'Открыть' }))
  return (await screen.findByText('Айжана')).closest('li') as HTMLElement
}

// Знакомятся люди сами. Менеджер звонит только тому, кто его позвал, и согласия на телефон не записывает
test('просьба о помощи: менеджер звонит человеку и записывает итог с заметкой', async () => {
  const row = await openTask(call(4, 21, { attempts: 2 }))

  expect(screen.getByRole('heading', { level: 1 }).textContent).toBe('Помощь парам')
  expect(within(row).getByText('Позвонить: Пара №4 · анкета №21 (девушка)')).toBeTruthy()
  expect(within(row).getByText('не дозвонились: 2')).toBeTruthy()
  expect(within(row).getByRole('link', { name: '+996 700 000 001' }).getAttribute('href')).toBe('tel:+996700000001')
  expect(within(row).getByText(/Человек сам попросил позвонить/)).toBeTruthy()
  // Итогов три, и среди них нет «согласен» и «не согласен»: это решает сам человек кнопкой на сайте
  const outcomes = within(within(row).getByRole('group', { name: 'Итог звонка' })).getAllByRole('button')
  expect(outcomes.map((button) => button.textContent)).toEqual(['Поговорили', 'Не ответил(а)', 'Давление или страх'])
  expect(within(row).queryByLabelText(/Телефон родственника/)).toBeNull()

  fireEvent.change(within(row).getByLabelText('Заметка'), { target: { value: 'обсудили встречу' } })
  fireEvent.click(within(row).getByRole('button', { name: 'Поговорили' }))

  await waitFor(() => expect(posts('/api/admin/v1/pairs/4/help')).toEqual([{ side: 'FEMALE', outcome: 'DONE', note: 'обсудили встречу' }]))
})

test('просьба о помощи после обмена телефонами: «давление» менеджер уже не записывает', async () => {
  const row = await openTask(call(4, 21, { stage: 'INTRODUCED' }))

  const outcomes = within(within(row).getByRole('group', { name: 'Итог звонка' })).getAllByRole('button')
  expect(outcomes.map((button) => button.textContent)).toEqual(['Поговорили', 'Не ответил(а)'])
})

test('сообщение о давлении: главный менеджер звонит человеку и решает — вернуть пару или закрыть', async () => {
  const row = await openTask(call(4, 21, { stage: 'ESCALATED', task: 'ESCALATED' }))

  expect(within(row).getByText('Сообщение о давлении: Пара №4 · анкета №21 (девушка)')).toBeTruthy()
  expect(within(row).getByText(/Второй человек о сообщении не знает — не говорите ему/)).toBeTruthy()
  // Итог звонка здесь не записывают: дело закрывает решение
  expect(within(row).queryByRole('group', { name: 'Итог звонка' })).toBeNull()
  const decision = within(within(row).getByRole('group', { name: 'Решение главного менеджера' }))

  fireEvent.click(decision.getByRole('button', { name: 'Вернуть пару' }))

  await waitFor(() => expect(posts('/api/admin/v1/pairs/4/resolve')).toEqual([{ resume: true }]))
})

test('сообщение о давлении: пару закрывают только после подтверждения — вернуть её нельзя', async () => {
  const row = await openTask(call(4, 21, { stage: 'ESCALATED', task: 'ESCALATED' }))

  fireEvent.click(within(row).getByRole('button', { name: 'Закрыть пару' }))
  let dialog = await screen.findByRole('dialog')
  expect(within(dialog).getByText(/Вернуть её будет нельзя/)).toBeTruthy()
  fireEvent.click(within(dialog).getByRole('button', { name: 'Отмена' }))
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
  expect(posts('/api/admin/v1/pairs/4/resolve')).toEqual([])

  fireEvent.click(within(row).getByRole('button', { name: 'Закрыть пару' }))
  dialog = await screen.findByRole('dialog')
  fireEvent.click(within(dialog).getByRole('button', { name: 'Закрыть пару' }))

  await waitFor(() => expect(posts('/api/admin/v1/pairs/4/resolve')).toEqual([{ resume: false }]))
})

test('срок кода приглашения: по-русски «до даты», по-киргизски слово стоит после даты', async () => {
  server['/api/admin/v1/invites'] = [{ code: 'ABCD2345', expiresAt: '2099-01-05T10:00:00Z', used: false }]
  open('/admin/invites')

  expect(await screen.findByText('до 05.01.2099')).toBeTruthy()
  await act(() => i18n.changeLanguage('ky'))
  expect(await screen.findByText('05.01.2099 чейин')).toBeTruthy()
})

// ── Заявки на приглашение ────────────────────────────────────────────────────

const request = (id: number, more: Record<string, unknown> = {}) => ({
  id,
  sex: 'FEMALE',
  name: 'Айгуль',
  phone: '+996700123456',
  invited: false,
  createdAt: '2026-12-20T10:00:00Z',
  handledAt: null,
  code: null,
  codeExpiresAt: null,
  registered: false,
  ...more,
})

test('заявки на приглашение: новые сосчитаны в меню и на первой странице, заявка с выданным кодом — не в счёт', async () => {
  server['/api/admin/v1/invite-requests'] = [
    request(1),
    request(2, { name: 'Бегимай' }),
    request(3, { invited: true, code: 'ABCD-2345', codeExpiresAt: '2099-01-05T10:00:00Z' }),
  ]
  open('/admin')

  const menu = await screen.findByRole('navigation', { name: 'Разделы панели' })
  const badge = await within(menu).findByLabelText('дел: 2')
  expect(badge.closest('a')?.getAttribute('href')).toBe('/admin/invites')

  const tile = within(screen.getByRole('region', { name: 'Дела' })).getByRole('link', { name: /Заявки на приглашение/ })
  expect(tile.getAttribute('href')).toBe('/admin/invites')
  expect(tile.textContent).toContain('2')
})

test('заявка: менеджер видит имя и телефон, выдаёт код — и получает готовое сообщение со ссылкой', async () => {
  server['/api/admin/v1/auth/me'] = manager
  server['/api/admin/v1/invites'] = []
  server['/api/admin/v1/invite-requests'] = [request(1, { registered: true })]
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    if (url === '/api/admin/v1/invite-requests/1/invite' && options?.method === 'POST') {
      // Сервер создал код и привязал его к заявке: теперь он есть в обоих списках
      server['/api/admin/v1/invite-requests'] = [request(1, { invited: true, code: 'ABCD-2345', codeExpiresAt: '2099-01-05T10:00:00Z' })]
      server['/api/admin/v1/invites'] = [{ code: 'ABCD-2345', expiresAt: '2099-01-05T10:00:00Z', used: false }]
      return respond(201, { code: 'ABCD-2345', createdAt: '2026-12-24T10:00:00Z', expiresAt: '2099-01-05T10:00:00Z', used: false })
    }
    if (options?.method === 'POST') return respond(200, {})
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
  open('/admin/invites')

  const row = (await screen.findByText('Айгуль')).closest('li') as HTMLElement
  // Телефон — ссылкой: на телефоне менеджера нажатие сразу набирает номер
  expect(within(row).getByRole('link', { name: '+996 700 123 456' }).getAttribute('href')).toBe('tel:+996700123456')
  expect(within(row).getByText('оставлена 20.12.2026')).toBeTruthy()
  expect(within(row).getByText('у этого номера уже есть аккаунт')).toBeTruthy()
  // Обычному менеджеру пол не подписываем: все его заявки — одного пола
  expect(within(row).queryByText(/Женщина/)).toBeNull()

  fireEvent.click(within(row).getByRole('button', { name: 'Выдать код' }))

  expect(await screen.findByText('Код выдан — ждём регистрации')).toBeTruthy()
  expect(posts('/api/admin/v1/invite-requests/1/invite')).toHaveLength(1)
  const text = `Здравствуйте, Айгуль! Ваш код приглашения ${BRAND}: ABCD-2345. Он действует до 05.01.2099. Зарегистрироваться: ${window.location.origin}/register#invite=ABCD-2345`
  expect(screen.getByText(text)).toBeTruthy()
  expect(screen.getByRole('button', { name: 'Скопировать сообщение для Айгуль' })).toBeTruthy()
  // Новых заявок не осталось, и из меню число ушло
  expect(screen.getByText('Новых заявок нет.')).toBeTruthy()
  await waitFor(() => expect(within(screen.getByRole('navigation', { name: 'Разделы панели' })).queryByLabelText(/^дел:/)).toBeNull())
  // Этот код обещан человеку: среди свободных его нет, иначе его отдали бы кому-то ещё
  expect(screen.getByText('Свободных кодов нет. Создайте новый.')).toBeTruthy()
})

test('заявка: отклонение — только после подтверждения; главный менеджер видит, чья заявка', async () => {
  server['/api/admin/v1/invites'] = []
  server['/api/admin/v1/invite-requests'] = [request(4, { sex: 'MALE', name: 'Азамат' })]
  open('/admin/invites')

  const row = (await screen.findByText('Азамат')).closest('li') as HTMLElement
  expect(within(row).getByText(/Мужчина/)).toBeTruthy()

  fireEvent.click(within(row).getByRole('button', { name: 'Отклонить' }))
  const dialog = await screen.findByRole('dialog', { name: 'Отклонить заявку?' })
  expect(within(dialog).getByText('Имя и телефон из заявки сотрутся сразу. Вернуть их будет нельзя.')).toBeTruthy()
  fireEvent.click(within(dialog).getByRole('button', { name: 'Отмена' }))
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
  expect(posts('/api/admin/v1/invite-requests/4/decline')).toHaveLength(0)

  fireEvent.click(within(row).getByRole('button', { name: 'Отклонить' }))
  fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Отклонить' }))
  await waitFor(() => expect(posts('/api/admin/v1/invite-requests/4/decline')).toHaveLength(1))
})

test('заявку уже обработал другой менеджер: об этом сказано, а список перечитан', async () => {
  server['/api/admin/v1/invites'] = []
  server['/api/admin/v1/invite-requests'] = [request(1)]
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    if (url === '/api/admin/v1/invite-requests/1/invite' && options?.method === 'POST') {
      server['/api/admin/v1/invite-requests'] = []
      return respond(409, { code: 'invite_request.gone' })
    }
    if (options?.method === 'POST') return respond(200, {})
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
  open('/admin/invites')

  fireEvent.click(await screen.findByRole('button', { name: 'Выдать код' }))

  expect((await screen.findByRole('alert')).textContent).toBe('Эту заявку уже обработали. Обновите список.')
  await waitFor(() => expect(screen.queryByText('Айгуль')).toBeNull())
  expect(screen.getByText('Новых заявок нет.')).toBeTruthy()
})

// ── Команда ─────────────────────────────────────────────────────────────────

test('команда: в списке видна почта менеджера, новый менеджер создаётся по почте', async () => {
  server['/api/admin/v1/managers'] = [
    { id: 1, role: 'CHIEF_MANAGER', managesSex: null, email: 'chief@example.kg', active: true },
    // Аккаунт, созданный до входа по почте: почты у него нет
    { id: 2, role: 'MANAGER', managesSex: 'FEMALE', email: null, active: false },
  ]
  open('/admin/team')

  const row = (await screen.findByText('chief@example.kg')).closest('li') as HTMLElement
  expect(within(row).getByText(/Главный менеджер/)).toBeTruthy()
  expect(screen.getByText('отключён')).toBeTruthy()

  fireEvent.change(screen.getByLabelText(/^Почта/), { target: { value: 'aigul@example.kg' } })
  fireEvent.change(screen.getByLabelText('Пароль'), { target: { value: 'first-password-1' } })
  fireEvent.click(screen.getByRole('button', { name: 'Добавить' }))

  await waitFor(() =>
    expect(posts('/api/admin/v1/managers')).toEqual([{ email: 'aigul@example.kg', password: 'first-password-1', managesSex: 'FEMALE' }]),
  )
  // После добавления форма пуста, а список запрошен заново
  await waitFor(() => expect((screen.getByLabelText(/^Почта/) as HTMLInputElement).value).toBe(''))
  expect(gets('/api/admin/v1/managers')).toHaveLength(2)
})
