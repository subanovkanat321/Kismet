import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import App from '../App'
import i18n from '../i18n'

// Настройки: письмо «В кабинете есть новости», свой телефон и язык аккаунта.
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

const participant = { id: 7, role: 'PARTICIPANT', mustChangePassword: false, language: 'ru' }
const failed = 'Что-то пошло не так. Попробуйте ещё раз.'
type Routes = (url: string, options?: RequestInit) => Promise<Response> | undefined

/** routes отвечает на то, что важно тесту; остальное — как у участника без анкеты. */
function server(routes: Routes, me: Record<string, unknown> = participant) {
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

/** Что ушло на сервер по адресу этим способом (PUT, GET…): тела запросов по порядку. */
function sent(url: string, method: string) {
  return fetchMock.mock.calls
    .filter(([calledUrl, options]) => calledUrl === url && options?.method === method)
    .map(([, options]) => (options.body ? JSON.parse(options.body) : undefined))
}

/** Нажать так, как нажимает человек: сначала фокус, потом щелчок. */
function press(element: HTMLElement) {
  element.focus()
  fireEvent.click(element)
}

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock)
  vi.stubGlobal('scrollTo', vi.fn())
  // Язык в этом браузере уже выбирали: русский. Тесты о новом браузере эту запись убирают сами
  localStorage.setItem('kismet.language', 'ru')
})

afterEach(async () => {
  cleanup()
  fetchMock.mockReset()
  await i18n.changeLanguage('ru')
})

// ── Письма ───────────────────────────────────────────────────────────────────

/** Сервер с настройкой писем: запоминает, что записано, как настоящий. */
function mailServer(start: boolean) {
  let enabled = start
  server((url, options) => {
    if (url !== '/api/v1/notifications/mail') return undefined
    if (options?.method === 'PUT') enabled = JSON.parse(String(options.body)).enabled
    return respond(200, { enabled })
  })
}

test('письма: галочка показывает то, что записано на сервере, и меняет это одним нажатием', async () => {
  mailServer(true)
  open('/settings')

  const letters = await screen.findByRole('region', { name: 'Письма' })
  expect(within(letters).getByText(/не увидели его за полчаса/)).toBeTruthy()
  const box = within(letters).getByRole('checkbox', { name: 'Присылать письмо, когда в кабинете есть новости' }) as HTMLInputElement
  expect(box.checked).toBe(true)

  press(box)
  await waitFor(() => expect(box.checked).toBe(false))
  expect(sent('/api/v1/notifications/mail', 'PUT')).toEqual([{ enabled: false }])
  // Пока запрос шёл, галочка была выключена, и браузер снял с неё фокус; теперь он снова на ней
  await waitFor(() => expect(document.activeElement).toBe(box))

  press(box)
  await waitFor(() => expect(box.checked).toBe(true))
  expect(sent('/api/v1/notifications/mail', 'PUT')).toEqual([{ enabled: false }, { enabled: true }])
})

test('письма: у того, кто их выключил, галочка снята', async () => {
  mailServer(false)
  open('/settings')

  const letters = await screen.findByRole('region', { name: 'Письма' })
  expect((within(letters).getByRole('checkbox') as HTMLInputElement).checked).toBe(false)
})

test('письма: пока запрос в пути, второе нажатие ничего не отправляет; сервер отказал — галочка прежняя, рядом ошибка', async () => {
  const saving = deferred()
  server((url, options) => {
    if (url !== '/api/v1/notifications/mail') return undefined
    return options?.method === 'PUT' ? saving.promise : respond(200, { enabled: true })
  })
  open('/settings')
  const letters = await screen.findByRole('region', { name: 'Письма' })
  const box = within(letters).getByRole('checkbox') as HTMLInputElement

  press(box)
  await waitFor(() => expect(box.disabled).toBe(true))
  fireEvent.click(box)
  await act(async () => saving.answer(500, { code: 'internal' }))

  expect((await within(letters).findByRole('alert')).textContent).toBe(failed)
  expect(sent('/api/v1/notifications/mail', 'PUT')).toEqual([{ enabled: false }])
  expect(box.checked).toBe(true)
  expect(box.disabled).toBe(false)
})

