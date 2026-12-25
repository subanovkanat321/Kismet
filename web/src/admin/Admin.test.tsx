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
    status: 'SUBMITTED',
    relativeStarted: true,
    hasHealthNote: false,
    phoneConfirmedAt: '2026-12-20T10:00:00Z',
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

/** Анкета на проверке, как её отдаёт сервер. called — когда менеджер подтвердил номер звонком. */
const pending = (called: string | null, status = 'SUBMITTED') => ({
  id: 9,
  status,
  relativeStarted: false,
  hasHealthNote: false,
  phoneConfirmedAt: called,
  fields: { name: 'Айжана', sex: 'FEMALE' },
})

test('проверка анкеты: без звонка не одобрить — номер открывается кнопкой, отметка ставится после вопроса, и тогда «Одобрить» работает', async () => {
  server['/api/admin/v1/reviews/9'] = pending(null)
  server['/api/admin/v1/profiles/9/photos'] = []
  server['/api/admin/v1/reviews/9/phone'] = { phone: '+996700123456' }
  open('/admin/reviews/9')

  const call = await screen.findByRole('region', { name: 'Звонок' })
  // Номера на экране нет, пока менеджер сам его не открыл: каждое открытие — запись в журнале
  expect(gets('/api/admin/v1/reviews/9/phone')).toEqual([])
  expect(within(call).queryByRole('link')).toBeNull()

  // «Одобрить» объясняет, чего не хватает, — без вопроса и без запроса
  press(screen.getByRole('button', { name: 'Одобрить' }))
  expect((await screen.findByRole('alert')).textContent).toBe('Сначала позвоните человеку и отметьте, что номер подтверждён.')
  expect(screen.queryByRole('dialog')).toBeNull()
  expect(posts('/api/admin/v1/reviews/9/approve')).toEqual([])

  press(within(call).getByRole('button', { name: 'Показать номер (запишется в журнал)' }))
  const number = await within(call).findByRole('link', { name: '+996 700 123 456' })
  expect(number.getAttribute('href')).toBe('tel:+996700123456')
  expect(gets('/api/admin/v1/reviews/9/phone')).toHaveLength(1)
  // Кнопки «Показать номер» уже нет: фокус — на номере, а не «нигде». Прежняя ошибка убрана
  await waitFor(() => expect(document.activeElement).toBe(number))
  expect(within(call).queryByRole('button', { name: /Показать номер/ })).toBeNull()
  expect(screen.queryByRole('alert')).toBeNull()

  press(within(call).getByRole('button', { name: 'Номер подтверждён' }))
  const dialog = await screen.findByRole('dialog')
  expect(within(dialog).getByRole('heading').textContent).toBe('Номер подтверждён?')
  expect(posts('/api/admin/v1/reviews/9/phone/confirm')).toEqual([])
  fireEvent.click(within(dialog).getByRole('button', { name: 'Да, подтверждён' }))
  // Вместе с отметкой уходит номер, по которому менеджер звонил
  await waitFor(() => expect(posts('/api/admin/v1/reviews/9/phone/confirm')).toEqual([{ phone: '+996700123456' }]))

  const done = await within(call).findByText(/^Номер подтверждён звонком \d\d\.\d\d\.\d{4}\.$/)
  await waitFor(() => expect(document.activeElement).toBe(done))
  // Номер больше не нужен и с экрана убран; анкету заново не запрашивали — это была бы лишняя запись в журнале
  expect(within(call).queryByRole('link')).toBeNull()
  expect(within(call).queryByRole('button')).toBeNull()
  expect(gets('/api/admin/v1/reviews/9')).toHaveLength(1)

  fireEvent.click(screen.getByRole('button', { name: 'Одобрить' }))
  fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Одобрить' }))
  await waitFor(() => expect(posts('/api/admin/v1/reviews/9/approve')).toHaveLength(1))
})

test('проверка анкеты: отказались в окне «Номер подтверждён?» — отметка не ставится, номер остаётся на экране', async () => {
  server['/api/admin/v1/reviews/9'] = pending(null)
  server['/api/admin/v1/profiles/9/photos'] = []
  server['/api/admin/v1/reviews/9/phone'] = { phone: '+996700123456' }
  open('/admin/reviews/9')
  const call = await screen.findByRole('region', { name: 'Звонок' })
  press(within(call).getByRole('button', { name: /Показать номер/ }))
  const confirmCall = await within(call).findByRole('button', { name: 'Номер подтверждён' })

  press(confirmCall)
  fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Отмена' }))

  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
  expect(posts('/api/admin/v1/reviews/9/phone/confirm')).toEqual([])
  expect(within(call).getByRole('link', { name: '+996 700 123 456' })).toBeTruthy()
  await waitFor(() => expect(document.activeElement).toBe(confirmCall))
})

test('проверка анкеты: номер уже подтверждён — видна дата звонка, номер не открывается, одобрение идёт сразу', async () => {
  server['/api/admin/v1/reviews/9'] = pending('2026-12-20T10:00:00Z')
  server['/api/admin/v1/profiles/9/photos'] = []
  open('/admin/reviews/9')

  const call = await screen.findByRole('region', { name: 'Звонок' })
  expect(within(call).getByText('Номер подтверждён звонком 20.12.2026.')).toBeTruthy()
  expect(within(call).queryByRole('button')).toBeNull()

  fireEvent.click(screen.getByRole('button', { name: 'Одобрить' }))
  expect(await screen.findByRole('dialog')).toBeTruthy()
  expect(screen.queryByRole('alert')).toBeNull()
})

test('проверка анкеты: анкета не на проверке и номер не подтверждён — блока «Звонок» нет', async () => {
  server['/api/admin/v1/reviews/9'] = pending(null, 'APPROVED')
  server['/api/admin/v1/profiles/9/photos'] = []
  open('/admin/reviews/9')

  expect(await screen.findByRole('heading', { name: 'Анкета' })).toBeTruthy()
  expect(screen.queryByRole('region', { name: 'Звонок' })).toBeNull()
  // Так открываются и анкеты, одобренные до появления звонка: «Одобрить» ведёт к вопросу, как раньше
  fireEvent.click(screen.getByRole('button', { name: 'Одобрить' }))
  expect(await screen.findByRole('dialog')).toBeTruthy()
})

test('проверка анкеты: не дозвонились — готовая причина подставляется в возврат, её можно отправить', async () => {
  server['/api/admin/v1/reviews/9'] = pending(null)
  server['/api/admin/v1/profiles/9/photos'] = []
  open('/admin/reviews/9')
  fireEvent.click(await screen.findByRole('button', { name: 'Вернуть' }))
  const reason = screen.getByLabelText(/Что нужно исправить/) as HTMLTextAreaElement
  expect(reason.value).toBe('')

  fireEvent.click(screen.getByRole('button', { name: 'Подставить: не дозвонились' }))

  const text = 'Мы не смогли дозвониться по вашему номеру. Проверьте номер в настройках, исправьте его, если в нём ошибка, и отправьте анкету ещё раз.'
  expect(reason.value).toBe(text)
  fireEvent.click(screen.getByRole('button', { name: 'Вернуть' }))
  await waitFor(() => expect(posts('/api/admin/v1/reviews/9/return')).toEqual([{ reason: text }]))
})

