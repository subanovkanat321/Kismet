import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import App from './App'
import i18n from './i18n'
import { BRAND } from './brandName'

// Сервера в тестах нет: fetch подменён. Каждый тест говорит, что «ответил сервер».
const fetchMock = vi.fn()

function respond(status: number, body?: unknown) {
  return Promise.resolve(new Response(body === undefined ? null : JSON.stringify(body), { status }))
}

const nobody = { id: null, role: null, mustChangePassword: false }
const participant = { id: 7, role: 'PARTICIPANT', mustChangePassword: false }
const consentTexts = [
  { purpose: 'RELIGION', version: 1, textRu: 'Согласен на ответы о религии', textKy: 'Дин жөнүндө жоопторго макулмун' },
  { purpose: 'PROFILE', version: 1, textRu: 'Согласен на анкету', textKy: 'Анкетага макулмун' },
]

/** Открыть сайт по адресу так, как это сделал бы браузер. state — то, что передаёт переход внутри сайта. */
function open(path: string, state?: unknown) {
  window.history.pushState(state === undefined ? {} : { usr: state, key: 'test', idx: 0 }, '', path)
  render(<App />)
}

function requestsTo(url: string, method?: string) {
  return fetchMock.mock.calls.filter(([calledUrl, options]) => calledUrl === url && (!method || options?.method === method))
}

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock)
  // jsdom не умеет прокручивать страницу; сайт прокручивает её наверх при переходе
  vi.stubGlobal('scrollTo', vi.fn())
  fetchMock.mockImplementation((url: string) => {
    if (url === '/api/v1/auth/me') return respond(200, nobody)
    if (url === '/api/v1/consents/texts') return respond(200, consentTexts)
    return respond(404, {})
  })
})

afterEach(async () => {
  cleanup()
  fetchMock.mockReset()
  await i18n.changeLanguage('ru')
})

test('по умолчанию русский, кнопка переключает на киргизский и запоминает выбор', async () => {
  open('/')
  expect(screen.getByRole('heading', { level: 1 }).textContent).toBe('Знакомства для семьи, а не для переписки')
  // Имя кнопки совпадает с надписью на ней; полное название языка — в подсказке
  const russian = screen.getByRole('button', { name: 'Рус' })
  expect(russian.getAttribute('aria-pressed')).toBe('true')
  expect(russian.title).toBe('Русский')

  fireEvent.click(screen.getByRole('button', { name: 'Кыр' }))

  expect(await screen.findByText('Нике үчүн таанышуу')).toBeTruthy()
  const kyrgyz = screen.getByRole('button', { name: 'Кыр' })
  expect(kyrgyz.getAttribute('aria-pressed')).toBe('true')
  expect(kyrgyz.title).toBe('Кыргызча')
  expect(document.documentElement.lang).toBe('ky')
  expect(document.title).toBe(`${BRAND} — Нике үчүн таанышуу`)
  expect(localStorage.getItem('kismet.language')).toBe('ky')
})

test('на главной сказано, что анкеты вымышленные: сайт ещё в разработке', () => {
  open('/')
  expect(screen.getByText('Сайт в разработке. Все анкеты сейчас вымышленные.')).toBeTruthy()
})

test('после удаления аккаунта главная подтверждает, что данные стёрты', () => {
  open('/', { deleted: true })
  expect(screen.getByRole('status').textContent).toBe('Аккаунт удалён. Ваши данные стёрты.')
})

test('несуществующий адрес — страница «не найдено» со ссылкой на главную', () => {
  open('/no-such-page')
  expect(screen.getByRole('heading', { level: 1 }).textContent).toBe('Такой страницы нет')
  expect(screen.getByRole('link', { name: 'На главную' }).getAttribute('href')).toBe('/')
})