test('письма: галочка показывает ответ сервера, а не нажатие', async () => {
  // Сервер ответил не то, о чём просили: настройку в эту же секунду включили в другой вкладке
  server((url) => (url === '/api/v1/notifications/mail' ? respond(200, { enabled: true }) : undefined))
  open('/settings')
  const letters = await screen.findByRole('region', { name: 'Письма' })
  const box = within(letters).getByRole('checkbox') as HTMLInputElement

  press(box)
  await waitFor(() => expect(sent('/api/v1/notifications/mail', 'PUT')).toEqual([{ enabled: false }]))
  await waitFor(() => expect(box.disabled).toBe(false))

  expect(box.checked).toBe(true)
  expect(within(letters).queryByRole('alert')).toBeNull()
})

test('письма: настройка не загрузилась — раздел на месте с ошибкой и «Повторить», а галочки наугад нет', async () => {
  let answers = [() => respond(500, { code: 'internal' }), () => respond(500, { code: 'internal' }), () => respond(200, { enabled: false })]
  server((url) => (url === '/api/v1/notifications/mail' ? answers.shift()?.() : undefined))
  open('/settings')

  const letters = await screen.findByRole('region', { name: 'Письма' })
  expect(within(letters).getByText(/не увидели его за полчаса/)).toBeTruthy()
  expect(within(letters).getByRole('alert').textContent).toBe(failed)
  expect(within(letters).queryByRole('checkbox')).toBeNull()

  // Снова не загрузилось: ошибка на месте, фокус — на той же кнопке
  const retry = within(letters).getByRole('button', { name: 'Повторить' })
  press(retry)
  await waitFor(() => expect(sent('/api/v1/notifications/mail', 'GET')).toHaveLength(2))
  await waitFor(() => expect(document.activeElement).toBe(retry))
  expect(within(letters).getByRole('alert').textContent).toBe(failed)
  expect(within(letters).queryByRole('checkbox')).toBeNull()

  // Загрузилось: галочка — как на сервере, ошибки и кнопки нет, фокус на галочке
  press(retry)
  const box = (await within(letters).findByRole('checkbox')) as HTMLInputElement
  expect(box.checked).toBe(false)
  expect(within(letters).queryByRole('alert')).toBeNull()
  expect(within(letters).queryByRole('button')).toBeNull()
  expect(document.activeElement).toBe(box)
  expect(answers).toEqual([])
})

// ── Телефон ──────────────────────────────────────────────────────────────────

/** Сервер с телефоном аккаунта. change отвечает на попытку исправить номер; без него номер просто меняется. */
function phoneServer(
  start: { phone: string; confirmed: boolean; changesLeft?: number },
  change?: () => Promise<Response>,
  me = participant,
) {
  // Пять исправлений — как у нового аккаунта; у подтверждённого номера их нет
  let view = { changesLeft: start.confirmed ? 0 : 5, ...start }
  server((url, options) => {
    if (url !== '/api/v1/auth/phone') return undefined
    if (options?.method !== 'PUT') return respond(200, view)
    if (change) return change()
    view = { phone: '+996555000111', confirmed: false, changesLeft: view.changesLeft - 1 }
    return respond(200, view)
  }, me)
}

/** Открыть форму исправления и заполнить её. */
function fillPhone(section: HTMLElement, phone: string) {
  press(within(section).getByRole('button', { name: 'Исправить номер' }))
  const input = within(section).getByLabelText(/^Новый номер/)
  fireEvent.change(input, { target: { value: phone } })
  fireEvent.change(within(section).getByLabelText('Текущий пароль'), { target: { value: 'long-password-1' } })
  return input
}

