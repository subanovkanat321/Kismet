import { act, cleanup, fireEvent, render, renderHook, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import App from './App'
import { useCountdown } from './emailCode'
import i18n from './i18n'

// Вход по почте: письмо с кодом при регистрации, при смене забытого пароля и на странице анкеты,
// которую начал родственник. Сервера нет: fetch подменён, каждый тест сам говорит, что «ответил сервер».
const fetchMock = vi.fn()
// Настоящий setTimeout запоминаем до подмены часов: по нему тест ждёт, пока часы в его руках
const realSetTimeout = globalThis.setTimeout

function respond(status: number, body?: unknown) {
  return Promise.resolve(new Response(body === undefined ? null : JSON.stringify(body), { status }))
}

const nobody = { id: null, role: null, mustChangePassword: false }
const participant = { id: 7, role: 'PARTICIPANT', mustChangePassword: false }
const consentTexts = [{ purpose: 'PROFILE', version: 1, textRu: 'Согласен на анкету', textKy: 'Анкетага макулмун' }]
const claim = { profileNumber: 12, expiresAt: '2099-01-01T00:00:00Z' }
type Routes = (url: string, options?: RequestInit) => Promise<Response> | undefined

/** Общие ответы для того, кто ещё не вошёл; routes отвечает на то, что важно тесту. */
function server(routes: Routes) {
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    const own = routes(url, options)
    if (own) return own
    if (url === '/api/v1/auth/me') return respond(200, nobody)
    if (url === '/api/v1/consents/texts') return respond(200, consentTexts)
    if (url === '/api/v1/claims/abc') return respond(200, claim)
    return respond(200, [])
  })
}

function open(path: string) {
  window.history.pushState({}, '', path)
  render(<App />)
}

/** Тела запросов POST по адресу, по порядку. */
function posts(url: string) {
  return fetchMock.mock.calls
    .filter(([calledUrl, options]) => calledUrl === url && options?.method === 'POST')
    .map(([, options]) => JSON.parse(options.body))
}

function disabled(button: HTMLElement) {
  return (button as HTMLButtonElement).disabled
}

function type(label: string | RegExp, value: string) {
  fireEvent.change(screen.getByLabelText(label), { target: { value } })
}

/** Дождаться проверки без waitFor: он ждёт по часам, а в части тестов часы подменены. */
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

/** Прошло столько-то времени (часы теста подменены). */
const pass = (ms: number) => act(() => vi.advanceTimersByTimeAsync(ms))

/** Часы — в руках теста: отсчёт до следующего письма идёт по ним. */
async function withClock(work: () => Promise<void>) {
  vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval', 'Date'] })
  try {
    await work()
  } finally {
    vi.useRealTimers()
  }
}

const registration = {
  inviteCode: 'ABCD2345',
  email: 'anna@example.kg',
  phone: '0700123456',
  password: 'long-password-1',
  forRelative: false,
  adult: true,
  notMarried: true,
  consents: ['PROFILE'],
  language: 'ru',
}

/** Заполнить форму регистрации и попросить письмо. */
async function askRegistrationCode() {
  type(/Код приглашения/, registration.inviteCode)
  type(/^Почта/, registration.email)
  type(/^Телефон/, registration.phone)
  type('Пароль', registration.password)
  fireEvent.click(screen.getByLabelText('Мне есть 18 лет'))
  fireEvent.click(screen.getByLabelText('Я сейчас не в браке'))
  fireEvent.click(await until(() => screen.getByLabelText('Согласен на анкету')))
  fireEvent.click(screen.getByRole('button', { name: 'Получить код на почту' }))
}

const codeStep = () => screen.getByRole('heading', { level: 1, name: 'Подтвердите почту' })

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock)
  vi.stubGlobal('scrollTo', vi.fn())
})

afterEach(async () => {
  cleanup()
  fetchMock.mockReset()
  await i18n.changeLanguage('ru')
})

// ── Отсчёт до следующего письма ─────────────────────────────────────────────

