import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import App from './App'
import i18n from './i18n'

// Экраны одобренной анкеты: «день изменений», пауза подбора, согласие на анкету, пара после сватовства.
// Сервера нет: fetch подменён, каждый тест сам говорит, что «ответил сервер».
const fetchMock = vi.fn()

function respond(status: number, body?: unknown) {
  return Promise.resolve(new Response(body === undefined ? null : JSON.stringify(body), { status }))
}

const participant = { id: 7, role: 'PARTICIPANT', mustChangePassword: false }
type Routes = (url: string, options?: RequestInit) => Promise<Response> | undefined

/** Общие ответы для вошедшего участника; routes отвечает на то, что важно тесту. */
function server(routes: Routes) {
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    const own = routes(url, options)
    if (own) return own
    if (url === '/api/v1/auth/me') return respond(200, participant)
    if (url === '/api/v1/notifications/unread') return respond(200, { unread: 0 })
    return respond(200, [])
  })
}

function open(path: string) {
  window.history.pushState({}, '', path)
  render(<App />)
}

/** Перейти по адресу внутри уже открытого сайта — как кнопкой «назад» или ссылкой. */
function go(path: string) {
  act(() => {
    window.history.pushState({}, '', path)
    window.dispatchEvent(new PopStateEvent('popstate'))
  })
}

function requestsTo(url: string, method: string) {
  return fetchMock.mock.calls.filter(([calledUrl, options]) => calledUrl === url && options?.method === method)
}

const question = {
  id: 22,
  section: 'CHARACTER',
  kind: 'SCALE5',
  textRu: 'Я легко прощаю обиды',
  textKy: 'Таарынычты оңой кечирем',
  asksImportance: false,
  options: [],
}