test('телефон: пока номер не подтверждён, его можно исправить — нужны новый номер и пароль', async () => {
  phoneServer({ phone: '+996700123456', confirmed: false })
  open('/settings')

  const section = await screen.findByRole('region', { name: 'Телефон' })
  expect(within(section).getByText('+996 700 123 456')).toBeTruthy()
  expect(
    within(section).getByText('Номер ещё не подтверждён. Когда анкета будет на проверке, менеджер позвонит по нему. Если в номере ошибка, исправьте её.'),
  ).toBeTruthy()
  // Формы нет, пока человек сам её не открыл
  expect(within(section).queryByLabelText(/^Новый номер/)).toBeNull()

  const input = fillPhone(section, '0555 000 111')
  // Форма открылась — фокус в поле номера
  expect(input.getAttribute('type')).toBe('tel')
  // О том, что исправлений немного, сказано до первой попытки, а не когда они кончились
  expect(within(section).getByText('Исправить номер можно не больше пяти раз. Осталось: 5.')).toBeTruthy()
  press(within(section).getByRole('button', { name: 'Сохранить номер' }))

  expect(await within(section).findByText('+996 555 000 111')).toBeTruthy()
  expect(sent('/api/v1/auth/phone', 'PUT')).toEqual([{ phone: '0555 000 111', password: 'long-password-1' }])
  expect(within(section).getByRole('status').textContent).toBe('Номер изменён.')
  // Форма закрылась; фокус — на кнопке, которая её открывала, а не «нигде»
  expect(within(section).queryByLabelText(/^Новый номер/)).toBeNull()
  const opener = within(section).getByRole('button', { name: 'Исправить номер' })
  await waitFor(() => expect(document.activeElement).toBe(opener))

  // Открыли ещё раз: поля пустые, прежнее «Номер изменён» убрано, исправлений стало меньше
  press(opener)
  expect((within(section).getByLabelText(/^Новый номер/) as HTMLInputElement).value).toBe('')
  expect((within(section).getByLabelText('Текущий пароль') as HTMLInputElement).value).toBe('')
  expect(within(section).queryByRole('status')).toBeNull()
  expect(within(section).getByText('Исправить номер можно не больше пяти раз. Осталось: 4.')).toBeTruthy()
})

test('телефон: форма открывается с фокусом в поле номера', async () => {
  phoneServer({ phone: '+996700123456', confirmed: false })
  open('/settings')
  const section = await screen.findByRole('region', { name: 'Телефон' })

  press(within(section).getByRole('button', { name: 'Исправить номер' }))

  expect(document.activeElement).toBe(within(section).getByLabelText(/^Новый номер/))
})

test.each([
  // Отказ «номер занят» тратит попытку, остальные — нет: до номера дело не дошло
  [409, 'phone.taken', 'Этот номер уже зарегистрирован.', 4],
  [422, 'phone.invalid', 'Проверьте номер телефона.', 5],
  [422, 'password.wrong', 'Текущий пароль неверный.', 5],
])('телефон: сервер отказал (%i %s) — форма остаётся с введённым, номер прежний, причина названа', async (status, code, text, left) => {
  phoneServer({ phone: '+996700123456', confirmed: false }, () => respond(status, { code }))
  open('/settings')
  const section = await screen.findByRole('region', { name: 'Телефон' })
  const input = fillPhone(section, '0555 000 111') as HTMLInputElement
  const save = within(section).getByRole('button', { name: 'Сохранить номер' })

  press(save)

  expect((await within(section).findByRole('alert')).textContent).toBe(text)
  expect(within(section).getByText('+996 700 123 456')).toBeTruthy()
  expect(input.value).toBe('0555 000 111')
  expect(within(section).queryByRole('status')).toBeNull()
  expect(within(section).getByText(`Исправить номер можно не больше пяти раз. Осталось: ${left}.`)).toBeTruthy()
  await waitFor(() => expect(document.activeElement).toBe(save))
})

/** Раздел без возможности исправить номер: попытки кончились. */
function expectFixesSpent(section: HTMLElement) {
  const spent = within(section).getByText('Попытки исправить номер закончились: их было пять.')
  expect(within(section).queryByRole('button')).toBeNull()
  expect(within(section).queryByLabelText(/^Новый номер/)).toBeNull()
  // Совет «исправьте её» человеку, которому исправлять уже нечем, не пишем
  expect(within(section).getByText('Номер ещё не подтверждён. Когда анкета будет на проверке, менеджер позвонит по нему.')).toBeTruthy()
  expect(within(section).queryByText(/исправьте её/)).toBeNull()
  return spent
}