test('ошибка входа показывается текстом на выбранном языке, а не кодом', async () => {
  open('/login')
  fetchMock.mockImplementation((url: string) =>
    url === '/api/v1/auth/login' ? respond(429, { code: 'auth.too_many_attempts', retryAfterSeconds: 31 }) : respond(200, nobody),
  )

  // Логин — почта: телефон на странице входа не спрашивают
  expect(screen.queryByLabelText(/Телефон/)).toBeNull()
  fireEvent.change(screen.getByLabelText('Почта'), { target: { value: 'anna@example.kg' } })
  fireEvent.change(screen.getByLabelText('Пароль'), { target: { value: 'wrong-password' } })
  fireEvent.click(screen.getByRole('button', { name: 'Войти' }))

  expect((await screen.findByRole('alert')).textContent).toBe('Слишком много попыток. Подождите 31 с.')
  const [[, options]] = requestsTo('/api/v1/auth/login')
  expect(JSON.parse(options.body)).toEqual({ email: 'anna@example.kg', password: 'wrong-password' })
})

test('кнопка-глаз показывает и снова прячет пароль', () => {
  open('/login')
  const password = screen.getByLabelText('Пароль') as HTMLInputElement
  expect(password.type).toBe('password')

  fireEvent.click(screen.getByRole('button', { name: 'Показать пароль' }))
  expect(password.type).toBe('text')

  fireEvent.click(screen.getByRole('button', { name: 'Скрыть пароль' }))
  expect(password.type).toBe('password')
})

test('регистрация: сначала письмо с кодом, аккаунт — только после кода; согласие уходит оба раза', async () => {
  open('/register')
  let registered = false
  fetchMock.mockImplementation((url: string) => {
    if (url === '/api/v1/auth/register/code') return respond(204)
    if (url === '/api/v1/auth/register') {
      registered = true
      return respond(201, participant)
    }
    if (url === '/api/v1/auth/me') return respond(200, registered ? participant : nobody)
    if (url === '/api/v1/consents/texts') return respond(200, consentTexts)
    if (url === '/api/v1/notifications/unread') return respond(200, { unread: 0 })
    return respond(200, [])
  })

  fireEvent.change(screen.getByLabelText(/Код приглашения/), { target: { value: 'ABCD2345' } })
  fireEvent.change(screen.getByLabelText(/^Почта/), { target: { value: 'anna@example.kg' } })
  fireEvent.change(screen.getByLabelText(/^Телефон/), { target: { value: '0700123456' } })
  fireEvent.change(screen.getByLabelText('Пароль'), { target: { value: 'long-password-1' } })
  fireEvent.click(screen.getByLabelText('Мне есть 18 лет'))
  fireEvent.click(screen.getByLabelText('Я сейчас не в браке'))
  fireEvent.click(await screen.findByLabelText('Согласен на анкету'))
  fireEvent.click(screen.getByRole('button', { name: 'Получить код на почту' }))

  // Письмо ушло, аккаунта ещё нет. Экран сменился на том же адресе: фокус — в поле кода
  expect(await screen.findByRole('heading', { level: 1, name: 'Подтвердите почту' })).toBeTruthy()
  expect(screen.getByRole('status').textContent).toBe('На anna@example.kg отправлено письмо с кодом.')
  const form = {
    inviteCode: 'ABCD2345',
    email: 'anna@example.kg',
    phone: '0700123456',
    password: 'long-password-1',
    forRelative: false,
    adult: true,
    notMarried: true,
    consents: ['PROFILE'],
    // Письмо придёт на том языке, на котором человек читает сайт
    language: 'ru',
  }
  expect(JSON.parse(requestsTo('/api/v1/auth/register/code')[0][1].body)).toEqual(form)
  expect(requestsTo('/api/v1/auth/register')).toHaveLength(0)
  const code = screen.getByLabelText(/^Код из письма/)
  expect(document.activeElement).toBe(code)

  // Код вставлен из письма как есть, с пробелом: лишнее отбросит сервер
  fireEvent.change(code, { target: { value: '123 456' } })
  fireEvent.click(screen.getByRole('button', { name: 'Создать аккаунт' }))

  // Анкеты ещё нет — кабинет сразу говорит, с чего начать
  expect(await screen.findByRole('heading', { name: 'Заполните анкету' })).toBeTruthy()
  expect(window.location.pathname).toBe('/cabinet')
  // С кодом уходит та же самая форма: сервер проверяет её целиком ещё раз
  expect(JSON.parse(requestsTo('/api/v1/auth/register')[0][1].body)).toEqual({ ...form, emailCode: '123 456' })
  expect(requestsTo('/api/v1/auth/register/code')).toHaveLength(1)
})