function testView(edits: unknown) {
  return {
    items: [{ question, answer: { value: 2, importance: null } }],
    total: 1,
    answered: 1,
    religionConsentNeeded: false,
    ownerOnlyHidden: false,
    edits,
  }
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

test('одобренная анкета: первое изменение ответа за день спрашивает, прежде чем скрыть кандидатов', async () => {
  let changed = false
  server((url, options) => {
    if (url === '/api/v1/profiles/5/answers/22' && options?.method === 'PUT') {
      changed = true
      return respond(204)
    }
    if (url === '/api/v1/profiles/5/questions') return respond(200, testView({ pending: changed, left: changed ? 3 : 4, availableAt: null }))
    return undefined
  })
  open('/profile/5/test')

  expect(await screen.findByText(/Таких дней осталось: 4 из 5 за 30 дней/)).toBeTruthy()
  fireEvent.click(screen.getAllByRole('radio')[4])
  let dialog = await screen.findByRole('dialog')
  expect(within(dialog).getByRole('heading').textContent).toBe('Изменить и скрыть кандидатов до утра?')
  fireEvent.click(within(dialog).getByRole('button', { name: 'Отмена' }))
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
  // Отказался — ответ не отправлен, на экране прежний выбор
  expect(requestsTo('/api/v1/profiles/5/answers/22', 'PUT')).toHaveLength(0)
  expect((screen.getAllByRole('radio')[1] as HTMLInputElement).checked).toBe(true)

  fireEvent.click(screen.getAllByRole('radio')[4])
  dialog = await screen.findByRole('dialog')
  fireEvent.click(within(dialog).getByRole('button', { name: 'Изменить' }))

  await waitFor(() => expect(requestsTo('/api/v1/profiles/5/answers/22', 'PUT')).toHaveLength(1))
  expect(JSON.parse(requestsTo('/api/v1/profiles/5/answers/22', 'PUT')[0][1].body)).toEqual({ value: 5, importance: null })
  expect(await screen.findByText(/Сегодня вы уже меняли ответы или пожелания/)).toBeTruthy()
})

test('дни изменений кончились: ответы теста закрыты, сказано, когда снова можно менять', async () => {
  server((url) =>
    url === '/api/v1/profiles/5/questions'
      ? respond(200, testView({ pending: false, left: 0, availableAt: '2027-02-03T10:00:00Z' }))
      : undefined,
  )
  open('/profile/5/test')

  expect(await screen.findByText(/Снова менять их можно будет с 3 февраля/)).toBeTruthy()
  for (const radio of screen.getAllByRole('radio')) expect((radio as HTMLInputElement).disabled).toBe(true)
})

test('ответ не сохранился — ошибка стоит у самого вопроса, а выбор возвращается к сохранённому', async () => {
  server((url, options) => {
    if (url === '/api/v1/profiles/5/answers/22' && options?.method === 'PUT') {
      return respond(409, { code: 'changes.limit', availableAt: '2027-02-03T10:00:00Z' })
    }
    if (url === '/api/v1/profiles/5/questions') return respond(200, testView(null))
    return undefined
  })
  open('/profile/5/test')

  fireEvent.click((await screen.findAllByRole('radio'))[4])

  const alert = await screen.findByRole('alert')
  expect(alert.textContent).toMatch(/Снова менять их можно будет с 3 февраля/)
  expect(alert.closest('article')?.textContent).toContain('Я легко прощаю обиды')
  expect((screen.getAllByRole('radio')[1] as HTMLInputElement).checked).toBe(true)
})

test('пока подбор пересчитывается, вместо кандидатов — объяснение, а кабинет к ним не зовёт', async () => {
  const profile = {
    id: 5,
    status: 'APPROVED',
    hidden: false,
    returnReason: null,
    access: 'OWNER',
    claimed: true,
    claimExpiresAt: null,
    edits: { pending: true, left: 3, availableAt: null },
    fields: { name: 'Айбек' },
  }
  server((url) => {
    if (url === '/api/v1/candidates') {
      return respond(200, { state: 'UPDATING', gate: { open: true, men: 40, women: 40, needed: 30 }, candidates: [] })
    }
    if (url === '/api/v1/profiles') return respond(200, [profile])
    if (url === '/api/v1/profiles/5/questions') return respond(200, testView(profile.edits))
    return undefined
  })
  open('/candidates')
  expect(await screen.findByText(/Подбор пересчитывается ночью: кандидаты появятся завтра утром/)).toBeTruthy()
  cleanup()

  open('/cabinet')
  expect(await screen.findByRole('heading', { name: 'Подбор обновляется' })).toBeTruthy()
  expect(screen.queryByRole('link', { name: /Смотреть кандидатов/ })).toBeNull()
})

// Человек только что зарегистрировался и нажал «Кандидаты» в меню. Раньше сервер отвечал «не найдено»,
// и страница показывала красную ошибку «Анкета не найдена»
test('анкеты ещё нет: вместо ошибки — объяснение и кнопка в кабинет', async () => {
  server((url) => {
    if (url === '/api/v1/candidates') {
      return respond(200, { state: 'NO_PROFILE', gate: { open: false, men: 0, women: 0, needed: 30 }, candidates: [] })
    }
    return undefined
  })
  open('/candidates')
  expect(await screen.findByText(/У вас пока нет анкеты/)).toBeTruthy()
  expect(screen.getByRole('link', { name: 'Перейти в кабинет' }).getAttribute('href')).toBe('/cabinet')
  expect(screen.queryByRole('alert')).toBeNull()

  await act(() => i18n.changeLanguage('ky'))
  expect(screen.getByText(/Сизде азырынча анкета жок/)).toBeTruthy()
  expect(screen.getByRole('link', { name: 'Кабинетке өтүү' })).toBeTruthy()
})

// Тест со всеми вопросами на двух языках — самый тяжёлый ответ сервера. Раньше его запрашивала
// каждая карточка: пять кандидатов — пять одинаковых запросов
test('кандидаты и пары: вопросы теста запрашиваются один раз на страницу, а не на каждую карточку', async () => {
  const match = { percent: 82, similar: [{ section: 'CHARACTER', questionId: 22, item: null }], different: [], talkAbout: [], redFlags: [] }
  const candidates = [12, 13, 14].map((number) => ({
    profile: { number, sex: 'FEMALE', age: 27, heightCm: 165, preferredLanguage: number === 12 ? 'RUSSIAN' : 'KYRGYZ' },
    match,
  }))
  const pairs = [12, 13].map((otherNumber) => ({
    id: otherNumber,
    stage: 'MUTUAL',
    otherNumber,
    other: null,
    photoIds: [],
    match,
    phone: null,
    companionPhone: null,
    askMet: false,
    myMetAnswer: null,
    decideBy: '2099-01-05T10:00:00Z',
    agreed: false,
    helpAsked: false,
    engagedByMe: false,
    engagedByOther: false,
  }))
  server((url) => {
    if (url === '/api/v1/candidates') {
      return respond(200, { state: 'READY', gate: { open: true, men: 40, women: 40, needed: 30 }, candidates })
    }
    if (url === '/api/v1/interests') return respond(200, { pending: [], limit: 5 })
    if (url === '/api/v1/pairs') return respond(200, pairs)
    if (url === '/api/v1/profiles') return respond(200, [{ id: 5 }])
    if (url === '/api/v1/profiles/5/questions') return respond(200, testView(null))
    return undefined
  })

  open('/candidates')
  // Тему каждой из трёх карточек называет текст вопроса — значит, ответ дошёл до всех
  await waitFor(() => expect(screen.getAllByText('Я легко прощаю обиды')).toHaveLength(3))
  expect(requestsTo('/api/v1/profiles/5/questions', 'GET')).toHaveLength(1)
  // На карточке видно, на каком языке кандидату удобнее общаться
  const spoken = screen.getAllByText('Удобнее общаться').map((label) => label.parentElement?.textContent)
  expect(spoken).toEqual(['Удобнее общатьсяРусский', 'Удобнее общатьсяКыргызский', 'Удобнее общатьсяКыргызский'])
  cleanup()
  fetchMock.mockClear()

  open('/pairs')
  await waitFor(() => expect(screen.getAllByText('Я легко прощаю обиды')).toHaveLength(2))
  expect(requestsTo('/api/v1/profiles/5/questions', 'GET')).toHaveLength(1)
})

test('согласие на анкету отозвано — кабинет предлагает дать его и создаёт анкету', async () => {
  let consent = false
  server((url, options) => {
    if (url === '/api/v1/consents/PROFILE' && options?.method === 'PUT') {
      consent = true
      return respond(204)
    }
    if (url === '/api/v1/profiles' && options?.method === 'POST') {
      return consent ? respond(201, { id: 9 }) : respond(409, { code: 'consent.profile_required' })
    }
    return undefined
  })
  open('/cabinet')

  fireEvent.click(await screen.findByRole('button', { name: /Начать анкету/ }))
  expect(await screen.findByText(/Чтобы создать анкету, нужно согласие «Анкета и подбор»/)).toBeTruthy()
  fireEvent.click(screen.getByRole('button', { name: 'Согласиться' }))

  await waitFor(() => expect(window.location.pathname).toBe('/profile/9'))
  expect(requestsTo('/api/v1/consents/PROFILE', 'PUT')).toHaveLength(1)
  expect(requestsTo('/api/v1/profiles', 'POST')).toHaveLength(2)
})

test('после сватовства пару закрывает кнопка «Мы расстались» — и только после подтверждения', async () => {
  const pair = {
    id: 3,
    stage: 'ENGAGED',
    otherNumber: 12,
    // После сватовства сервер не отдаёт ни имени, ни фото, ни телефона
    other: null,
    photoIds: [],
    match: null,
    phone: null,
    companionPhone: null,
    askMet: false,
    myMetAnswer: null,
    decideBy: null,
    agreed: false,
    helpAsked: false,
    engagedByMe: false,
    engagedByOther: false,
  }
  let stopped = false
  server((url, options) => {
    if (url === '/api/v1/pairs/3/stop' && options?.method === 'POST') {
      stopped = true
      return respond(204)
    }
    if (url === '/api/v1/pairs') return respond(200, [stopped ? { ...pair, stage: 'CLOSED' } : pair])
    return undefined
  })
  open('/pairs')

  expect(await screen.findByRole('heading', { name: 'Анкета №12' })).toBeTruthy()
  // Обычной кнопки «Остановить» у сватовства нет
  expect(screen.queryByRole('button', { name: 'Остановить' })).toBeNull()
  fireEvent.click(screen.getByRole('button', { name: 'Мы расстались' }))
  const dialog = await screen.findByRole('dialog')
  expect(within(dialog).getByRole('heading').textContent).toBe('Сватовство не состоялось?')
  fireEvent.click(within(dialog).getByRole('button', { name: 'Мы расстались' }))

  await waitFor(() => expect(requestsTo('/api/v1/pairs/3/stop', 'POST')).toHaveLength(1))
  expect((await screen.findByRole('status')).textContent).toMatch(/Чтобы вернуться в подбор, откройте анкету/)
})

test('долгое ожидание после ошибок входа названо в минутах', async () => {
  fetchMock.mockImplementation((url: string) =>
    url === '/api/v1/auth/login'
      ? respond(429, { code: 'auth.too_many_attempts', retryAfterSeconds: 900 })
      : respond(200, { id: null, role: null, mustChangePassword: false }),
  )
  open('/login')

  fireEvent.change(screen.getByLabelText('Почта'), { target: { value: 'anna@example.kg' } })
  fireEvent.change(screen.getByLabelText('Пароль'), { target: { value: 'wrong-password' } })
  fireEvent.click(screen.getByRole('button', { name: 'Войти' }))

  expect((await screen.findByRole('alert')).textContent).toBe('Слишком много попыток. Подождите 15 мин.')
})

// Страницы анкеты, теста и фото загружаются по номеру из адреса. Если номер сменился, а страница
// осталась той же, на экране были бы данные прежней анкеты под адресом новой
test('номер анкеты в адресе сменился на той же странице — страница загружается заново', async () => {
  const profileOf = (id: number, name: string) => ({
    id,
    status: 'DRAFT',
    hidden: false,
    returnReason: null,
    access: 'OWNER',
    claimed: true,
    claimExpiresAt: null,
    edits: null,
    fields: { name },
  })
  const testOf = (textRu: string) => ({ ...testView(null), items: [{ question: { ...question, textRu }, answer: null }] })
  server((url) => {
    if (url === '/api/v1/profiles/5') return respond(200, profileOf(5, 'Айбек'))
    if (url === '/api/v1/profiles/6') return respond(200, profileOf(6, 'Бакыт'))
    if (url === '/api/v1/profiles/5/questions') return respond(200, testOf('Вопрос пятой анкеты'))
    if (url === '/api/v1/profiles/6/questions') return respond(200, testOf('Вопрос шестой анкеты'))
    if (url === '/api/v1/profiles/5/photos') return respond(200, [{ id: 1, selfie: false, present: true }])
    if (url === '/api/v1/profiles/6/photos') return respond(200, [])
    return undefined
  })

  open('/profile/5')
  expect(await screen.findByRole('heading', { level: 1, name: 'Анкета №5' })).toBeTruthy()
  go('/profile/6')
  expect(await screen.findByRole('heading', { level: 1, name: 'Анкета №6' })).toBeTruthy()
  expect((screen.getByLabelText('Имя') as HTMLInputElement).value).toBe('Бакыт')

  go('/profile/5/test')
  expect(await screen.findByText('Вопрос пятой анкеты')).toBeTruthy()
  go('/profile/6/test')
  expect(await screen.findByText('Вопрос шестой анкеты')).toBeTruthy()
  expect(screen.queryByText('Вопрос пятой анкеты')).toBeNull()

  go('/profile/5/photos')
  expect(await screen.findByRole('img', { name: 'Ваше фото 1' })).toBeTruthy()
  go('/profile/6/photos')
  await waitFor(() => expect(screen.queryByRole('img', { name: 'Ваше фото 1' })).toBeNull())
  expect(requestsTo('/api/v1/profiles/6/photos', 'GET')).toHaveLength(1)
})