test('отсчёт идёт по секунде до нуля и останавливается; его можно запустить заново', async () => {
  await withClock(async () => {
    const { result } = renderHook(() => useCountdown())
    expect(result.current[0]).toBe(0)

    act(() => result.current[1](60))
    expect(result.current[0]).toBe(60)
    await pass(1_000)
    expect(result.current[0]).toBe(59)
    await pass(58_000)
    expect(result.current[0]).toBe(1)
    await pass(1_000)
    expect(result.current[0]).toBe(0)
    // Дошёл до нуля — таймер снят: дальше ничего не тикает и в минус не уходит
    expect(vi.getTimerCount()).toBe(0)
    await pass(5_000)
    expect(result.current[0]).toBe(0)

    act(() => result.current[1](37))
    expect(result.current[0]).toBe(37)
  })
})

// На вкладке в фоне браузер придерживает таймеры. Счётчик «минус один за тик» показал бы 59 —
// и человек ждал бы письмо, которое уже можно попросить
test('отсчёт считает по часам: после простоя вкладки показывает, сколько осталось на самом деле', async () => {
  await withClock(async () => {
    const { result } = renderHook(() => useCountdown())
    act(() => result.current[1](60))

    // Прошло полминуты, а таймер за это время не сработал ни разу
    vi.setSystemTime(Date.now() + 30_000)
    await pass(1_000)

    expect(result.current[0]).toBe(29)
  })
})

// ── Регистрация ─────────────────────────────────────────────────────────────

test('регистрация, неверный код: ошибка на шаге кода; «Изменить данные» возвращает к форме, введённое на месте', async () => {
  server((url) => {
    if (url === '/api/v1/auth/register/code') return respond(204)
    if (url === '/api/v1/auth/register') return respond(422, { code: 'email.code_invalid' })
    return undefined
  })
  open('/register')
  await askRegistrationCode()
  await waitFor(codeStep)

  type(/^Код из письма/, '000000')
  fireEvent.click(screen.getByRole('button', { name: 'Создать аккаунт' }))

  expect((await screen.findByRole('alert')).textContent).toBe('Код не подошёл или устарел. Проверьте письмо или попросите новый код.')
  // Человек остался на шаге кода: набранное видно, можно исправить
  expect(codeStep()).toBeTruthy()
  expect((screen.getByLabelText(/^Код из письма/) as HTMLInputElement).value).toBe('000000')
  expect(window.location.pathname).toBe('/register')

  fireEvent.click(screen.getByRole('button', { name: 'Изменить данные' }))

  // Снова форма: ничего не стёрто, прежней ошибки нет, фокус — на заголовке, а не на исчезнувшей кнопке
  const form = await screen.findByRole('heading', { level: 1, name: 'Регистрация' })
  expect((screen.getByLabelText(/Код приглашения/) as HTMLInputElement).value).toBe('ABCD2345')
  expect((screen.getByLabelText(/^Почта/) as HTMLInputElement).value).toBe('anna@example.kg')
  expect((screen.getByLabelText(/^Телефон/) as HTMLInputElement).value).toBe('0700123456')
  expect((screen.getByLabelText('Пароль') as HTMLInputElement).value).toBe('long-password-1')
  expect((screen.getByLabelText('Мне есть 18 лет') as HTMLInputElement).checked).toBe(true)
  expect((screen.getByLabelText('Согласен на анкету') as HTMLInputElement).checked).toBe(true)
  expect(screen.queryByRole('alert')).toBeNull()
  await waitFor(() => expect(document.activeElement).toBe(form))

  // Форму отправили снова, и ушло новое письмо: набранный по прежнему письму код стёрт — он больше не подойдёт
  fireEvent.click(screen.getByRole('button', { name: 'Получить код на почту' }))
  await waitFor(codeStep)
  expect((screen.getByLabelText(/^Код из письма/) as HTMLInputElement).value).toBe('')
  expect(screen.getByRole('status').textContent).toBe('На anna@example.kg отправлено письмо с кодом.')
  expect(posts('/api/v1/auth/register/code')).toHaveLength(2)
})

