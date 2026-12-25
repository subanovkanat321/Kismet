import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import i18next from 'i18next'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { BRAND } from '../brandName'

// Сайт открывают с уже выбранным киргизским языком. Словарь киргизского — отдельный файл, поэтому
// каждому тесту нужен «свежий» сайт: модули загружаются заново (vi.resetModules), как при открытии вкладки.
const fetchMock = vi.fn()

beforeEach(() => {
  localStorage.setItem('kismet.language', 'ky')
  vi.resetModules()
  // Сама библиотека i18next у всех тестов файла одна (vi.resetModules её не трогает). Следим, на
  // что «сайт» этого теста подписался, — чтобы после теста его подписку снять (afterEach)
  vi.spyOn(i18next, 'on')
  vi.stubGlobal('fetch', fetchMock)
  vi.stubGlobal('scrollTo', vi.fn())
  fetchMock.mockImplementation(() =>
    Promise.resolve(new Response(JSON.stringify({ id: null, role: null, mustChangePassword: false }), { status: 200 })),
  )
})

afterEach(() => {
  cleanup()
  vi.useRealTimers()
  vi.doUnmock('./ky')
  // «Сайт» прошлого теста запоминал язык в хранилище браузера (rememberLanguage в index.ts).
  // Останься его подписка — он записал бы язык и за сайт следующего теста, который язык не выбирал
  for (const [event, listener] of vi.mocked(i18next.on).mock.calls) {
    if (event === 'languageChanged' && typeof listener === 'function' && listener.name === 'rememberLanguage') i18next.off(event, listener)
  }
  vi.restoreAllMocks()
  fetchMock.mockReset()
  localStorage.clear()
  window.history.pushState({}, '', '/')
})

// «Язык не выбирали» отличается от «выбрали русский» одним: в браузере нет записи о языке. Появись
// она сама при первом открытии сайта, новый браузер переписывал бы язык аккаунта своим русским
// (session.tsx) — и письмо человеку, который выбрал киргизский на телефоне, пришло бы по-русски
test('сайт открыли впервые: язык по умолчанию выбранным не считается и не запоминается; сменили язык — запоминается', async () => {
  localStorage.clear()
  const { default: i18n, ready, languageChosenHere, switchLanguage } = await import('./index')
  await ready
  // О языке i18next может сообщить и после готовности — даём ему на это время
  await act(async () => new Promise((done) => setTimeout(done, 20)))

  expect(i18n.language).toBe('ru')
  expect(localStorage.getItem('kismet.language')).toBeNull()
  expect(languageChosenHere()).toBe(false)

  expect(await switchLanguage('ky')).toBe(true)
  expect(localStorage.getItem('kismet.language')).toBe('ky')
  expect(languageChosenHere()).toBe(true)
})

test('в браузере записан язык, которого сайт не знает: это не выбор, сайт открывается по-русски', async () => {
  localStorage.setItem('kismet.language', 'en')
  const { default: i18n, ready, languageChosenHere } = await import('./index')
  await ready

  expect(i18n.language).toBe('ru')
  expect(languageChosenHere()).toBe(false)
})

test('хранилище в браузере запрещено: язык, сменённый в этой вкладке, всё равно считается выбранным', async () => {
  const forbidden = () => {
    throw new DOMException('The operation is insecure.', 'SecurityError')
  }
  vi.spyOn(Storage.prototype, 'getItem').mockImplementation(forbidden)
  vi.spyOn(Storage.prototype, 'setItem').mockImplementation(forbidden)
  const { ready, languageChosenHere, switchLanguage } = await import('./index')
  await ready
  await act(async () => new Promise((done) => setTimeout(done, 20)))
  expect(languageChosenHere()).toBe(false)

  expect(await switchLanguage('ky')).toBe(true)

  expect(languageChosenHere()).toBe(true)
})