test('телефон: исправления кончились — кнопки «Исправить номер» нет, раздел говорит почему', async () => {
  phoneServer({ phone: '+996700123456', confirmed: false, changesLeft: 0 })
  open('/settings')

  const section = await screen.findByRole('region', { name: 'Телефон' })
  expect(within(section).getByText('+996 700 123 456')).toBeTruthy()
  expectFixesSpent(section)
  expect(within(section).queryByRole('alert')).toBeNull()
})

test('телефон: последнее исправление сохранено — номер новый, кнопки больше нет, фокус на строке «попытки закончились»', async () => {
  phoneServer({ phone: '+996700123456', confirmed: false, changesLeft: 1 })
  open('/settings')
  const section = await screen.findByRole('region', { name: 'Телефон' })
  fillPhone(section, '0555 000 111')

  press(within(section).getByRole('button', { name: 'Сохранить номер' }))

  expect(await within(section).findByText('+996 555 000 111')).toBeTruthy()
  expect(within(section).getByRole('status').textContent).toBe('Номер изменён.')
  const spent = expectFixesSpent(section)
  expect(within(section).queryByRole('alert')).toBeNull()
  await waitFor(() => expect(document.activeElement).toBe(spent))
})

test('телефон: последняя попытка ушла на занятый номер — форма исчезает, отказ остаётся, фокус на строке «попытки закончились»', async () => {
  phoneServer({ phone: '+996700123456', confirmed: false, changesLeft: 1 }, () => respond(409, { code: 'phone.taken' }))
  open('/settings')
  const section = await screen.findByRole('region', { name: 'Телефон' })
  fillPhone(section, '0555 000 111')
  expect(within(section).getByText('Исправить номер можно не больше пяти раз. Осталось: 1.')).toBeTruthy()

  press(within(section).getByRole('button', { name: 'Сохранить номер' }))

  expect((await within(section).findByRole('alert')).textContent).toBe('Этот номер уже зарегистрирован.')
  const spent = expectFixesSpent(section)
  expect(within(section).getByText('+996 700 123 456')).toBeTruthy()
  await waitFor(() => expect(document.activeElement).toBe(spent))
})

test('телефон: попытки потрачены в другой вкладке (409 phone.changes_spent) — форма исчезает, раздел говорит почему, фокус на этой строке', async () => {
  phoneServer({ phone: '+996700123456', confirmed: false }, () => respond(409, { code: 'phone.changes_spent' }))
  open('/settings')
  const section = await screen.findByRole('region', { name: 'Телефон' })
  fillPhone(section, '0555 000 111')

  press(within(section).getByRole('button', { name: 'Сохранить номер' }))

  const spent = await within(section).findByText('Попытки исправить номер закончились: их было пять.')
  expectFixesSpent(section)
  // Одно и то же дважды не говорим: строки раздела достаточно
  expect(within(section).queryByRole('alert')).toBeNull()
  await waitFor(() => expect(document.activeElement).toBe(spent))
})

test('телефон: «Отмена» закрывает форму, ничего не отправляет и возвращает фокус на «Исправить номер»', async () => {
  phoneServer({ phone: '+996700123456', confirmed: false })
  open('/settings')
  const section = await screen.findByRole('region', { name: 'Телефон' })
  fillPhone(section, '0555 000 111')

  press(within(section).getByRole('button', { name: 'Отмена' }))

  expect(within(section).queryByLabelText(/^Новый номер/)).toBeNull()
  expect(sent('/api/v1/auth/phone', 'PUT')).toEqual([])
  const opener = within(section).getByRole('button', { name: 'Исправить номер' })
  await waitFor(() => expect(document.activeElement).toBe(opener))
  // Набранное не остаётся в памяти формы
  press(opener)
  expect((within(section).getByLabelText(/^Новый номер/) as HTMLInputElement).value).toBe('')
})