test('регистрация, письмо ещё раз: кнопка ждёт минуту; новое письмо стирает набранный код и говорит, что прежний не действует', async () => {
  server((url) => (url === '/api/v1/auth/register/code' ? respond(204) : undefined))
  await withClock(async () => {
    open('/register')
    await askRegistrationCode()
    await until(codeStep)

    // Минуту новое письмо попросить нельзя: сервер его всё равно не отправит
    const resend = screen.getByRole('button', { name: 'Отправить ещё раз через 60 с' })
    expect(disabled(resend)).toBe(true)
    fireEvent.click(resend)
    await pass(59_000)
    expect(screen.getByRole('button', { name: 'Отправить ещё раз через 1 с' })).toBe(resend)
    expect(disabled(resend)).toBe(true)
    await pass(1_000)
    expect(screen.getByRole('button', { name: 'Отправить код ещё раз' })).toBe(resend)
    expect(disabled(resend)).toBe(false)
    expect(posts('/api/v1/auth/register/code')).toHaveLength(1)

    type(/^Код из письма/, '111111')
    fireEvent.click(resend)

    await until(() =>
      expect(screen.getByRole('status').textContent).toBe(
        'На anna@example.kg отправлено новое письмо. Код из прежнего письма больше не действует.',
      ),
    )
    // Второе письмо просит та же форма; набранный по старому письму код стёрт, отсчёт пошёл заново
    expect(posts('/api/v1/auth/register/code')).toEqual([registration, registration])
    expect((screen.getByLabelText(/^Код из письма/) as HTMLInputElement).value).toBe('')
    expect(screen.getByRole('button', { name: 'Отправить ещё раз через 60 с' })).toBe(resend)
    expect(disabled(resend)).toBe(true)
  })
})

// Человек вернулся поправить телефон, а письмо на этот адрес ушло меньше минуты назад
test('регистрация, форму отправили снова раньше чем через минуту: это не ошибка — вводят код из прежнего письма', async () => {
  let letters = 0
  server((url) => {
    if (url !== '/api/v1/auth/register/code') return undefined
    return ++letters === 1 ? respond(204) : respond(429, { code: 'email.too_many', retryAfterSeconds: 37 })
  })
  await withClock(async () => {
    open('/register')
    await askRegistrationCode()
    await until(codeStep)
    type(/^Код из письма/, '123')

    fireEvent.click(screen.getByRole('button', { name: 'Изменить данные' }))
    type(/^Телефон/, '0555000111')
    fireEvent.click(screen.getByRole('button', { name: 'Получить код на почту' }))

    // Сервер проверил исправленную форму, но нового письма не отправил
    await until(() => expect(posts('/api/v1/auth/register/code')).toEqual([registration, { ...registration, phone: '0555000111' }]))
    await until(codeStep)
    expect(screen.queryByRole('alert')).toBeNull()
    // Страница не говорит, что письмо ушло сейчас; набранное по прежнему письму — на месте
    expect(screen.getByRole('status').textContent).toBe(
      'Письмо с кодом на anna@example.kg уже отправлено. Введите код из него: новое письмо пока попросить нельзя.',
    )
    expect((screen.getByLabelText(/^Код из письма/) as HTMLInputElement).value).toBe('123')
    // Когда можно попросить новое письмо, говорит кнопка — столько, сколько назвал сервер
    expect(disabled(screen.getByRole('button', { name: 'Отправить ещё раз через 37 с' }))).toBe(true)
  })
})

test('регистрация, письмо ещё раз, а писем на этот адрес за час уже слишком много: сказано, сколько ждать, кнопка ждёт столько же', async () => {
  let letters = 0
  server((url) => {
    if (url !== '/api/v1/auth/register/code') return undefined
    return ++letters === 1 ? respond(204) : respond(429, { code: 'email.too_many', retryAfterSeconds: 1800 })
  })
  await withClock(async () => {
    open('/register')
    await askRegistrationCode()
    await until(codeStep)
    type(/^Код из письма/, '123')
    await pass(60_000)

    fireEvent.click(screen.getByRole('button', { name: 'Отправить код ещё раз' }))

    await until(() =>
      expect(screen.getByRole('alert').textContent).toBe('Письма на этот адрес уходят слишком часто. Новое можно попросить через 30 мин.'),
    )
    expect(disabled(screen.getByRole('button', { name: 'Отправить ещё раз через 30 мин' }))).toBe(true)
    // Нового письма не было: прежний код ещё может подойти, набранное не стёрто, и о новом письме не сказано
    expect((screen.getByLabelText(/^Код из письма/) as HTMLInputElement).value).toBe('123')
    expect(screen.getByRole('status').textContent).toBe('На anna@example.kg отправлено письмо с кодом.')
  })
})