test('проверка анкеты: готовая причина «не дозвонились» не стирает написанное менеджером — встаёт следом и не повторяется', async () => {
  server['/api/admin/v1/reviews/9'] = pending(null)
  server['/api/admin/v1/profiles/9/photos'] = []
  open('/admin/reviews/9')
  fireEvent.click(await screen.findByRole('button', { name: 'Вернуть' }))
  const reason = screen.getByLabelText(/Что нужно исправить/) as HTMLTextAreaElement
  fireEvent.change(reason, { target: { value: 'Замените первое фото: лица не видно. ' } })
  const add = screen.getByRole('button', { name: 'Подставить: не дозвонились' })

  fireEvent.click(add)

  const ready = 'Мы не смогли дозвониться по вашему номеру. Проверьте номер в настройках, исправьте его, если в нём ошибка, и отправьте анкету ещё раз.'
  const both = `Замените первое фото: лица не видно.\n\n${ready}`
  expect(reason.value).toBe(both)
  // Второе нажатие ничего не добавляет
  fireEvent.click(add)
  expect(reason.value).toBe(both)
  fireEvent.click(screen.getByRole('button', { name: 'Вернуть' }))
  await waitFor(() => expect(posts('/api/admin/v1/reviews/9/return')).toEqual([{ reason: both }]))
})

test('проверка анкеты: готовая причина не помещается — текст менеджера не тронут и не обрезан, сказано почему', async () => {
  server['/api/admin/v1/reviews/9'] = pending(null)
  server['/api/admin/v1/profiles/9/photos'] = []
  open('/admin/reviews/9')
  fireEvent.click(await screen.findByRole('button', { name: 'Вернуть' }))
  const reason = screen.getByLabelText(/Что нужно исправить/) as HTMLTextAreaElement
  const add = screen.getByRole('button', { name: 'Подставить: не дозвонились' })
  const ready = 'Мы не смогли дозвониться по вашему номеру. Проверьте номер в настройках, исправьте его, если в нём ошибка, и отправьте анкету ещё раз.'
  // Сервер принимает причину до 500 знаков; между своим текстом и готовой причиной — пустая строка
  const room = 500 - ready.length - 2

  // На один знак больше, чем помещается
  const long = 'а'.repeat(room + 1)
  fireEvent.change(reason, { target: { value: long } })
  fireEvent.click(add)
  expect(reason.value).toBe(long)
  expect((await screen.findByRole('alert')).textContent).toBe(
    'Готовая причина не помещается: в причине не больше 500 знаков. Сократите свой текст.',
  )

  // Ровно помещается: причина встала целиком, ошибка убрана
  const fits = 'а'.repeat(room)
  fireEvent.change(reason, { target: { value: fits } })
  fireEvent.click(add)
  expect(reason.value).toBe(`${fits}\n\n${ready}`)
  expect(reason.value).toHaveLength(500)
  expect(screen.queryByRole('alert')).toBeNull()
})

test('проверка анкеты: ошибка прошлого действия не остаётся над формой возврата и после её закрытия', async () => {
  server['/api/admin/v1/reviews/9'] = pending(null)
  server['/api/admin/v1/profiles/9/photos'] = []
  open('/admin/reviews/9')

  // «Одобрить» без звонка — ошибка. К причине возврата она отношения не имеет
  press(await screen.findByRole('button', { name: 'Одобрить' }))
  expect((await screen.findByRole('alert')).textContent).toBe('Сначала позвоните человеку и отметьте, что номер подтверждён.')
  fireEvent.click(screen.getByRole('button', { name: 'Вернуть' }))
  expect(screen.getByLabelText(/Что нужно исправить/)).toBeTruthy()
  expect(screen.queryByRole('alert')).toBeNull()

  // И обратно: ошибка формы возврата не остаётся, когда форму закрыли
  fireEvent.change(screen.getByLabelText(/Что нужно исправить/), { target: { value: 'а'.repeat(480) } })
  fireEvent.click(screen.getByRole('button', { name: 'Подставить: не дозвонились' }))
  expect(await screen.findByRole('alert')).toBeTruthy()
  fireEvent.click(screen.getByRole('button', { name: 'Отмена' }))
  expect(screen.queryByLabelText(/Что нужно исправить/)).toBeNull()
  expect(screen.queryByRole('alert')).toBeNull()
})

test('проверка анкеты: номер подтверждён — готовой причины «не дозвонились» в возврате нет', async () => {
  server['/api/admin/v1/reviews/9'] = pending('2026-12-20T10:00:00Z')
  server['/api/admin/v1/profiles/9/photos'] = []
  open('/admin/reviews/9')

  fireEvent.click(await screen.findByRole('button', { name: 'Вернуть' }))

  expect(screen.getByLabelText(/Что нужно исправить/)).toBeTruthy()
  expect(screen.queryByRole('button', { name: 'Подставить: не дозвонились' })).toBeNull()
})

test('проверка анкеты: номер не открылся или отметка не поставилась — ошибка на экране, фокус снова на нажатой кнопке', async () => {
  server['/api/admin/v1/reviews/9'] = pending(null)
  server['/api/admin/v1/profiles/9/photos'] = []
  open('/admin/reviews/9')
  const call = await screen.findByRole('region', { name: 'Звонок' })
  const show = within(call).getByRole('button', { name: /Показать номер/ })

  // Адреса номера в таблице сервера нет — он отвечает «не найдено»
  press(show)
  expect((await screen.findByRole('alert')).textContent).toBe(failed)
  await waitFor(() => expect(document.activeElement).toBe(show))

  server['/api/admin/v1/reviews/9/phone'] = { phone: '+996700123456' }
  failing('/api/admin/v1/reviews/9/phone/confirm', 409, 'review.not_pending')
  press(show)
  const confirmCall = await within(call).findByRole('button', { name: 'Номер подтверждён' })
  press(confirmCall)
  fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Да, подтверждён' }))

  expect((await screen.findByRole('alert')).textContent).toBe('Эта анкета уже проверена.')
  // Отметки нет: номер и кнопка остались
  expect(within(call).getByRole('link', { name: '+996 700 123 456' })).toBeTruthy()
  await waitFor(() => expect(document.activeElement).toBe(confirmCall))
})

// Пока номер не подтверждён, человек может исправить его в настройках — и во время самого звонка
test('проверка анкеты: человек изменил номер во время звонка — отметки нет, старый номер убран, менеджер открывает новый', async () => {
  server['/api/admin/v1/reviews/9'] = pending(null)
  server['/api/admin/v1/profiles/9/photos'] = []
  server['/api/admin/v1/reviews/9/phone'] = { phone: '+996700123456' }
  open('/admin/reviews/9')
  const call = await screen.findByRole('region', { name: 'Звонок' })
  press(within(call).getByRole('button', { name: /Показать номер/ }))
  press(await within(call).findByRole('button', { name: 'Номер подтверждён' }))

  // Сервер: у человека уже другой номер, по прежнему отметку не ставим
  failing('/api/admin/v1/reviews/9/phone/confirm', 409, 'review.phone_changed')
  server['/api/admin/v1/reviews/9/phone'] = { phone: '+996555987654' }
  fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Да, подтверждён' }))

  expect((await screen.findByRole('alert')).textContent).toBe('Человек только что изменил номер. Откройте номер ещё раз и позвоните по новому.')
  expect(posts('/api/admin/v1/reviews/9/phone/confirm')).toEqual([{ phone: '+996700123456' }])
  // Прежний номер с экрана убран вместе с кнопкой «Номер подтверждён»; фокус — на «Показать номер»
  expect(within(call).queryByRole('link')).toBeNull()
  expect(within(call).queryByRole('button', { name: 'Номер подтверждён' })).toBeNull()
  const show = within(call).getByRole('button', { name: /Показать номер/ })
  await waitFor(() => expect(document.activeElement).toBe(show))
  // Отметки нет: «Одобрить» по-прежнему просит позвонить
  expect(within(call).queryByText(/Номер подтверждён звонком/)).toBeNull()

  // Менеджер открывает номер заново — это уже новый номер, и отметка уйдёт с ним
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    if (options?.method === 'POST') return respond(200, {})
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
  press(show)
  expect((await within(call).findByRole('link', { name: '+996 555 987 654' })).getAttribute('href')).toBe('tel:+996555987654')
  expect(screen.queryByRole('alert')).toBeNull()
  press(within(call).getByRole('button', { name: 'Номер подтверждён' }))
  fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Да, подтверждён' }))
  await waitFor(() => expect(posts('/api/admin/v1/reviews/9/phone/confirm')).toEqual([{ phone: '+996700123456' }, { phone: '+996555987654' }]))
  expect(await within(call).findByText(/^Номер подтверждён звонком/)).toBeTruthy()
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
  server['/api/admin/v1/reviews/9'] = { id: 9, status: 'SUBMITTED', relativeStarted: false, hasHealthNote: false, phoneConfirmedAt: '2026-12-20T10:00:00Z', fields: { name: 'Айжана', sex: 'FEMALE' } }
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
    review.answer(200, { id: 9, status: 'SUBMITTED', relativeStarted: false, hasHealthNote: false, phoneConfirmedAt: '2026-12-20T10:00:00Z', fields: { name: 'Айжана', sex: 'FEMALE' } }),
  )
  expect(await screen.findByText('Тест пройден очень быстро (40 с). Возможно, человек отвечал не читая.')).toBeTruthy()
})