test('телефон: после отказа и «Отмены» форма открывается чистой — без прежней ошибки', async () => {
  phoneServer({ phone: '+996700123456', confirmed: false }, () => respond(409, { code: 'phone.taken' }))
  open('/settings')
  const section = await screen.findByRole('region', { name: 'Телефон' })
  fillPhone(section, '0555 000 111')
  press(within(section).getByRole('button', { name: 'Сохранить номер' }))
  expect(await within(section).findByRole('alert')).toBeTruthy()

  press(within(section).getByRole('button', { name: 'Отмена' }))
  press(within(section).getByRole('button', { name: 'Исправить номер' }))

  expect(within(section).getByLabelText(/^Новый номер/)).toBeTruthy()
  expect(within(section).queryByRole('alert')).toBeNull()
})

test('телефон: номер, отправленный дважды, уходит один раз', async () => {
  const saving = deferred()
  phoneServer({ phone: '+996700123456', confirmed: false }, () => saving.promise)
  open('/settings')
  const section = await screen.findByRole('region', { name: 'Телефон' })
  fillPhone(section, '0555 000 111')
  const save = within(section).getByRole('button', { name: 'Сохранить номер' })

  press(save)
  fireEvent.submit(save.closest('form') as HTMLFormElement)
  await act(async () => saving.answer(200, { phone: '+996555000111', confirmed: false }))

  expect(await within(section).findByText('+996 555 000 111')).toBeTruthy()
  expect(sent('/api/v1/auth/phone', 'PUT')).toHaveLength(1)
})

test('телефон: подтверждённый номер не меняется — кнопки «Исправить номер» нет', async () => {
  phoneServer({ phone: '+996700123456', confirmed: true })
  open('/settings')

  const section = await screen.findByRole('region', { name: 'Телефон' })
  expect(within(section).getByText('+996 700 123 456')).toBeTruthy()
  expect(within(section).getByText('Номер подтверждён: менеджер дозвонился по нему. Сменить подтверждённый номер на сайте нельзя.')).toBeTruthy()
  expect(within(section).queryByRole('button')).toBeNull()
})

test('телефон: менеджер подтвердил номер, пока форма была открыта, — форма закрывается, человеку сказано почему, фокус на этой строке', async () => {
  phoneServer({ phone: '+996700123456', confirmed: false }, () => respond(409, { code: 'phone.confirmed' }))
  open('/settings')
  const section = await screen.findByRole('region', { name: 'Телефон' })
  fillPhone(section, '0555 000 111')

  press(within(section).getByRole('button', { name: 'Сохранить номер' }))

  // Форма не исчезает молча: новый номер не сохранён, и человек должен об этом знать
  const why = await within(section).findByText('Пока форма была открыта, менеджер дозвонился и подтвердил прежний номер. Новый не сохранён.')
  await waitFor(() => expect(document.activeElement).toBe(why))
  expect(within(section).getByText('Номер подтверждён: менеджер дозвонился по нему. Сменить подтверждённый номер на сайте нельзя.')).toBeTruthy()
  expect(within(section).getByText('+996 700 123 456')).toBeTruthy()
  expect(within(section).queryByRole('button')).toBeNull()
  expect(within(section).queryByLabelText(/^Новый номер/)).toBeNull()
  // Строку произносит сам фокус: второй раз, как срочное сообщение, она не звучит
  expect(within(section).queryByRole('alert')).toBeNull()
  expect(within(section).queryByRole('status')).toBeNull()
  expect(within(section).queryByText(/исправьте её/)).toBeNull()
})

test('телефон: родственнику (өкүл) звонок не обещан — ему сказано только, что это номер аккаунта', async () => {
  phoneServer({ phone: '+996700123456', confirmed: false }, undefined, { ...participant, role: 'REPRESENTATIVE' })
  open('/settings')

  const section = await screen.findByRole('region', { name: 'Телефон' })
  expect(within(section).getByText('Номер вашего аккаунта. Другим участникам он не показывается. Если в номере ошибка, исправьте её.')).toBeTruthy()
  expect(within(section).queryByText(/менеджер позвонит/)).toBeNull()
  expect(within(section).getByRole('button', { name: 'Исправить номер' })).toBeTruthy()
})