test('регистрация для родственника меняет вопросы и отправляет forRelative', async () => {
  open('/register')
  fetchMock.mockImplementation((url: string) => {
    if (url === '/api/v1/auth/register/code') return respond(409, { code: 'invite.invalid' })
    if (url === '/api/v1/consents/texts') return respond(200, consentTexts)
    return respond(200, nobody)
  })

  fireEvent.click(screen.getByLabelText('Для родственника'))
  fireEvent.change(screen.getByLabelText(/Код приглашения/), { target: { value: 'ABCD2345' } })
  fireEvent.change(screen.getByLabelText(/^Почта/), { target: { value: 'anna@example.kg' } })
  fireEvent.change(screen.getByLabelText(/^Телефон/), { target: { value: '0700123456' } })
  fireEvent.change(screen.getByLabelText('Пароль'), { target: { value: 'long-password-1' } })
  fireEvent.click(screen.getByLabelText('Моему родственнику есть 18 лет'))
  fireEvent.click(screen.getByLabelText('Мой родственник сейчас не в браке'))
  fireEvent.click(await screen.findByLabelText('Согласен на анкету'))
  fireEvent.click(screen.getByRole('button', { name: 'Получить код на почту' }))

  // Форма не прошла проверку — письма нет, человек остаётся на форме и видит, что не так
  expect((await screen.findByRole('alert')).textContent).toBe('Код приглашения не подходит: его нет, он уже использован или просрочен.')
  expect(screen.getByRole('heading', { level: 1, name: 'Регистрация' })).toBeTruthy()
  const [[, options]] = requestsTo('/api/v1/auth/register/code')
  expect(JSON.parse(options.body)).toMatchObject({ forRelative: true })
})

// Раньше сбой загрузки прятался: галочки согласия не было, а без неё сервер не регистрирует — тупик
test('тексты согласий не загрузились: регистрация говорит об этом и даёт повторить, введённое остаётся', async () => {
  let online = false
  fetchMock.mockImplementation((url: string) => {
    if (url === '/api/v1/consents/texts') return online ? respond(200, consentTexts) : Promise.reject(new TypeError('Failed to fetch'))
    return respond(200, nobody)
  })
  open('/register')

  expect((await screen.findByRole('alert')).textContent).toBe('Нет связи с сервером. Проверьте интернет и попробуйте ещё раз.')
  // Без текста согласия отправлять форму бесполезно
  const submit = screen.getByRole('button', { name: 'Получить код на почту' }) as HTMLButtonElement
  expect(submit.disabled).toBe(true)
  fireEvent.change(screen.getByLabelText(/^Телефон/), { target: { value: '0700123456' } })

  online = true
  fireEvent.click(screen.getByRole('button', { name: 'Повторить' }))

  expect(await screen.findByLabelText('Согласен на анкету')).toBeTruthy()
  expect(screen.queryByRole('alert')).toBeNull()
  expect(screen.queryByRole('button', { name: 'Повторить' })).toBeNull()
  expect(submit.disabled).toBe(false)
  expect((screen.getByLabelText(/^Телефон/) as HTMLInputElement).value).toBe('0700123456')
})

// Ссылка одноразовая: из-за сбоя связи человек не должен решить, что она пропала
test('ссылка на анкету: сбой связи — не «ссылка не работает», а ошибка и «Повторить»', async () => {
  let online = false
  fetchMock.mockImplementation((url: string) => {
    if (url === '/api/v1/claims/abc') {
      if (!online) return Promise.reject(new TypeError('Failed to fetch'))
      return respond(200, { profileNumber: 12, expiresAt: '2099-01-01T00:00:00Z' })
    }
    if (url === '/api/v1/consents/texts') return respond(200, consentTexts)
    return respond(200, nobody)
  })
  open('/claim/abc')

  expect((await screen.findByRole('alert')).textContent).toBe('Нет связи с сервером. Проверьте интернет и попробуйте ещё раз.')
  expect(screen.queryByText('Ссылка не работает: она устарела или уже использована.')).toBeNull()

  online = true
  fireEvent.click(screen.getByRole('button', { name: 'Повторить' }))

  // Ссылка работает: человека просят назвать почту, которая станет его логином
  expect(await screen.findByRole('button', { name: 'Получить код на почту' })).toBeTruthy()
  expect(screen.getByText(/анкету №12/)).toBeTruthy()
  expect(screen.queryByRole('alert')).toBeNull()
})