// Новый браузер берёт язык из аккаунта. Словарь при этом может не скачаться — тогда сайт остаётся
// русским, но язык аккаунта не трогает: человек его выбрал на другом устройстве
test('язык в браузере не выбирали, в аккаунте киргизский, а словарь не скачался: сайт остаётся русским и язык аккаунта не переписывает', async () => {
  localStorage.clear()
  vi.doMock('./ky', () => {
    throw new Error('нет связи')
  })
  fetchMock.mockImplementation((url: string) => {
    const body =
      url === '/api/v1/auth/me'
        ? { id: 7, role: 'PARTICIPANT', mustChangePassword: false, language: 'ky' }
        : url === '/api/v1/notifications/unread'
          ? { unread: 0 }
          : []
    return Promise.resolve(new Response(JSON.stringify(body), { status: 200 }))
  })
  const { default: i18n, ready, languageChosenHere } = await import('./index')
  const { default: App } = await import('../App')
  await ready
  window.history.pushState({}, '', '/settings')
  render(<App />)

  expect(await screen.findByRole('heading', { level: 1, name: 'Настройки' })).toBeTruthy()
  await act(async () => new Promise((done) => setTimeout(done, 50)))
  expect(i18n.t('login.title')).toBe('Вход')
  expect(languageChosenHere()).toBe(false)
  const written = fetchMock.mock.calls.filter(([url, options]) => url === '/api/v1/auth/language' && options?.method === 'PUT')
  expect(written).toEqual([])
})

// В режиме «инкогнито» некоторые браузеры запрещают хранилище: любое обращение к нему — ошибка
test('хранилище в браузере запрещено: сайт открывается на языке по умолчанию, а не падает', async () => {
  vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
    throw new DOMException('The operation is insecure.', 'SecurityError')
  })
  const { default: i18n, ready } = await import('./index')
  await ready

  expect(i18n.language).toBe('ru')
  expect(i18n.t('login.title')).toBe('Вход')
})

test('киргизский словарь не скачался: сайт открывается по-русски, а выбор языка не теряется', async () => {
  vi.doMock('./ky', () => {
    throw new Error('нет связи')
  })
  const { default: i18n, messages, ready } = await import('./index')
  await ready

  expect(i18n.t('login.title')).toBe('Вход')
  // Тексты ошибок берутся из словаря напрямую — и тоже русские, а не пустые
  expect(messages(i18n.language).errors.unknown).toBe('Что-то пошло не так. Попробуйте ещё раз.')
  // Текст на странице русский — так она и названа
  expect(document.documentElement.lang).toBe('ru')
  // При следующем открытии сайт снова попробует киргизский
  expect(localStorage.getItem('kismet.language')).toBe('ky')
})

// Связь не пропала, а зависла: запрос ушёл, ответа нет. До словаря сайт ничего не рисует —
// без срока ожидания человек смотрел бы на белый лист, пока браузер сам не сдастся
test('киргизский словарь завис в пути: через десять секунд сайт открывается по-русски, выбор языка не теряется', async () => {
  vi.doMock('./ky', () => new Promise(() => undefined))
  // Часы теста — только для таймеров: «прошло десять секунд» без ожидания
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
  const { default: i18n, ready } = await import('./index')
  let opened = false
  void ready.then(() => (opened = true))

  await vi.advanceTimersByTimeAsync(9_000)
  expect(opened).toBe(false)
  await vi.advanceTimersByTimeAsync(1_500)
  await ready

  expect(opened).toBe(true)
  expect(i18n.t('login.title')).toBe('Вход')
  expect(document.documentElement.lang).toBe('ru')
  expect(localStorage.getItem('kismet.language')).toBe('ky')
})

