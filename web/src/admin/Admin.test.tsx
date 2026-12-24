import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import App from '../App'
import i18n from '../i18n'

// Панель менеджера без сервера: fetch подменён. Таблица ниже — что «отвечает сервер» на чтение.
const fetchMock = vi.fn()

function respond(status: number, body?: unknown) {
  return Promise.resolve(new Response(body === undefined ? null : JSON.stringify(body), { status }))
}

const chief = { id: 1, role: 'CHIEF_MANAGER', managesSex: null, totpSetupRequired: false }
const manager = { id: 2, role: 'MANAGER', managesSex: 'FEMALE', totpSetupRequired: false }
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

test('вход менеджера: телефон, пароль и код уходят на сервер, после входа открывается панель', async () => {
  server['/api/admin/v1/auth/me'] = { id: null, role: null, managesSex: null, totpSetupRequired: false }
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    if (url === '/api/admin/v1/auth/login') return respond(200, chief)
    if (options?.method === 'POST') return respond(200, {})
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
  open('/admin')

  fireEvent.change(await screen.findByLabelText('Телефон'), { target: { value: '0700000001' } })
  fireEvent.change(screen.getByLabelText('Пароль'), { target: { value: 'manager-password' } })
  fireEvent.change(screen.getByLabelText(/^Код из приложения/), { target: { value: '123456' } })
  fireEvent.click(screen.getByRole('button', { name: 'Войти' }))

  expect(await screen.findByRole('heading', { level: 1, name: 'Сегодня' })).toBeTruthy()
  expect(posts('/api/admin/v1/auth/login')).toEqual([{ phone: '0700000001', password: 'manager-password', code: '123456' }])
  expect(screen.getByRole('link', { name: 'Команда' })).toBeTruthy()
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
  expect(work.getByRole('link', { name: /Звонки по парам/ }).textContent).toContain('все в срок')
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
  server['/api/admin/v1/reviews/9'] = { id: 9, relativeStarted: true, hasHealthNote: false, fields: { name: 'Айжана', sex: 'FEMALE', birthDate: '2000-01-15' } }
  server['/api/admin/v1/profiles/9/photos'] = [{ id: 3, selfie: false, present: true }, { id: 4, selfie: true, present: true }]
  server['/api/admin/v1/profiles/9/test-check'] = { tooFast: true, sameAnswers: false, seconds: 40 }
  open('/admin/reviews/9')

  expect((await screen.findByRole('heading', { level: 1 })).textContent).toBe('Анкета №9')
  const age = new Date().getFullYear() - 2000 - (new Date() < new Date(new Date().getFullYear(), 0, 15) ? 1 : 0)
  expect(await screen.findByText(new RegExp(`^15\\.01\\.2000 · ${age} (год|года|лет)$`))).toBeTruthy()
  expect(screen.getByRole('img', { name: 'Селфи' }).getAttribute('src')).toBe('/api/admin/v1/photos/4')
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
const nobody = { id: null, role: null, managesSex: null, totpSetupRequired: false }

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
  expect(await screen.findByRole('heading', { level: 1, name: 'Сегодня' })).toBeTruthy()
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

  expect(await screen.findByRole('heading', { level: 1, name: 'Вход для менеджеров' })).toBeTruthy()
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

  fireEvent.change(await screen.findByLabelText('Телефон'), { target: { value: '0700000001' } })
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

  fireEvent.click(screen.getByRole('link', { name: 'На сайт' }))
  await waitFor(() => {
    const header = within(screen.getByRole('banner'))
    expect(header.getAllByRole('link', { name: 'Войти' }).length).toBeGreaterThan(0)
    expect(header.queryAllByRole('link', { name: 'Панель менеджера' })).toHaveLength(0)
  })
})