test('ссылка на анкету, которую сервер не знает: сказано, что она не работает, повторять нечего', async () => {
  fetchMock.mockImplementation((url: string) => {
    if (url === '/api/v1/claims/abc') return respond(404, { code: 'claim.invalid' })
    if (url === '/api/v1/consents/texts') return respond(200, consentTexts)
    return respond(200, nobody)
  })
  open('/claim/abc')

  expect(await screen.findByText('Ссылка не работает: она устарела или уже использована.')).toBeTruthy()
  expect(screen.queryByRole('button', { name: 'Повторить' })).toBeNull()
  expect(screen.getByRole('link', { name: 'На главную' }).getAttribute('href')).toBe('/')
})

test('кабинет без входа не открывается: человек попадает на страницу входа', async () => {
  open('/cabinet')
  expect(await screen.findByRole('heading', { name: 'Вход' })).toBeTruthy()
  expect(window.location.pathname).toBe('/login')
})

test('согласие отзывается только после подтверждения в своём окне', async () => {
  let given = ['PROFILE', 'RELIGION']
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    if (url === '/api/v1/auth/me') return respond(200, participant)
    if (url === '/api/v1/consents/texts') return respond(200, consentTexts)
    if (url === '/api/v1/consents') return respond(200, given.map((purpose) => ({ purpose })))
    if (url === '/api/v1/notifications/unread') return respond(200, { unread: 2 })
    if (url === '/api/v1/consents/RELIGION' && options?.method === 'DELETE') {
      given = ['PROFILE']
      return respond(204)
    }
    return respond(200, [])
  })
  open('/settings')

  // Обязательное согласие стоит первым, как бы ни ответил сервер
  const items = await screen.findAllByRole('listitem')
  const consents = items.filter((item) => within(item).queryByText(/Согласен на/))
  expect(consents.map((item) => within(item).getByRole('strong').textContent)).toEqual(['Анкета и подбор', 'Ответы о религии'])

  const religion = consents[1]
  fireEvent.click(within(religion).getByRole('button', { name: 'Отозвать' }))
  let dialog = await screen.findByRole('dialog')
  expect(within(dialog).getByRole('heading').textContent).toBe('Отозвать согласие «Ответы о религии»?')
  fireEvent.click(within(dialog).getByRole('button', { name: 'Отмена' }))
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
  expect(requestsTo('/api/v1/consents/RELIGION', 'DELETE')).toHaveLength(0)

  fireEvent.click(within(religion).getByRole('button', { name: 'Отозвать' }))
  dialog = await screen.findByRole('dialog')
  fireEvent.click(within(dialog).getByRole('button', { name: 'Отозвать' }))
  await waitFor(() => expect(requestsTo('/api/v1/consents/RELIGION', 'DELETE')).toHaveLength(1))
  expect(await within(religion).findByText('Не дано')).toBeTruthy()
})

// ── Пауза ────────────────────────────────────────────────────────────────────

const myProfile = (more: Record<string, unknown> = {}) => ({
  id: 5,
  status: 'APPROVED',
  returnReason: null,
  hidden: false,
  access: 'OWNER',
  claimed: true,
  claimExpiresAt: null,
  edits: null,
  fields: {},
  ...more,
})

function settingsWith(profiles: unknown[], onPause?: (hidden: boolean) => Promise<Response>) {
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    if (url === '/api/v1/auth/me') return respond(200, participant)
    if (url === '/api/v1/consents/texts') return respond(200, consentTexts)
    if (url === '/api/v1/consents') return respond(200, [{ purpose: 'PROFILE' }])
    if (url === '/api/v1/notifications/unread') return respond(200, { unread: 0 })
    if (url === '/api/v1/profiles') return respond(200, profiles)
    if (url === '/api/v1/profiles/5/hidden' && options?.method === 'PUT' && onPause) {
      return onPause((JSON.parse(options.body as string) as { hidden: boolean }).hidden)
    }
    return respond(200, [])
  })
  open('/settings')
}