test('телефон: номер не загрузился — раздел на месте с ошибкой и «Повторить»; загрузился — фокус на номере', async () => {
  let answers = [
    () => respond(500, { code: 'internal' }),
    () => respond(500, { code: 'internal' }),
    () => respond(200, { phone: '+996700123456', confirmed: false, changesLeft: 5 }),
  ]
  server((url) => (url === '/api/v1/auth/phone' ? answers.shift()?.() : undefined))
  open('/settings')

  const section = await screen.findByRole('region', { name: 'Телефон' })
  expect(within(section).getByRole('alert').textContent).toBe(failed)
  expect(within(section).queryByRole('button', { name: 'Исправить номер' })).toBeNull()

  // Снова не загрузилось: ошибка на месте, фокус — на той же кнопке
  const retry = within(section).getByRole('button', { name: 'Повторить' })
  press(retry)
  await waitFor(() => expect(sent('/api/v1/auth/phone', 'GET')).toHaveLength(2))
  await waitFor(() => expect(document.activeElement).toBe(retry))
  expect(within(section).getByRole('alert').textContent).toBe(failed)

  press(retry)
  const number = await within(section).findByText('+996 700 123 456')
  expect(document.activeElement).toBe(number)
  expect(within(section).queryByRole('alert')).toBeNull()
  expect(within(section).queryByRole('button', { name: 'Повторить' })).toBeNull()
  expect(within(section).getByRole('button', { name: 'Исправить номер' })).toBeTruthy()
  expect(answers).toEqual([])
})

test('телефон: у аккаунта телефона нет — раздела нет', async () => {
  server((url) => (url === '/api/v1/auth/phone' ? respond(200, { phone: null, confirmed: false, changesLeft: 5 }) : undefined))
  open('/settings')

  expect(await screen.findByRole('heading', { name: 'Сменить пароль' })).toBeTruthy()
  await waitFor(() => expect(sent('/api/v1/auth/phone', 'GET')).toHaveLength(1))
  expect(screen.queryByRole('region', { name: 'Телефон' })).toBeNull()
})

// ── Язык аккаунта ────────────────────────────────────────────────────────────

/** Сервер, который принимает язык аккаунта. */
function languageServer(me: Record<string, unknown>, save: () => Promise<Response> = () => respond(204)) {
  server((url, options) => (url === '/api/v1/auth/language' && options?.method === 'PUT' ? save() : undefined), me)
}

test('язык сайта запоминается в аккаунте: совпадает — запроса нет, сменили — записан один раз', async () => {
  languageServer(participant)
  open('/settings')
  await screen.findByRole('heading', { level: 1, name: 'Настройки' })
  expect(sent('/api/v1/auth/language', 'PUT')).toEqual([])

  fireEvent.click(screen.getByRole('button', { name: 'Кыр' }))
  await screen.findByRole('heading', { level: 1, name: 'Жөндөөлөр' })
  await waitFor(() => expect(sent('/api/v1/auth/language', 'PUT')).toEqual([{ language: 'ky' }]))

  // Записанное не отправляется снова, пока язык не сменили ещё раз
  fireEvent.click(screen.getByRole('button', { name: 'Рус' }))
  await screen.findByRole('heading', { level: 1, name: 'Настройки' })
  await waitFor(() => expect(sent('/api/v1/auth/language', 'PUT')).toEqual([{ language: 'ky' }, { language: 'ru' }]))
})

test('язык в этом браузере выбран и отличается от языка аккаунта — записывается язык сайта', async () => {
  languageServer({ ...participant, language: 'ky' })
  open('/settings')

  await waitFor(() => expect(sent('/api/v1/auth/language', 'PUT')).toEqual([{ language: 'ru' }]))
  // Сайт остаётся на выбранном языке: аккаунт идёт за сайтом, а не наоборот
  expect((await screen.findByRole('heading', { level: 1 })).textContent).toBe('Настройки')
})