// Заголовок берётся из адреса, а данные — из загрузки. Без перезагрузки менеджер одобрил бы
// анкету №10, глядя на данные анкеты №9
test('номер анкеты в адресе сменился на той же странице — на проверке открыта новая анкета, а не прежняя', async () => {
  const review = (id: number, name: string) => ({ id, status: 'SUBMITTED', relativeStarted: false, hasHealthNote: false, phoneConfirmedAt: '2026-12-20T10:00:00Z', fields: { name, sex: 'FEMALE' } })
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
  decideBy: null,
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

const person = { name: 'Айжана', phone: '+996700000001', relativeStarted: false, redFlags: [] }

/**
 * Открыть единственное дело в списке: сервер отдаёт имя и телефон человека своей стороны.
 * opened — каким сервер прислал само дело; по умолчанию таким же, как строка списка.
 */
async function openTask(task: ReturnType<typeof call>, opened: ReturnType<typeof call> = task) {
  server['/api/admin/v1/pairs'] = [task]
  server[`/api/admin/v1/pairs/${task.pairId}?side=FEMALE`] = { task: opened, ...person }
  open('/admin/pairs')
  const button = await screen.findByRole('button', { name: 'Открыть' })
  button.focus()
  fireEvent.click(button)
  return (await screen.findByText('Айжана')).closest('li') as HTMLElement
}

/** Сервер, который отказывает в действии, а список после этого отдаёт уже другим. */
function refuse(status: number, code: string, then: unknown[]) {
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    if (options?.method === 'POST') {
      server['/api/admin/v1/pairs'] = then
      return respond(status, { code })
    }
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
}

// Фокус на открывшемся деле встаёт в той же отрисовке, в которой оно появилось. Когда он вставал
// отложенно, менеджер успевал нажать следующую кнопку раньше — и фокус уходил с неё на дело.
// Наблюдатель срабатывает сразу за изменением страницы, раньше всего отложенного
test('дело открылось — фокус на нём в то же мгновение', async () => {
  server['/api/admin/v1/pairs'] = [call(4, 21)]
  server['/api/admin/v1/pairs/4?side=FEMALE'] = { task: call(4, 21), ...person }
  open('/admin/pairs')
  const button = await screen.findByRole('button', { name: 'Открыть' })
  const seen: (Element | null)[] = []
  const observer = new MutationObserver(() => {
    if (screen.queryByText('Айжана')) seen.push(document.activeElement)
  })
  observer.observe(document.body, { childList: true, subtree: true })

  button.focus()
  fireEvent.click(button)
  await waitFor(() => expect(seen.length).toBeGreaterThan(0))
  observer.disconnect()

  expect(seen[0]).toBe(screen.getByRole('group', { name: 'Позвонить: Пара №4 · анкета №21 (девушка)' }))
})

// Знакомятся люди сами. Менеджер звонит только тому, кто его позвал, и согласия на телефон не записывает
test('просьба о помощи: менеджер звонит человеку и записывает итог с заметкой', async () => {
  const row = await openTask(call(4, 21, { attempts: 2 }))

  expect(screen.getByRole('heading', { level: 1 }).textContent).toBe('Помощь парам')
  expect(within(row).getByText('Позвонить: Пара №4 · анкета №21 (девушка)')).toBeTruthy()
  expect(within(row).getByText('не дозвонились: 2')).toBeTruthy()
  // Кнопки «Открыть» больше нет — фокус в открывшемся деле, и оно названо
  const opened = within(row).getByRole('group', { name: 'Позвонить: Пара №4 · анкета №21 (девушка)' })
  await waitFor(() => expect(document.activeElement).toBe(opened))
  expect(within(row).getByRole('link', { name: '+996 700 000 001' }).getAttribute('href')).toBe('tel:+996700000001')
  expect(within(row).getByText(/Человек сам попросил позвонить\. Спросите, чем помочь\. Обмениваться ли телефонами, он решает сам/)).toBeTruthy()
  // Итогов три, и среди них нет «согласен» и «не согласен»: это решает сам человек кнопкой на сайте
  const outcomes = within(within(row).getByRole('group', { name: 'Итог звонка' })).getAllByRole('button')
  expect(outcomes.map((button) => button.textContent)).toEqual(['Поговорили', 'Не ответил(а)', 'Давление или страх'])
  expect(within(row).queryByLabelText(/Телефон родственника/)).toBeNull()
  // Срок пары обычному звонку не нужен: его показывают только в сообщении о давлении
  expect(row.textContent).not.toContain('Срок пары')

  fireEvent.change(within(row).getByLabelText('Заметка'), { target: { value: 'обсудили встречу' } })
  // После итога дела в списке нет
  server['/api/admin/v1/pairs'] = []
  const counted = gets('/api/admin/v1/reviews').length
  const done = within(row).getByRole('button', { name: 'Поговорили' })
  done.focus()
  fireEvent.click(done)
  fireEvent.click(done)

  await waitFor(() => expect(posts('/api/admin/v1/pairs/4/help')).toEqual([{ side: 'FEMALE', outcome: 'DONE', note: 'обсудили встречу' }]))
  expect(await screen.findByText('Никто не просил о помощи.')).toBeTruthy()
  // Дел стало меньше — числа в меню спрошены заново
  await waitFor(() => expect(gets('/api/admin/v1/reviews')).toHaveLength(counted + 1))
  // Нажатая кнопка исчезла вместе с делом: фокус — на списке, а не «нигде»
  await waitFor(() => expect(document.activeElement?.id).toBe('pair-tasks'))
})

test('не дозвонились: дело остаётся в списке, фокус возвращается на его кнопку «Открыть»', async () => {
  const row = await openTask(call(4, 21))
  server['/api/admin/v1/pairs'] = [call(4, 21, { attempts: 1 })]

  fireEvent.click(within(row).getByRole('button', { name: 'Не ответил(а)' }))

  expect(await screen.findByText('не дозвонились: 1')).toBeTruthy()
  await waitFor(() => expect(document.activeElement).toBe(screen.getByRole('button', { name: 'Открыть' })))
  expect(posts('/api/admin/v1/pairs/4/help')).toEqual([{ side: 'FEMALE', outcome: 'NO_ANSWER', note: '' }])
})

test('дело закрыли кнопкой «Закрыть»: фокус возвращается на «Открыть»; обычный менеджер пол в названии не видит', async () => {
  server['/api/admin/v1/auth/me'] = manager
  const row = await openTask(call(4, 21))
  expect(within(row).getByText('Позвонить: Пара №4 · анкета №21')).toBeTruthy()

  fireEvent.click(within(row).getByRole('button', { name: 'Закрыть' }))

  expect(screen.queryByText('Айжана')).toBeNull()
  expect(document.activeElement).toBe(screen.getByRole('button', { name: 'Открыть' }))
})

test('просьба о помощи после обмена телефонами: «давление» менеджер уже не записывает, и сценарий об этом не говорит', async () => {
  const row = await openTask(call(4, 21, { stage: 'INTRODUCED' }))

  const outcomes = within(within(row).getByRole('group', { name: 'Итог звонка' })).getAllByRole('button')
  expect(outcomes.map((button) => button.textContent)).toEqual(['Поговорили', 'Не ответил(а)'])
  // Сценарий не называет кнопку, которой нет, и подсказывает, что человеку делать, если на него давят
  expect(row.textContent).not.toContain('выберите «Давление или страх»')
  expect(within(row).getByText(/Телефоны в этой паре уже открыты.*пару можно остановить кнопкой «Остановить»/)).toBeTruthy()
})

// Строка списка могла устареть: менеджер записал «давление», и просьба стала сообщением о давлении
test('дело рисуется по ответу сервера на открытие, а не по строке списка', async () => {
  const row = await openTask(call(4, 21), call(4, 21, { stage: 'ESCALATED', task: 'ESCALATED', decideBy: '2099-01-05T10:00:00Z' }))

  // Не сценарий обычного звонка с итогами, а решение главного менеджера и предупреждение
  expect(within(row).getByText(/Второй человек о сообщении не знает — не говорите ему/)).toBeTruthy()
  expect(within(row).queryByRole('group', { name: 'Итог звонка' })).toBeNull()
  expect(within(row).getByRole('group', { name: 'Решение главного менеджера' })).toBeTruthy()
  // И строка списка теперь называет дело так же
  expect(within(row).getByText('Сообщение о давлении: Пара №4 · анкета №21 (девушка)')).toBeTruthy()
  expect(within(row).queryByText(/^Позвонить:/)).toBeNull()
})

test('сообщение о давлении: главный менеджер звонит человеку и решает — вернуть пару или закрыть', async () => {
  const row = await openTask(call(4, 21, { stage: 'ESCALATED', task: 'ESCALATED', decideBy: '2099-01-05T10:00:00Z' }))

  expect(within(row).getByText('Сообщение о давлении: Пара №4 · анкета №21 (девушка)')).toBeTruthy()
  expect(within(row).getByText(/согласие человек даёт заново.*Второй человек о сообщении не знает — не говорите ему/)).toBeTruthy()
  // Срок у пары прежний: возврат его не продлевает, и главный менеджер это видит
  expect(within(row).getByText(/^Срок пары — до 5 января, \d\d:00: потом она закроется сама\. Ни звонок, ни возврат пары срок не меняют\.$/)).toBeTruthy()
  expect(row.textContent).not.toContain('сообщили оба')
  expect(row.textContent).not.toContain('пара закрыта')
  // Итог звонка здесь не записывают: дело закрывает решение
  expect(within(row).queryByRole('group', { name: 'Итог звонка' })).toBeNull()
  const decision = within(within(row).getByRole('group', { name: 'Решение главного менеджера' }))
  expect(decision.getAllByRole('button').map((button) => button.textContent)).toEqual(['Вернуть пару', 'Закрыть пару'])

  fireEvent.click(decision.getByRole('button', { name: 'Вернуть пару' }))

  // Решение — по делу одного человека: второе сообщение в той же паре оно не трогает
  await waitFor(() => expect(posts('/api/admin/v1/pairs/4/resolve')).toEqual([{ side: 'FEMALE', resume: true }]))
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

  await waitFor(() => expect(posts('/api/admin/v1/pairs/4/resolve')).toEqual([{ side: 'FEMALE', resume: false }]))
})

test('о давлении сообщили оба: это два дела, и главному менеджеру об этом сказано', async () => {
  const hers = call(4, 21, { stage: 'ESCALATED', task: 'ESCALATED' })
  const his = call(4, 30, { stage: 'ESCALATED', task: 'ESCALATED', side: 'MALE', otherProfileNumber: 21 })
  server['/api/admin/v1/pairs'] = [his, hers]
  server['/api/admin/v1/pairs/4?side=FEMALE'] = { task: hers, ...person }
  open('/admin/pairs')

  expect(await screen.findByText('Сообщение о давлении: Пара №4 · анкета №30 (парень)')).toBeTruthy()
  fireEvent.click(screen.getAllByRole('button', { name: 'Открыть' })[1])
  const row = (await screen.findByText('Айжана')).closest('li') as HTMLElement

  expect(within(row).getByText('О давлении сообщили оба человека — это два отдельных дела. Пара вернётся к решению, только когда вы вернёте её в обоих делах.')).toBeTruthy()
  fireEvent.click(within(row).getByRole('button', { name: 'Вернуть пару' }))
  await waitFor(() => expect(posts('/api/admin/v1/pairs/4/resolve')).toEqual([{ side: 'FEMALE', resume: true }]))
})

test.each([
  ['сообщение о давлении есть и в другой паре', call(9, 40, { stage: 'ESCALATED', task: 'ESCALATED', side: 'MALE' })],
  ['второй человек в этой паре просто позвал менеджера', call(4, 30, { side: 'MALE', otherProfileNumber: 21 })],
])('«сообщили оба» не пишется, если %s', async (_name, other) => {
  const hers = call(4, 21, { stage: 'ESCALATED', task: 'ESCALATED' })
  server['/api/admin/v1/pairs'] = [hers, other]
  server['/api/admin/v1/pairs/4?side=FEMALE'] = { task: hers, ...person }
  open('/admin/pairs')

  fireEvent.click((await screen.findAllByRole('button', { name: 'Открыть' }))[0])
  const row = (await screen.findByText('Айжана')).closest('li') as HTMLElement

  expect(within(row).getByRole('button', { name: 'Вернуть пару' })).toBeTruthy()
  expect(row.textContent).not.toContain('сообщили оба')
})

test('пара закрыта, а о давлении сообщали оба: возвращать нечего, и подсказки о возврате нет', async () => {
  const hers = call(4, 21, { stage: 'CLOSED', task: 'ESCALATED' })
  const his = call(4, 30, { stage: 'CLOSED', task: 'ESCALATED', side: 'MALE', otherProfileNumber: 21 })
  server['/api/admin/v1/pairs'] = [hers, his]
  server['/api/admin/v1/pairs/4?side=FEMALE'] = { task: hers, ...person }
  open('/admin/pairs')

  fireEvent.click((await screen.findAllByRole('button', { name: 'Открыть' }))[0])
  const row = (await screen.findByText('Айжана')).closest('li') as HTMLElement

  expect(within(row).getByRole('button', { name: 'Разговор состоялся' })).toBeTruthy()
  expect(row.textContent).not.toContain('сообщили оба')
})

test('пара закрылась раньше звонка: дело о давлении остаётся, и закрывает его «Разговор состоялся»', async () => {
  const row = await openTask(call(4, 21, { stage: 'CLOSED', task: 'ESCALATED' }))

  expect(within(row).getByText('пара закрыта')).toBeTruthy()
  expect(within(row).getByText(/Пара уже закрыта, но человек ждёт звонка: позвоните ему/)).toBeTruthy()
  expect(row.textContent).not.toContain('Срок пары')
  // Возвращать или закрывать уже нечего
  const decision = within(within(row).getByRole('group', { name: 'Решение главного менеджера' }))
  expect(decision.getAllByRole('button').map((button) => button.textContent)).toEqual(['Разговор состоялся'])

  fireEvent.click(decision.getByRole('button', { name: 'Разговор состоялся' }))

  // Без вопроса «вы уверены?»: пара уже закрыта, это действие ничего не закрывает
  await waitFor(() => expect(posts('/api/admin/v1/pairs/4/resolve')).toEqual([{ side: 'FEMALE', resume: false }]))
  expect(screen.queryByRole('dialog')).toBeNull()
})

test('дело уже закрыл другой менеджер: после отказа список перечитан, и сказано, что случилось', async () => {
  server['/api/admin/v1/pairs'] = [call(4, 21), call(5, 22)]
  fetchMock.mockImplementation((url: string) => {
    if (url === '/api/admin/v1/pairs/4?side=FEMALE') {
      server['/api/admin/v1/pairs'] = [call(5, 22)]
      return respond(409, { code: 'pair.nothing_to_do' })
    }
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
  open('/admin/pairs')

  const buttons = await screen.findAllByRole('button', { name: 'Открыть' })
  const counted = gets('/api/admin/v1/reviews').length
  fireEvent.click(buttons[0])

  expect((await screen.findByRole('alert')).textContent).toBe('Дело изменилось, пока страница была открыта. Список обновлён.')
  expect(screen.queryByText(/Пара №4/)).toBeNull()
  expect(screen.getByText('Позвонить: Пара №5 · анкета №22 (девушка)')).toBeTruthy()
  // Нажатая кнопка исчезла вместе со строкой: фокус — на списке, где и стоит сообщение
  await waitFor(() => expect(document.activeElement?.id).toBe('pair-tasks'))
  // Дел стало меньше — числа в меню спрошены заново
  await waitFor(() => expect(gets('/api/admin/v1/reviews')).toHaveLength(counted + 1))
})

test('другое дело закрыли, пока открыто наше: наше остаётся открытым, с заметкой', async () => {
  server['/api/admin/v1/pairs'] = [call(4, 21), call(5, 22)]
  server['/api/admin/v1/pairs/4?side=FEMALE'] = { task: call(4, 21), ...person }
  fetchMock.mockImplementation((url: string) => {
    if (url === '/api/admin/v1/pairs/5?side=FEMALE') {
      server['/api/admin/v1/pairs'] = [call(4, 21)]
      return respond(409, { code: 'pair.nothing_to_do' })
    }
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
  open('/admin/pairs')
  fireEvent.click((await screen.findAllByRole('button', { name: 'Открыть' }))[0])
  fireEvent.change(await screen.findByLabelText('Заметка'), { target: { value: 'перезвонить вечером' } })

  fireEvent.click(screen.getByRole('button', { name: 'Открыть' }))

  expect((await screen.findByRole('alert')).textContent).toBe('Дело изменилось, пока страница была открыта. Список обновлён.')
  expect(screen.queryByText(/Пара №5/)).toBeNull()
  expect(screen.getByText('Айжана')).toBeTruthy()
  expect((screen.getByLabelText('Заметка') as HTMLInputElement).value).toBe('перезвонить вечером')
})

test('открыли другое дело: заметка от прежнего в него не переходит', async () => {
  server['/api/admin/v1/pairs'] = [call(4, 21), call(5, 22)]
  server['/api/admin/v1/pairs/4?side=FEMALE'] = { task: call(4, 21), ...person }
  server['/api/admin/v1/pairs/5?side=FEMALE'] = { task: call(5, 22), ...person, name: 'Бегимай' }
  open('/admin/pairs')
  fireEvent.click((await screen.findAllByRole('button', { name: 'Открыть' }))[0])
  fireEvent.change(await screen.findByLabelText('Заметка'), { target: { value: 'о первой' } })

  fireEvent.click(screen.getByRole('button', { name: 'Открыть' }))

  expect(await screen.findByText('Бегимай')).toBeTruthy()
  expect((screen.getByLabelText('Заметка') as HTMLInputElement).value).toBe('')
})

test('итог не принят, потому что дело изменилось: оно показано таким, какое есть сейчас, заметка на месте', async () => {
  const row = await openTask(call(4, 21))
  // Пока менеджер говорил по телефону, телефоны в паре открылись: «давление» записать уже нельзя
  refuse(409, 'pair.not_deciding', [call(4, 21, { stage: 'INTRODUCED' })])
  fireEvent.change(within(row).getByLabelText('Заметка'), { target: { value: 'боится' } })
  const pressure = within(row).getByRole('button', { name: 'Давление или страх' })
  pressure.focus()

  fireEvent.click(pressure)

  expect((await within(row).findByRole('alert')).textContent).toBe('Дело изменилось, пока страница была открыта. Список обновлён.')
  // Человек тот же, и дело открыто: имя и заметка на месте, а кнопки «Давление или страх» уже нет
  expect(within(row).getByText('Айжана')).toBeTruthy()
  expect((within(row).getByLabelText('Заметка') as HTMLInputElement).value).toBe('боится')
  expect(within(row).queryByRole('button', { name: 'Давление или страх' })).toBeNull()
  expect(within(row).getByRole('button', { name: 'Поговорили' })).toBeTruthy()
  // Нажатой кнопки больше нет: фокус — на самом деле, а не «нигде»
  await waitFor(() =>
    expect(document.activeElement).toBe(within(row).getByRole('group', { name: 'Позвонить: Пара №4 · анкета №21 (девушка)' })),
  )
  // Телефон второй раз не открывали: в журнале одна запись
  expect(gets('/api/admin/v1/pairs/4?side=FEMALE')).toHaveLength(1)
})

// Стадия пары меняется и внутри одного дела: двое обменялись телефонами, пока менеджер говорил с одним из них
test('итог не ушёл из-за сбоя, а пара за это время изменилась: дело остаётся открытым, заметка на месте', async () => {
  const row = await openTask(call(4, 21))
  refuse(500, 'internal', [call(4, 21, { stage: 'INTRODUCED' })])
  fireEvent.change(within(row).getByLabelText('Заметка'), { target: { value: 'перезвонить вечером' } })

  fireEvent.click(within(row).getByRole('button', { name: 'Поговорили' }))

  expect((await within(row).findByRole('alert')).textContent).toBe('Что-то пошло не так. Попробуйте ещё раз.')
  expect(within(row).getByText('Айжана')).toBeTruthy()
  expect((within(row).getByLabelText('Заметка') as HTMLInputElement).value).toBe('перезвонить вечером')
  // Итог можно отправить ещё раз, не открывая дело заново
  expect(within(row).getByRole('button', { name: 'Поговорили' })).toBeTruthy()
  expect(gets('/api/admin/v1/pairs/4?side=FEMALE')).toHaveLength(1)
})

// После первого отказа дело на экране уже другое. Второй отказ — сбой связи, и сравнивать надо с тем,
// что на экране, а не с делом, каким оно было при открытии: иначе фокус ушёл бы с нажатой кнопки
test('дело изменилось, а следующий итог не ушёл из-за сбоя: фокус остаётся на нажатой кнопке', async () => {
  const row = await openTask(call(4, 21))
  refuse(409, 'pair.not_deciding', [call(4, 21, { stage: 'INTRODUCED' })])
  press(within(row).getByRole('button', { name: 'Давление или страх' }))
  const block = within(row).getByRole('group', { name: 'Позвонить: Пара №4 · анкета №21 (девушка)' })
  await waitFor(() => expect(document.activeElement).toBe(block))
  expect(within(row).getByRole('alert').textContent).toBe('Дело изменилось, пока страница была открыта. Список обновлён.')

  refuse(500, 'internal', [call(4, 21, { stage: 'INTRODUCED' })])
  const talked = within(row).getByRole('button', { name: 'Поговорили' })
  press(talked)

  await waitFor(() => expect(within(row).getByRole('alert').textContent).toBe(failed))
  await waitFor(() => expect(document.activeElement).toBe(talked))
  expect(posts('/api/admin/v1/pairs/4/help')).toHaveLength(2)
})

test('итог не принят, а список перечитать не удалось: о том, что он обновлён, не сказано', async () => {
  const row = await openTask(call(4, 21))
  fetchMock.mockImplementation((_url: string, options?: RequestInit) =>
    options?.method === 'POST' ? respond(409, { code: 'pair.not_deciding' }) : respond(500, { code: 'internal' }),
  )
  const pressure = within(row).getByRole('button', { name: 'Давление или страх' })
  pressure.focus()

  fireEvent.click(pressure)

  expect((await within(row).findByRole('alert')).textContent).toBe(
    'Дело изменилось, пока страница была открыта, а обновить список не удалось. Проверьте связь и откройте страницу заново.',
  )
  // Дело на экране прежнее — другого у страницы нет; кнопка на месте, и фокус на ней
  expect(within(row).getByText('Айжана')).toBeTruthy()
  await waitFor(() => expect((pressure as HTMLButtonElement).disabled).toBe(false))
  expect(document.activeElement).toBe(pressure)
})

test('итог не принят, а дела уже нет: фокус — на списке', async () => {
  const row = await openTask(call(4, 21))
  refuse(409, 'pair.nothing_to_do', [])
  const done = within(row).getByRole('button', { name: 'Поговорили' })
  done.focus()

  fireEvent.click(done)

  expect((await screen.findByRole('alert')).textContent).toBe('Дело изменилось, пока страница была открыта. Список обновлён.')
  expect(screen.getByText('Никто не просил о помощи.')).toBeTruthy()
  await waitFor(() => expect(document.activeElement?.id).toBe('pair-tasks'))
})

test('открытое дело исчезло из списка, а потом у того же человека появилось новое: само оно не открыто', async () => {
  const [mine, second, third] = [call(4, 21), call(5, 22), call(6, 23)]
  let list = [mine, second, third]
  fetchMock.mockImplementation((url: string) => {
    if (url === '/api/admin/v1/pairs') return respond(200, list)
    if (url === '/api/admin/v1/pairs/4?side=FEMALE') return respond(200, { task: mine, ...person })
    if (url === '/api/admin/v1/pairs/5?side=FEMALE') {
      // Второе дело закрыли — и наше открытое заодно: его закрыл другой менеджер
      list = [third]
      return respond(409, { code: 'pair.nothing_to_do' })
    }
    if (url === '/api/admin/v1/pairs/6?side=FEMALE') {
      // Тем временем тот же человек позвал менеджера снова: дело с тем же номером пары
      list = [mine]
      return respond(409, { code: 'pair.nothing_to_do' })
    }
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
  open('/admin/pairs')
  fireEvent.click((await screen.findAllByRole('button', { name: 'Открыть' }))[0])
  await screen.findByText('Айжана')

  fireEvent.click(screen.getAllByRole('button', { name: 'Открыть' })[0])
  await waitFor(() => expect(screen.queryByText(/Пара №4/)).toBeNull())
  fireEvent.click(screen.getByRole('button', { name: 'Открыть' }))

  // Новое дело стоит в списке закрытым: имя и телефон — только после «Открыть», с записью в журнал
  expect(await screen.findByText('Позвонить: Пара №4 · анкета №21 (девушка)')).toBeTruthy()
  expect(screen.queryByText('Айжана')).toBeNull()
  expect(screen.getByRole('button', { name: 'Открыть' })).toBeTruthy()
  expect(gets('/api/admin/v1/pairs/4?side=FEMALE')).toHaveLength(1)
})

test('итог не ушёл из-за сбоя: дело остаётся открытым, заметка на месте, ошибка — в самом деле', async () => {
  const scrolled: Element[] = []
  Element.prototype.scrollIntoView = function (this: Element) {
    scrolled.push(this)
  }
  const row = await openTask(call(4, 21))
  refuse(500, 'internal', [call(4, 21)])
  fireEvent.change(within(row).getByLabelText('Заметка'), { target: { value: 'перезвонить вечером' } })

  fireEvent.click(within(row).getByRole('button', { name: 'Поговорили' }))

  const alert = await within(row).findByRole('alert')
  expect(alert.textContent).toBe('Что-то пошло не так. Попробуйте ещё раз.')
  expect(within(row).getByText('Айжана')).toBeTruthy()
  expect((within(row).getByLabelText('Заметка') as HTMLInputElement).value).toBe('перезвонить вечером')
  // Ошибку показывают на экране: в длинном списке она могла оказаться за его краем
  await waitFor(() => expect(scrolled.at(-1)?.contains(alert)).toBe(true))
  Reflect.deleteProperty(Element.prototype, 'scrollIntoView')
})

test('итог не ушёл, и список не перечитался: дело остаётся открытым, заметка на месте', async () => {
  const row = await openTask(call(4, 21))
  // Связи нет совсем: не прошёл ни итог, ни запрос списка. Изменилось ли дело — неизвестно
  fetchMock.mockImplementation(() => respond(500, { code: 'internal' }))
  fireEvent.change(within(row).getByLabelText('Заметка'), { target: { value: 'перезвонить вечером' } })
  const done = within(row).getByRole('button', { name: 'Поговорили' })
  done.focus()

  fireEvent.click(done)

  expect((await within(row).findByRole('alert')).textContent).toBe('Что-то пошло не так. Попробуйте ещё раз.')
  expect(within(row).getByText('Айжана')).toBeTruthy()
  expect((within(row).getByLabelText('Заметка') as HTMLInputElement).value).toBe('перезвонить вечером')
  // Кнопка на месте, и фокус с неё никуда не ушёл: итог можно отправить ещё раз
  await waitFor(() => expect((done as HTMLButtonElement).disabled).toBe(false))
  expect(document.activeElement).toBe(done)
})

// Открытое дело рисуется по строке списка: список перечитан — дело на экране уже другое
test.each([
  {
    name: 'человек сообщил о давлении',
    before: call(4, 21),
    after: call(4, 21, { stage: 'ESCALATED', task: 'ESCALATED', decideBy: '2099-01-05T10:00:00Z' }),
    title: 'Сообщение о давлении: Пара №4 · анкета №21 (девушка)',
    script: /^Человек сообщил, что на него давят или ему страшно\. Позвоните ему и решите/,
    buttons: ['Вернуть пару', 'Закрыть пару'],
    deadline: true,
  },
  {
    name: 'пара с сообщением о давлении закрылась',
    before: call(4, 21, { stage: 'ESCALATED', task: 'ESCALATED', decideBy: '2099-01-05T10:00:00Z' }),
    after: call(4, 21, { stage: 'CLOSED', task: 'ESCALATED' }),
    title: 'Сообщение о давлении: Пара №4 · анкета №21 (девушка)',
    script: /Пара уже закрыта, но человек ждёт звонка/,
    buttons: ['Разговор состоялся'],
    deadline: false,
  },
  {
    name: 'телефоны в паре открылись',
    before: call(4, 21),
    after: call(4, 21, { stage: 'INTRODUCED' }),
    title: 'Позвонить: Пара №4 · анкета №21 (девушка)',
    script: /Телефоны в этой паре уже открыты/,
    buttons: ['Поговорили', 'Не ответил(а)'],
    deadline: false,
  },
])('пока главный менеджер разбирал другое дело, $name: открытое дело показано таким, какое оно сейчас', async ({ before, after, title, script, buttons, deadline }) => {
  let list = [before, call(5, 22)]
  fetchMock.mockImplementation((url: string) => {
    if (url === '/api/admin/v1/pairs') return respond(200, list)
    if (url === '/api/admin/v1/pairs/4?side=FEMALE') return respond(200, { task: before, ...person })
    if (url === '/api/admin/v1/pairs/5?side=FEMALE') {
      // Второе дело закрыли, а первое, открытое, за это время изменилось
      list = [after]
      return respond(409, { code: 'pair.nothing_to_do' })
    }
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
  open('/admin/pairs')
  fireEvent.click((await screen.findAllByRole('button', { name: 'Открыть' }))[0])
  await screen.findByText('Айжана')

  fireEvent.click(screen.getByRole('button', { name: 'Открыть' }))
  await waitFor(() => expect(screen.queryByText(/Пара №5/)).toBeNull())

  // Дело по-прежнему открыто: имя и телефон те же, а название, сценарий и кнопки — по свежей строке
  const opened = screen.getByRole('group', { name: title })
  expect(within(opened).getByText('Айжана')).toBeTruthy()
  expect(within(opened).getByText(script)).toBeTruthy()
  const actions = within(opened)
    .getAllByRole('button')
    .map((button) => button.textContent)
    .filter((text) => text !== 'Закрыть')
  expect(actions).toEqual(buttons)
  expect(opened.textContent?.includes('Срок пары — до 5 января')).toBe(deadline)
})

test('другое дело не открылось: заметка открытого дела не стёрта', async () => {
  server['/api/admin/v1/pairs'] = [call(4, 21), call(5, 22)]
  server['/api/admin/v1/pairs/4?side=FEMALE'] = { task: call(4, 21), ...person }
  fetchMock.mockImplementation((url: string) => {
    if (url === '/api/admin/v1/pairs/5?side=FEMALE') return respond(500, { code: 'internal' })
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
  open('/admin/pairs')
  fireEvent.click((await screen.findAllByRole('button', { name: 'Открыть' }))[0])
  fireEvent.change(await screen.findByLabelText('Заметка'), { target: { value: 'перезвонить вечером' } })

  fireEvent.click(screen.getByRole('button', { name: 'Открыть' }))

  const alert = await screen.findByRole('alert')
  expect(alert.closest('li')?.textContent).toContain('Пара №5')
  expect((screen.getByLabelText('Заметка') as HTMLInputElement).value).toBe('перезвонить вечером')
})

test('пока уходит итог, другое дело открыть нельзя', async () => {
  const sending = deferred()
  server['/api/admin/v1/pairs'] = [call(4, 21), call(5, 22)]
  server['/api/admin/v1/pairs/4?side=FEMALE'] = { task: call(4, 21), ...person }
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    if (options?.method === 'POST') return sending.promise
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
  open('/admin/pairs')
  fireEvent.click((await screen.findAllByRole('button', { name: 'Открыть' }))[0])
  fireEvent.click(await screen.findByRole('button', { name: 'Поговорили' }))

  const second = screen.getByRole('button', { name: 'Открыть' }) as HTMLButtonElement
  await waitFor(() => expect(second.disabled).toBe(true))
  fireEvent.click(second)
  expect(gets('/api/admin/v1/pairs/5?side=FEMALE')).toHaveLength(0)

  await act(async () => sending.answer(204))
  await waitFor(() => expect((screen.getAllByRole('button', { name: 'Открыть' })[0] as HTMLButtonElement).disabled).toBe(false))
})

test('другое дело ещё открывалось, когда менеджер отправил итог: его ответ не показывается', async () => {
  const opening = deferred()
  const sending = deferred()
  server['/api/admin/v1/pairs'] = [call(4, 21), call(5, 22)]
  server['/api/admin/v1/pairs/4?side=FEMALE'] = { task: call(4, 21), ...person }
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    if (options?.method === 'POST') return sending.promise
    if (url === '/api/admin/v1/pairs/5?side=FEMALE') return opening.promise
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
  open('/admin/pairs')
  fireEvent.click((await screen.findAllByRole('button', { name: 'Открыть' }))[0])
  await screen.findByText('Айжана')
  fireEvent.click(screen.getByRole('button', { name: 'Открыть' }))
  await waitFor(() => expect(gets('/api/admin/v1/pairs/5?side=FEMALE')).toHaveLength(1))
  fireEvent.click(screen.getByRole('button', { name: 'Поговорили' }))
  await waitFor(() => expect(posts('/api/admin/v1/pairs/4/help')).toHaveLength(1))

  // Ответ на открытие второго дела пришёл, пока уходил итог по первому
  await act(async () => opening.answer(200, { task: call(5, 22), name: 'Бегимай', phone: '+996700000002', relativeStarted: false, redFlags: [] }))
  expect(screen.queryByText('Бегимай')).toBeNull()
  expect(screen.getByText('Айжана')).toBeTruthy()

  server['/api/admin/v1/pairs'] = [call(5, 22)]
  await act(async () => sending.answer(204))
  await waitFor(() => expect(screen.queryByText('Айжана')).toBeNull())
  expect(screen.queryByText('Бегимай')).toBeNull()
  // Второе дело на месте, и открыть его можно заново
  const again = screen.getByRole('button', { name: 'Открыть' }) as HTMLButtonElement
  await waitFor(() => expect(again.disabled).toBe(false))
  server['/api/admin/v1/pairs/5?side=FEMALE'] = { task: call(5, 22), name: 'Бегимай', phone: '+996700000002', relativeStarted: false, redFlags: [] }
  fetchMock.mockImplementation((url: string) => (url in server ? respond(200, server[url]) : respond(404, {})))
  fireEvent.click(again)
  expect(await screen.findByText('Бегимай')).toBeTruthy()
})

test('другое дело не открылось, когда менеджер уже отправил итог: об этом отказе страница молчит', async () => {
  const opening = deferred()
  const sending = deferred()
  server['/api/admin/v1/pairs'] = [call(4, 21), call(5, 22)]
  server['/api/admin/v1/pairs/4?side=FEMALE'] = { task: call(4, 21), ...person }
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    if (options?.method === 'POST') return sending.promise
    if (url === '/api/admin/v1/pairs/5?side=FEMALE') return opening.promise
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
  open('/admin/pairs')
  fireEvent.click((await screen.findAllByRole('button', { name: 'Открыть' }))[0])
  await screen.findByText('Айжана')
  fireEvent.click(screen.getByRole('button', { name: 'Открыть' }))
  await waitFor(() => expect(gets('/api/admin/v1/pairs/5?side=FEMALE')).toHaveLength(1))
  fireEvent.click(screen.getByRole('button', { name: 'Поговорили' }))
  await waitFor(() => expect(posts('/api/admin/v1/pairs/4/help')).toHaveLength(1))
  const lists = gets('/api/admin/v1/pairs').length

  await act(async () => {
    opening.answer(409, { code: 'pair.nothing_to_do' })
    await new Promise((resolve) => realSetTimeout(resolve, 20))
  })

  // Менеджер это дело уже не открывает: ни сообщения, ни лишнего запроса списка наперегонки с итогом
  expect(screen.queryByRole('alert')).toBeNull()
  expect(gets('/api/admin/v1/pairs')).toHaveLength(lists)
  await act(async () => sending.answer(204))
  await waitFor(() => expect(screen.queryByText('Айжана')).toBeNull())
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

// ── Кнопка ждёт ответа ──────────────────────────────────────────────────────────
// Пока запрос в пути, кнопка выключена, и браузер снимает с неё фокус. Форму при этом можно
// отправить ещё раз клавишей Enter из поля. Ни второго запроса, ни потерянного фокуса быть не должно

/** Нажать так, как нажимает человек: кнопка получает фокус. */
function press(button: HTMLElement) {
  button.focus()
  fireEvent.click(button)
}

/** Сервер отказывает в этом действии; остальное — как обычно. */
function failing(url: string, status = 500, code = 'internal') {
  fetchMock.mockImplementation((called: string, options?: RequestInit) => {
    if (called === url && options?.method === 'POST') return respond(status, { code })
    if (options?.method === 'POST') return respond(200, {})
    return called in server ? respond(200, server[called]) : respond(404, {})
  })
}

const failed = 'Что-то пошло не так. Попробуйте ещё раз.'

test('вход менеджера: форма, отправленная дважды, уходит один раз; после отказа фокус снова на «Войти»', async () => {
  server['/api/admin/v1/auth/me'] = nobody
  failing('/api/admin/v1/auth/login', 401, 'auth.invalid')
  open('/admin')
  fireEvent.change(await screen.findByLabelText('Почта'), { target: { value: 'chief@example.kg' } })
  fireEvent.change(screen.getByLabelText('Пароль'), { target: { value: 'wrong-password-1' } })
  const enter = screen.getByRole('button', { name: 'Войти' })

  press(enter)
  fireEvent.submit(enter.closest('form') as HTMLFormElement)

  expect((await screen.findByRole('alert')).textContent).toBe('Неверная почта или пароль.')
  expect(posts('/api/admin/v1/auth/login')).toHaveLength(1)
  await waitFor(() => expect(document.activeElement).toBe(enter))
})

test('свой пароль: форма, отправленная дважды, уходит один раз; после отказа фокус снова на «Сохранить»', async () => {
  failing('/api/admin/v1/auth/password', 422, 'password.wrong')
  open('/admin/password')
  fireEvent.change(await screen.findByLabelText('Текущий пароль'), { target: { value: 'given-by-chief-1' } })
  fireEvent.change(screen.getByLabelText(/^Новый пароль/), { target: { value: 'my-own-password-2' } })
  const save = screen.getByRole('button', { name: 'Сохранить' })

  press(save)
  fireEvent.submit(save.closest('form') as HTMLFormElement)

  expect((await screen.findByRole('alert')).textContent).toContain('Текущий пароль неверный')
  expect(posts('/api/admin/v1/auth/password')).toHaveLength(1)
  await waitFor(() => expect(document.activeElement).toBe(save))
})

test('команда: форма, отправленная дважды, создаёт одного менеджера; после отказа фокус снова на «Добавить»', async () => {
  server['/api/admin/v1/managers'] = []
  failing('/api/admin/v1/managers')
  open('/admin/team')
  fireEvent.change(await screen.findByLabelText(/^Почта/), { target: { value: 'aigul@example.kg' } })
  fireEvent.change(screen.getByLabelText('Пароль'), { target: { value: 'first-password-1' } })
  const add = screen.getByRole('button', { name: 'Добавить' })

  press(add)
  fireEvent.submit(add.closest('form') as HTMLFormElement)

  expect((await screen.findByRole('alert')).textContent).toBe(failed)
  expect(posts('/api/admin/v1/managers')).toHaveLength(1)
  await waitFor(() => expect(document.activeElement).toBe(add))
})

test('коды приглашения: код создан — кнопка «Создать код» та же, и фокус снова на ней', async () => {
  server['/api/admin/v1/invites'] = []
  open('/admin/invites')
  const create = await screen.findByRole('button', { name: 'Создать код' })

  press(create)

  await waitFor(() => expect(posts('/api/admin/v1/invites')).toHaveLength(1))
  await waitFor(() => expect((create as HTMLButtonElement).disabled).toBe(false))
  await waitFor(() => expect(document.activeElement).toBe(create))
})

test('жалоба: решение не принято из-за сбоя — фокус снова на нажатой кнопке', async () => {
  server['/api/admin/v1/reports'] = [report(7, 11, 12)]
  failing('/api/admin/v1/reports/7/resolve')
  open('/admin/reports')
  const reject = await screen.findByRole('button', { name: 'Жалоба не подтвердилась' })

  press(reject)

  expect((await screen.findByRole('alert')).textContent).toBe(failed)
  expect(posts('/api/admin/v1/reports/7/resolve')).toHaveLength(1)
  await waitFor(() => expect(document.activeElement).toBe(reject))
})

test('проверка анкеты: причина возврата, отправленная дважды, уходит один раз; после отказа фокус снова на «Вернуть»', async () => {
  server['/api/admin/v1/reviews/9'] = { id: 9, status: 'SUBMITTED', relativeStarted: false, hasHealthNote: false, phoneConfirmedAt: '2026-12-20T10:00:00Z', fields: { name: 'Айжана', sex: 'FEMALE' } }
  server['/api/admin/v1/profiles/9/photos'] = []
  failing('/api/admin/v1/reviews/9/return')
  open('/admin/reviews/9')
  fireEvent.click(await screen.findByRole('button', { name: 'Вернуть' }))
  fireEvent.change(screen.getByLabelText(/Что нужно исправить/), { target: { value: 'Нет фото лица' } })
  const giveBack = screen.getByRole('button', { name: 'Вернуть' })

  press(giveBack)
  fireEvent.submit(giveBack.closest('form') as HTMLFormElement)

  expect((await screen.findByRole('alert')).textContent).toBe(failed)
  expect(posts('/api/admin/v1/reviews/9/return')).toEqual([{ reason: 'Нет фото лица' }])
  await waitFor(() => expect(document.activeElement).toBe(giveBack))
})

test('проверка анкеты: одобрение не прошло из-за сбоя — после вопроса и отказа фокус снова на «Одобрить»', async () => {
  server['/api/admin/v1/reviews/9'] = { id: 9, status: 'SUBMITTED', relativeStarted: false, hasHealthNote: false, phoneConfirmedAt: '2026-12-20T10:00:00Z', fields: { name: 'Айжана', sex: 'FEMALE' } }
  server['/api/admin/v1/profiles/9/photos'] = []
  const approving = deferred()
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    if (url === '/api/admin/v1/reviews/9/approve') return approving.promise
    if (options?.method === 'POST') return respond(200, {})
    return url in server ? respond(200, server[url]) : respond(404, {})
  })
  open('/admin/reviews/9')
  const approve = await screen.findByRole('button', { name: 'Одобрить' })

  press(approve)
  fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Одобрить' }))
  // Окно закрылось, запрос в пути: кнопка выключена, и браузер снял с неё фокус
  await waitFor(() => expect((approve as HTMLButtonElement).disabled).toBe(true))
  await waitFor(() => expect(document.activeElement).toBe(document.body))
  await act(async () => approving.answer(500, { code: 'internal' }))

  expect((await screen.findByRole('alert')).textContent).toBe(failed)
  expect(posts('/api/admin/v1/reviews/9/approve')).toHaveLength(1)
  await waitFor(() => expect(document.activeElement).toBe(approve))
})