test('регистрация, писем по этому приглашению больше не будет: сказано, что делать; шаг кода не открывается', async () => {
  // «Слишком много» без времени ожидания: ждать нечего, нужен новый код приглашения
  server((url) => (url === '/api/v1/auth/register/code' ? respond(429, { code: 'email.too_many' }) : undefined))
  open('/register')
  await askRegistrationCode()

  expect((await screen.findByRole('alert')).textContent).toBe(
    'По этому коду приглашения ушло слишком много писем. Попросите у менеджера новый код приглашения.',
  )
  expect(screen.getByRole('heading', { level: 1, name: 'Регистрация' })).toBeTruthy()
})

test('регистрация, письмо не ушло: ошибка на форме, шаг кода не открывается, кнопка снова работает', async () => {
  server((url) => (url === '/api/v1/auth/register/code' ? respond(503, { code: 'mail.unavailable' }) : undefined))
  open('/register')
  await askRegistrationCode()

  expect((await screen.findByRole('alert')).textContent).toBe('Не получилось отправить письмо. Попробуйте ещё раз через несколько минут.')
  expect(screen.getByRole('heading', { level: 1, name: 'Регистрация' })).toBeTruthy()
  expect(disabled(screen.getByRole('button', { name: 'Получить код на почту' }))).toBe(false)
})

test('регистрация на киргизском: письмо просят на киргизском, экран кода — тоже на нём', async () => {
  server((url) => (url === '/api/v1/auth/register/code' ? respond(204) : undefined))
  open('/register')
  fireEvent.click(screen.getByRole('button', { name: 'Кыр' }))
  type(await screen.findByLabelText(/Чакыруу коду/).then(() => /Чакыруу коду/), 'ABCD2345')
  type(/^Почта/, 'anna@example.kg')
  type(/^Телефон/, '0700123456')
  type('Сырсөз', 'long-password-1')
  fireEvent.click(screen.getByLabelText('Мен 18 жашка толгом'))
  fireEvent.click(screen.getByLabelText('Азыр никеде эмесмин'))
  fireEvent.click(await screen.findByLabelText('Анкетага макулмун'))
  fireEvent.click(screen.getByRole('button', { name: 'Почтага код алуу' }))

  expect(await screen.findByRole('heading', { level: 1, name: 'Почтаңызды ырастаңыз' })).toBeTruthy()
  expect(screen.getByRole('status').textContent).toBe('anna@example.kg дарегине код жазылган кат жөнөтүлдү.')
  expect(posts('/api/v1/auth/register/code')).toEqual([{ ...registration, language: 'ky' }])
})

// ── Забытый пароль ──────────────────────────────────────────────────────────

test('забытый пароль: почта → письмо → код и новый пароль → вход; сам пароль вход не открывает', async () => {
  server((url) => {
    if (url === '/api/v1/auth/reset/code' || url === '/api/v1/auth/reset') return respond(204)
    return undefined
  })
  open('/reset')

  type('Почта', 'Anna@Example.kg')
  fireEvent.click(screen.getByRole('button', { name: 'Получить код на почту' }))

  // Есть ли такой адрес, сервер не говорит — и страница не утверждает, что письмо ушло
  const code = await screen.findByLabelText(/^Код из письма/)
  expect(screen.getByRole('status').textContent).toBe('Если адрес Anna@Example.kg зарегистрирован, на него отправлено письмо с кодом.')
  expect(posts('/api/v1/auth/reset/code')).toEqual([{ email: 'Anna@Example.kg', language: 'ru' }])
  expect(document.activeElement).toBe(code)

  fireEvent.change(code, { target: { value: '654321' } })
  const password = screen.getByLabelText('Новый пароль') as HTMLInputElement
  // Участнику хватит восьми знаков
  expect(password.minLength).toBe(8)
  fireEvent.change(password, { target: { value: 'brand-new-pass-2' } })
  fireEvent.click(screen.getByRole('button', { name: 'Сменить пароль' }))

  await waitFor(() => expect(screen.getByRole('status').textContent).toBe('Пароль изменён. Теперь войдите.'))
  expect(posts('/api/v1/auth/reset')).toEqual([{ email: 'Anna@Example.kg', code: '654321', newPassword: 'brand-new-pass-2' }])
  // Формы с кнопкой «Сменить пароль» больше нет: фокус не пропал, он на заголовке
  await waitFor(() => expect(document.activeElement).toBe(screen.getByRole('heading', { level: 1, name: 'Новый пароль' })))
  // Смена пароля вход не открывает: человек остаётся на этой странице, и его зовут войти
  expect(window.location.pathname).toBe('/reset')
  expect(screen.getByRole('link', { name: 'Войти' }).getAttribute('href')).toBe('/login')
})