test('пауза в настройках: одобренную анкету можно скрыть и вернуть, человеку сказано, что это значит', async () => {
  settingsWith([myProfile()], (hidden) => respond(200, myProfile({ hidden })))

  const pause = within(await screen.findByRole('region', { name: 'Пауза' }))
  // До нажатия сказано, что будет: не предлагают ни вас, ни вам — и ничего не стирается
  expect(pause.getByText(/вас перестанут предлагать другим, и вам тоже никого не предложат/)).toBeTruthy()
  fireEvent.click(pause.getByRole('button', { name: 'Временно скрыть анкету' }))

  expect(await pause.findByRole('button', { name: 'Снова показывать анкету' })).toBeTruthy()
  expect(pause.getByText('Анкета скрыта: вас никому не предлагают.')).toBeTruthy()
  expect(requestsTo('/api/v1/profiles/5/hidden', 'PUT').map(([, options]) => JSON.parse(options.body))).toEqual([{ hidden: true }])

  fireEvent.click(pause.getByRole('button', { name: 'Снова показывать анкету' }))
  expect(await pause.findByRole('button', { name: 'Временно скрыть анкету' })).toBeTruthy()
  expect(requestsTo('/api/v1/profiles/5/hidden', 'PUT').map(([, options]) => JSON.parse(options.body))).toEqual([{ hidden: true }, { hidden: false }])
})

test('пауза: анкету на проверке скрыть нельзя — кнопки нет, причина названа; отказ сервера показан', async () => {
  settingsWith([myProfile({ status: 'SUBMITTED' })])
  const pause = within(await screen.findByRole('region', { name: 'Пауза' }))
  expect(pause.getByText('Скрыть можно анкету, которую одобрил менеджер.')).toBeTruthy()
  expect(pause.queryByRole('button')).toBeNull()
  cleanup()

  settingsWith([myProfile()], () => respond(409, { code: 'profile.not_active' }))
  const again = within(await screen.findByRole('region', { name: 'Пауза' }))
  fireEvent.click(again.getByRole('button', { name: 'Временно скрыть анкету' }))
  expect((await again.findByRole('alert')).textContent).toBe('Ваша анкета ещё не одобрена или скрыта.')
  // Анкета не скрылась — кнопка прежняя
  expect(again.getByRole('button', { name: 'Временно скрыть анкету' })).toBeTruthy()
})

/** Список анкет запрошен, и ответ успел дойти до экрана: только после этого «раздела нет» что-то значит. */
async function profilesShown() {
  await waitFor(() => expect(requestsTo('/api/v1/profiles', 'GET').length).toBeGreaterThan(0))
  await act(() => new Promise<void>((done) => setTimeout(done, 20)))
}

test('пауза — только для хозяина анкеты: у родственника и у человека без анкеты раздела нет', async () => {
  settingsWith([myProfile({ access: 'REPRESENTATIVE_EDIT' })])
  await screen.findByRole('heading', { level: 2, name: 'Мои согласия' })
  await profilesShown()
  expect(screen.queryByRole('region', { name: 'Пауза' })).toBeNull()
  cleanup()
  fetchMock.mockClear()

  settingsWith([])
  await screen.findByRole('heading', { level: 2, name: 'Мои согласия' })
  await profilesShown()
  expect(screen.queryByRole('region', { name: 'Пауза' })).toBeNull()
})

test('число непрочитанных сообщений видно в меню', async () => {
  fetchMock.mockImplementation((url: string) => {
    if (url === '/api/v1/auth/me') return respond(200, participant)
    if (url === '/api/v1/notifications/unread') return respond(200, { unread: 2 })
    if (url === '/api/v1/consents/texts') return respond(200, consentTexts)
    return respond(200, [])
  })
  open('/settings')
  // Ссылок две: в верхнем меню и в нижней панели на телефоне — число должно быть на обеих
  await waitFor(() => {
    const links = screen.getAllByRole('link', { name: /Сообщения/ })
    expect(links).toHaveLength(2)
    for (const link of links) expect(link.textContent).toContain('2')
  })
})