// Без связи киргизский словарь не скачивается ни при открытии сайта, ни по нажатию. Кнопки языка
// не должны при этом показывать «выбран киргизский» над русским текстом, а следующее нажатие
// должно пробовать заново — без перезагрузки сайта
test('киргизский словарь не скачался: выбранным показан русский; связь вернулась — «Кыр» скачивает словарь и меняет язык', async () => {
  vi.doMock('./ky', () => {
    throw new Error('нет связи')
  })
  const { default: i18n, ready, switchLanguage } = await import('./index')
  const { LanguageSwitch } = await import('../ui')
  await ready
  render(<LanguageSwitch />)
  const pressed = (name: string) => screen.getByRole('button', { name }).getAttribute('aria-pressed')
  expect([pressed('Рус'), pressed('Кыр')]).toEqual(['true', 'false'])

  // Связи всё ещё нет: язык прежний, о неудаче сказано на обоих языках
  fireEvent.click(screen.getByRole('button', { name: 'Кыр' }))
  const note = await screen.findByRole('alert')
  expect(note.textContent).toContain('Тил жүктөлгөн жок')
  expect(note.textContent).toContain('Не удалось загрузить язык')
  // Нажать ещё раз помогает не всегда (сайт мог обновиться) — записка говорит, что делать тогда
  expect(note.textContent).toContain('обновите страницу')
  expect(note.textContent).toContain('баракты жаңыртыңыз')
  expect([pressed('Рус'), pressed('Кыр')]).toEqual(['true', 'false'])
  expect(i18n.t('login.title')).toBe('Вход')
  expect(await switchLanguage('ky')).toBe(false)

  // Связь вернулась: то же нажатие теперь скачивает словарь, записка исчезает
  vi.doUnmock('./ky')
  fireEvent.click(screen.getByRole('button', { name: 'Кыр' }))
  await waitFor(() => expect([pressed('Рус'), pressed('Кыр')]).toEqual(['false', 'true']))
  expect(screen.queryByRole('alert')).toBeNull()
  expect(i18n.t('login.title')).toBe('Кирүү')
  expect(document.documentElement.lang).toBe('ky')
  // Словарь запрашивался несколько раз, а файл шрифта с буквами ң, ө, ү заказан один раз
  expect(document.head.querySelectorAll('link[rel="preload"][as="font"]')).toHaveLength(1)
})

// Записка лежит поверх страницы. Человек мог решить остаться на русском — тогда она уходит сама
test('записка «язык не загрузился» сама исчезает через десять секунд', async () => {
  vi.doMock('./ky', () => {
    throw new Error('нет связи')
  })
  const { ready } = await import('./index')
  const { LanguageSwitch } = await import('../ui')
  await ready
  render(<LanguageSwitch />)
  // Часы теста — только для таймеров: «прошло десять секунд» без ожидания
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })

  fireEvent.click(screen.getByRole('button', { name: 'Кыр' }))
  await vi.waitFor(() => expect(screen.queryByRole('alert')).not.toBeNull())

  await act(() => vi.advanceTimersByTimeAsync(9_000))
  expect(screen.queryByRole('alert')).not.toBeNull()
  await act(() => vi.advanceTimersByTimeAsync(1_500))
  expect(screen.queryByRole('alert')).toBeNull()
})

// Словарь идёт долго, человек передумал и нажал «Рус». Раньше страница всё равно становилась
// киргизской, когда словарь доходил: действовало первое нажатие, а не последнее
test('«Кыр», а следом «Рус», пока словарь в пути: страница остаётся русской, запомнен русский', async () => {
  localStorage.setItem('kismet.language', 'ru')
  let arrive: () => void = () => undefined
  const arrived = new Promise<void>((resolve) => (arrive = resolve))
  const real = await vi.importActual<typeof import('./ky')>('./ky')
  vi.doMock('./ky', async () => {
    await arrived
    return real
  })
  const { default: i18n, ready } = await import('./index')
  const { LanguageSwitch } = await import('../ui')
  await ready
  render(<LanguageSwitch />)
  const pressed = (name: string) => screen.getByRole('button', { name }).getAttribute('aria-pressed')

  fireEvent.click(screen.getByRole('button', { name: 'Кыр' }))
  fireEvent.click(screen.getByRole('button', { name: 'Рус' }))
  arrive()
  await waitFor(() => expect(i18n.hasResourceBundle('ky', 'translation')).toBe(true))
  await act(() => new Promise((resolve) => setTimeout(resolve, 20)))

  expect(i18n.language).toBe('ru')
  expect([pressed('Рус'), pressed('Кыр')]).toEqual(['true', 'false'])
  expect(document.documentElement.lang).toBe('ru')
  expect(localStorage.getItem('kismet.language')).toBe('ru')
})