// Новый телефон, другой браузер, ссылка из письма открылась в почтовой программе: язык здесь не
// выбирали, сайт открыт на русском по умолчанию. Записать его в аккаунт значило бы стереть выбор,
// сделанный на другом устройстве, — и следующее письмо пришло бы по-русски
test('в этом браузере язык не выбирали, а в аккаунте киргизский — сайт переходит на язык аккаунта и в аккаунт ничего не пишет', async () => {
  localStorage.removeItem('kismet.language')
  languageServer({ ...participant, language: 'ky' })
  open('/settings')

  expect(await screen.findByRole('heading', { level: 1, name: 'Жөндөөлөр' })).toBeTruthy()
  await act(async () => new Promise((done) => setTimeout(done, 50)))
  expect(sent('/api/v1/auth/language', 'PUT')).toEqual([])
  // Теперь язык в этом браузере есть: в следующий раз сайт сразу откроется на нём
  expect(localStorage.getItem('kismet.language')).toBe('ky')

  // Дальше — как обычно: человек сменил язык, и аккаунт идёт за сайтом
  fireEvent.click(screen.getByRole('button', { name: 'Рус' }))
  await screen.findByRole('heading', { level: 1, name: 'Настройки' })
  await waitFor(() => expect(sent('/api/v1/auth/language', 'PUT')).toEqual([{ language: 'ru' }]))
})

test('в этом браузере язык не выбирали, и в аккаунте тот же русский — ничего не происходит и язык выбранным не считается', async () => {
  localStorage.removeItem('kismet.language')
  languageServer(participant)
  open('/settings')

  await screen.findByRole('heading', { level: 1, name: 'Настройки' })
  await act(async () => new Promise((done) => setTimeout(done, 50)))
  expect(sent('/api/v1/auth/language', 'PUT')).toEqual([])
  expect(localStorage.getItem('kismet.language')).toBeNull()
})

test('язык не записался — сайт работает дальше и без конца запрос не повторяет', async () => {
  languageServer({ ...participant, language: 'ky' }, () => respond(500, { code: 'internal' }))
  open('/settings')

  await waitFor(() => expect(sent('/api/v1/auth/language', 'PUT')).toHaveLength(1))
  expect(await screen.findByRole('heading', { level: 1, name: 'Настройки' })).toBeTruthy()
  expect(screen.queryByRole('alert')).toBeNull()
  await act(async () => new Promise((done) => setTimeout(done, 50)))
  expect(sent('/api/v1/auth/language', 'PUT')).toHaveLength(1)
})

test.each([
  ['сервер языка не прислал', { id: 7, role: 'PARTICIPANT', mustChangePassword: false }],
  ['язык на сервере пуст', { id: 7, role: 'PARTICIPANT', mustChangePassword: false, language: null }],
])('язык аккаунта не трогаем, если %s', async (_, me) => {
  languageServer(me)
  open('/settings')
  await screen.findByRole('heading', { level: 1, name: 'Настройки' })

  fireEvent.click(screen.getByRole('button', { name: 'Кыр' }))
  await screen.findByRole('heading', { level: 1, name: 'Жөндөөлөр' })
  await act(async () => new Promise((done) => setTimeout(done, 50)))

  expect(sent('/api/v1/auth/language', 'PUT')).toEqual([])
})

test.each([
  ['язык в браузере выбран', 'ru'],
  ['язык в браузере не выбирали', null],
])('сотруднику язык не записывается и из аккаунта не берётся: писем о новостях ему не бывает (%s)', async (_, saved) => {
  if (saved) localStorage.setItem('kismet.language', saved)
  else localStorage.removeItem('kismet.language')
  languageServer({ id: 2, role: 'MANAGER', mustChangePassword: false, language: 'ky' })
  open('/')
  await screen.findByRole('heading', { level: 1 })
  await act(async () => new Promise((done) => setTimeout(done, 50)))

  expect(sent('/api/v1/auth/language', 'PUT')).toEqual([])
  expect(i18n.language).toBe('ru')
})

test('родственнику (өкүл) язык тоже записывается: письмо о новостях приходит и ему', async () => {
  languageServer({ ...participant, role: 'REPRESENTATIVE', language: 'ky' })
  open('/settings')

  await waitFor(() => expect(sent('/api/v1/auth/language', 'PUT')).toEqual([{ language: 'ru' }]))
})