test('забытый пароль, код не подошёл: сказано про письмо; можно указать другую почту', async () => {
  server((url) => {
    if (url === '/api/v1/auth/reset/code') return respond(204)
    if (url === '/api/v1/auth/reset') return respond(422, { code: 'reset.invalid' })
    return undefined
  })
  open('/reset')
  type('Почта', 'anna@example.kg')
  fireEvent.click(screen.getByRole('button', { name: 'Получить код на почту' }))
  type(await screen.findByLabelText(/^Код из письма/).then(() => /^Код из письма/), '000000')
  type('Новый пароль', 'brand-new-pass-2')
  fireEvent.click(screen.getByRole('button', { name: 'Сменить пароль' }))

  expect((await screen.findByRole('alert')).textContent).toBe('Код не подошёл или устарел. Проверьте письмо или попросите новый код.')

  fireEvent.click(screen.getByRole('button', { name: 'Указать другую почту' }))
  expect((await screen.findByLabelText('Почта') as HTMLInputElement).value).toBe('anna@example.kg')
  expect(screen.queryByRole('alert')).toBeNull()
})

test('забытый пароль менеджера (из панели): пароль от 10 знаков, отказ сервера понятен, ссылки ведут в панель', async () => {
  let short = true
  server((url) => {
    if (url === '/api/v1/auth/reset/code') return respond(204)
    if (url === '/api/v1/auth/reset') return short ? respond(422, { code: 'password.staff_too_short' }) : respond(204)
    return undefined
  })
  open('/reset?from=admin')
  expect(screen.getByRole('link', { name: 'Войти' }).getAttribute('href')).toBe('/admin')
  type('Почта', 'manager@example.kg')
  fireEvent.click(screen.getByRole('button', { name: 'Получить код на почту' }))

  const code = await screen.findByLabelText(/^Код из письма/)
  fireEvent.change(code, { target: { value: '654321' } })
  const password = screen.getByLabelText('Новый пароль') as HTMLInputElement
  expect(password.minLength).toBe(10)
  expect(within(password.closest('.field') as HTMLElement).getByText('Не короче 10 знаков.')).toBeTruthy()
  // Страницу могли открыть и без «from=admin»: тогда о длине пароля менеджеру скажет сервер
  fireEvent.change(password, { target: { value: 'short-pw-9' } })
  fireEvent.submit(code.closest('form') as HTMLFormElement)
  expect((await screen.findByRole('alert')).textContent).toBe('Менеджеру нужен пароль не короче 10 знаков.')

  short = false
  fireEvent.change(password, { target: { value: 'long-enough-password-1' } })
  fireEvent.submit(code.closest('form') as HTMLFormElement)

  await waitFor(() => expect(screen.getByRole('status').textContent).toBe('Пароль изменён. Теперь войдите.'))
  expect(screen.getByRole('link', { name: 'Войти' }).getAttribute('href')).toBe('/admin')
})

// ── Анкета, начатая родственником ───────────────────────────────────────────

