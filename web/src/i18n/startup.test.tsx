import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'

// Сайт открывают с уже выбранным киргизским языком. Словарь киргизского — отдельный файл, поэтому
// каждому тесту нужен «свежий» сайт: модули загружаются заново (vi.resetModules), как при открытии вкладки.
const fetchMock = vi.fn()

beforeEach(() => {
  localStorage.setItem('kismet.language', 'ky')
  vi.resetModules()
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
  vi.restoreAllMocks()
  fetchMock.mockReset()
  localStorage.clear()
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
  const note = await screen.findByRole('status')
  expect(note.textContent).toContain('Тил жүктөлгөн жок')
  expect(note.textContent).toContain('Не удалось загрузить язык')
  expect([pressed('Рус'), pressed('Кыр')]).toEqual(['true', 'false'])
  expect(i18n.t('login.title')).toBe('Вход')
  expect(await switchLanguage('ky')).toBe(false)

  // Связь вернулась: то же нажатие теперь скачивает словарь, записка исчезает
  vi.doUnmock('./ky')
  fireEvent.click(screen.getByRole('button', { name: 'Кыр' }))
  await waitFor(() => expect([pressed('Рус'), pressed('Кыр')]).toEqual(['false', 'true']))
  expect(screen.queryByRole('status')).toBeNull()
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
  await vi.waitFor(() => expect(screen.queryByRole('status')).not.toBeNull())

  await act(() => vi.advanceTimersByTimeAsync(9_000))
  expect(screen.queryByRole('status')).not.toBeNull()
  await act(() => vi.advanceTimersByTimeAsync(1_500))
  expect(screen.queryByRole('status')).toBeNull()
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
  await waitFor(() => expect(document.title).toBe('Кирүү — Kismet'))
})