test('«Кыр», а следом «Рус», и словарь так и не скачался: записки о неудаче нет — человек уже выбрал русский', async () => {
  localStorage.setItem('kismet.language', 'ru')
  let fail: () => void = () => undefined
  const failing = new Promise<void>((resolve) => (fail = resolve))
  let asked = 0
  vi.doMock('./ky', async () => {
    asked++
    await failing
    throw new Error('нет связи')
  })
  const { default: i18n, ready } = await import('./index')
  const { LanguageSwitch } = await import('../ui')
  await ready
  render(<LanguageSwitch />)

  fireEvent.click(screen.getByRole('button', { name: 'Кыр' }))
  fireEvent.click(screen.getByRole('button', { name: 'Рус' }))
  await waitFor(() => expect(asked).toBe(1))
  fail()
  await act(() => new Promise((resolve) => setTimeout(resolve, 50)))

  expect(screen.queryByRole('alert')).toBeNull()
  expect(i18n.language).toBe('ru')
})

// Без словаря страница русская. Раньше то, что страница подбирает под язык сама — тексты вопросов
// с сервера, даты, числа, — шло за запомненным выбором: на русской странице стояли киргизские вопросы
test('киргизский словарь не скачался: вопросы теста, которые прислал сервер, тоже показаны по-русски', async () => {
  vi.doMock('./ky', () => {
    throw new Error('нет связи')
  })
  const question = { id: 1, section: 'FAMILY', kind: 'SCALE5', textRu: 'Я хочу детей', textKy: 'Мен балалуу болгум келет', asksImportance: false, options: [] }
  const answers: Record<string, unknown> = {
    '/api/v1/auth/me': { id: 7, role: 'PARTICIPANT', mustChangePassword: false },
    '/api/v1/notifications/unread': { unread: 0 },
    '/api/v1/profiles/5/questions': {
      items: [{ question, answer: null }],
      total: 1,
      answered: 0,
      religionConsentNeeded: false,
      ownerOnlyHidden: false,
      edits: null,
    },
  }
  fetchMock.mockImplementation((url: string) => Promise.resolve(new Response(JSON.stringify(answers[url] ?? []), { status: 200 })))
  const { default: i18n, ready, shownLanguage } = await import('./index')
  const { default: App } = await import('../App')
  await ready
  window.history.pushState({}, '', '/profile/5/test')
  render(<App />)

  expect(await screen.findByRole('heading', { level: 3, name: 'Я хочу детей' })).toBeTruthy()
  expect(screen.queryByText('Мен балалуу болгум келет')).toBeNull()
  // Выбор запомнен киргизский, а язык на экране — русский
  expect(i18n.language).toBe('ky')
  expect(shownLanguage()).toBe('ru')
})

// Этот тест — последний в файле: сайт, который он открыл, остаётся на странице
test('сайт открыт на киргизском: первая же отрисовка киргизская, русский текст не мелькает', async () => {
  window.history.pushState({}, '', '/login')
  document.body.innerHTML = '<div id="root"></div>'
  const root = document.getElementById('root') as HTMLElement
  // Все заголовки, которые побывали на странице, пока она открывалась
  const headings = new Set<string>()
  const watcher = new MutationObserver(() => {
    const heading = root.querySelector('h1')?.textContent
    if (heading) headings.add(heading)
  })
  watcher.observe(root, { childList: true, subtree: true, characterData: true })

  await import('../main')

  await waitFor(() => expect(root.querySelector('h1')?.textContent).toBe('Кирүү'))
  watcher.disconnect()
  expect([...headings]).toEqual(['Кирүү'])
  expect(document.documentElement.lang).toBe('ky')
  await waitFor(() => expect(document.title).toBe(`Кирүү — ${BRAND}`))
})