test('анкета от родственника: почта → письмо → код, пароль и согласие; аккаунт создаётся по почте и коду', async () => {
  let accepted = false
  server((url, options) => {
    if (url === '/api/v1/auth/me') return respond(200, accepted ? participant : nobody)
    if (url === '/api/v1/claims/abc/code') return respond(204)
    if (url === '/api/v1/claims/abc/accept' && options?.method === 'POST') {
      accepted = true
      return respond(204)
    }
    return undefined
  })
  open('/claim/abc')

  // Сначала только почта: пароль и галочки — после письма
  type(await screen.findByLabelText(/^Почта/).then(() => /^Почта/), 'anna@example.kg')
  expect(screen.queryByLabelText('Придумайте пароль')).toBeNull()
  fireEvent.click(screen.getByRole('button', { name: 'Получить код на почту' }))

  const code = await screen.findByLabelText(/^Код из письма/)
  expect(screen.getByRole('status').textContent).toBe('На anna@example.kg отправлено письмо с кодом.')
  expect(posts('/api/v1/claims/abc/code')).toEqual([{ email: 'anna@example.kg', language: 'ru' }])
  // Отказаться от анкеты можно и на этом шаге
  expect(screen.getByRole('button', { name: 'Удалить анкету' })).toBeTruthy()

  fireEvent.change(code, { target: { value: '246810' } })
  type('Придумайте пароль', 'long-password-1')
  fireEvent.click(screen.getByLabelText('Мне есть 18 лет'))
  fireEvent.click(screen.getByLabelText('Я сейчас не в браке'))
  fireEvent.click(screen.getByLabelText('Согласен на анкету'))
  fireEvent.click(screen.getByRole('button', { name: 'Согласен(на), продолжить' }))

  await waitFor(() => expect(window.location.pathname).toBe('/profile/12'))
  expect(posts('/api/v1/claims/abc/accept')).toEqual([
    { email: 'anna@example.kg', emailCode: '246810', password: 'long-password-1', adult: true, notMarried: true, consents: ['PROFILE'] },
  ])
})

test('анкета от родственника, почта уже занята: сказано прямо, шаг кода не открывается', async () => {
  server((url) => (url === '/api/v1/claims/abc/code' ? respond(409, { code: 'email.taken' }) : undefined))
  open('/claim/abc')
  type(await screen.findByLabelText(/^Почта/).then(() => /^Почта/), 'anna@example.kg')
  fireEvent.click(screen.getByRole('button', { name: 'Получить код на почту' }))

  expect((await screen.findByRole('alert')).textContent).toBe('Эта почта уже зарегистрирована. Войдите или смените забытый пароль.')
  expect(screen.queryByLabelText(/^Код из письма/)).toBeNull()
})

test('анкета от родственника, писем по ссылке больше не будет: сказано, что нужна новая ссылка', async () => {
  server((url) => (url === '/api/v1/claims/abc/code' ? respond(429, { code: 'email.too_many' }) : undefined))
  open('/claim/abc')
  type(await screen.findByLabelText(/^Почта/).then(() => /^Почта/), 'anna@example.kg')
  fireEvent.click(screen.getByRole('button', { name: 'Получить код на почту' }))

  expect((await screen.findByRole('alert')).textContent).toBe(
    'По этой ссылке ушло слишком много писем. Попросите менеджера прислать новую ссылку.',
  )
})

test('анкета от родственника, неверный код: ошибка на шаге кода; «Указать другую почту» возвращает к почте', async () => {
  server((url) => {
    if (url === '/api/v1/claims/abc/code') return respond(204)
    if (url === '/api/v1/claims/abc/accept') return respond(422, { code: 'email.code_invalid' })
    return undefined
  })
  open('/claim/abc')
  type(await screen.findByLabelText(/^Почта/).then(() => /^Почта/), 'anna@example.kg')
  fireEvent.click(screen.getByRole('button', { name: 'Получить код на почту' }))
  type(await screen.findByLabelText(/^Код из письма/).then(() => /^Код из письма/), '000000')
  type('Придумайте пароль', 'long-password-1')
  fireEvent.click(screen.getByLabelText('Мне есть 18 лет'))
  fireEvent.click(screen.getByLabelText('Я сейчас не в браке'))
  fireEvent.click(screen.getByLabelText('Согласен на анкету'))
  fireEvent.click(screen.getByRole('button', { name: 'Согласен(на), продолжить' }))

  expect((await screen.findByRole('alert')).textContent).toBe('Код не подошёл или устарел. Проверьте письмо или попросите новый код.')
  expect(window.location.pathname).toBe('/claim/abc')

  fireEvent.click(screen.getByRole('button', { name: 'Указать другую почту' }))
  expect((await screen.findByLabelText(/^Почта/) as HTMLInputElement).value).toBe('anna@example.kg')
  expect(screen.queryByRole('alert')).toBeNull()
  // Нажатой кнопки больше нет: фокус не пропал, он на заголовке страницы
  await waitFor(() => expect(document.activeElement).toBe(screen.getByRole('heading', { level: 1, name: 'Для вас открыли анкету' })))
})
