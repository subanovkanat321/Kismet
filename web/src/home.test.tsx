import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import App from './App'
import i18n from './i18n'
import { setTheme } from './theme'

// Главная страница: что на ней написано, куда ведут кнопки и что люди знакомятся сами.
// Сервера нет: никто не вошёл.
const fetchMock = vi.fn()

function open(path = '/') {
  window.history.pushState({}, '', path)
  render(<App />)
}

const main = () => within(screen.getByRole('main'))
const hrefs = (name: string | RegExp) => main().getAllByRole('link', { name }).map((link) => link.getAttribute('href'))

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock)
  vi.stubGlobal('scrollTo', vi.fn())
  fetchMock.mockImplementation((url: string) =>
    Promise.resolve(new Response(JSON.stringify(url === '/api/v1/auth/me' ? { id: null, role: null, mustChangePassword: false } : {}), { status: 200 })),
  )
})

afterEach(async () => {
  cleanup()
  fetchMock.mockReset()
  vi.unstubAllGlobals()
  setTheme('emerald')
  await i18n.changeLanguage('ru')
})

test('первый экран зовёт оставить заявку, а не регистрироваться: без кода зарегистрироваться нельзя', () => {
  open()

  expect(screen.getByRole('heading', { level: 1 }).textContent).toBe('Знакомства для семьи, а не для переписки')
  // «Оставить заявку» — главная кнопка и наверху, и в призыве внизу
  expect(hrefs(/^Оставить заявку/)).toEqual(['/invite', '/invite'])
  expect(hrefs('У меня есть код')).toEqual(['/register'])
  expect(hrefs('Войти')).toEqual(['/login'])
  expect(main().getByText('Регистрация только по коду приглашения от менеджера.')).toBeTruthy()
})

test('подвал: у кого нет кода, найдёт заявку; длинных слов, которые не помещаются на узком телефоне, нет', () => {
  open()

  const account = within(screen.getByRole('navigation', { name: 'Аккаунт' }))
  expect(account.getAllByRole('link').map((link) => [link.textContent, link.getAttribute('href')])).toEqual([
    ['Заявка на приглашение', '/invite'],
    ['Войти', '/login'],
    ['Регистрация по коду', '/register'],
    ['Вход для менеджеров', '/admin'],
  ])
  // Два списка ссылок стоят на телефоне рядом: слово длиннее 13 букв в половину экрана 320 px не входит
  const words = [...screen.getByRole('contentinfo').querySelectorAll('nav a')].flatMap((link) => (link.textContent ?? '').split(/\s+/))
  expect(words.filter((word) => word.length > 13)).toEqual([])
})

/** Экран нужной ширины: страница спрашивает о ней через matchMedia. */
function screenIs(wide: boolean) {
  vi.stubGlobal('matchMedia', (query: string) => ({
    matches: wide && query.includes('min-width'),
    addEventListener: () => undefined,
    removeEventListener: () => undefined,
  }))
}

test('порядок на странице — как на экране: на телефоне сцена с выбором оформления идёт до заголовка, на широком экране — после', () => {
  screenIs(false)
  open()
  expect(document.querySelectorAll('.hero-stage')).toHaveLength(1)
  const before = (document.querySelector('.hero-stage') as HTMLElement).compareDocumentPosition(screen.getByRole('heading', { level: 1 }))
  expect(before & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
  // Клавиша Tab доходит до выбора оформления раньше, чем до кнопок под заголовком: он и на экране выше
  const order = [...document.querySelectorAll<HTMLElement>('.hero-grid button, .hero-grid a')].map((node) => node.getAttribute('aria-label') ?? node.textContent ?? '')
  expect(order.indexOf('Зелёное')).toBeGreaterThanOrEqual(0)
  expect(order.indexOf('Зелёное')).toBeLessThan(order.findIndex((text) => text.startsWith('Оставить заявку')))
  cleanup()

  screenIs(true)
  open()
  expect(document.querySelectorAll('.hero-stage')).toHaveLength(1)
  const after = (document.querySelector('.hero-stage') as HTMLElement).compareDocumentPosition(screen.getByRole('heading', { level: 1 }))
  expect(after & Node.DOCUMENT_POSITION_PRECEDING).toBeTruthy()
})

test('три числа первого экрана — правила сервиса: 36 вопросов, 5 кандидатов, 0 чатов', () => {
  open()

  // Число читаем то, что слышит программа чтения с экрана: бегущие цифры рядом — только для глаз
  const facts = [...document.querySelectorAll('.hero-facts > div')].map((fact) => [
    fact.querySelector('dt .visually-hidden')?.textContent,
    fact.querySelector('dt small')?.textContent,
    fact.querySelector('dd')?.textContent,
  ])
  expect(facts).toEqual([
    ['36', 'вопросов', 'в тесте о семье и жизни'],
    ['5', 'кандидатов', 'вместо ленты анкет'],
    ['0', 'чатов', 'телефон — после двух «да»'],
  ])
})

test('путь из четырёх шагов кончается обменом телефонами, а не звонком менеджера', () => {
  open()

  const how = document.getElementById('how') as HTMLElement
  expect(within(how).getByRole('heading', { level: 2 }).textContent).toBe('Четыре шага до знакомства')
  const steps = [...how.querySelectorAll('ol.features > li')]
  expect(steps.map((step) => step.querySelector('h3')?.textContent)).toEqual([
    'Заявка и код',
    'Анкета и тест',
    'До пяти кандидатов',
    'Взаимный интерес — и телефон',
  ])
  // Выделен последний шаг — тот, ради которого человек пришёл
  expect(steps.map((step) => step.className)).toEqual(['', '', '', 'accent'])
  expect(steps[3].textContent).toContain('Телефоны — когда оба нажали «Обменяться телефонами».')
  // Знакомит не менеджер: ни на главной, ни на обороте карточки-примера такого обещания нет
  expect(screen.getByRole('main').textContent).not.toMatch(/накомит менеджер|вонок менеджера|вонит менеджер/)
  fireEvent.click(within(how).getByRole('button', { name: 'После' }))
  expect(within(how).getByText('Решаете вы двое: менеджер не вмешивается')).toBeTruthy()
})

test('блоки, на которые ведут шапка и подвал, есть на странице; подробности — по ссылкам', () => {
  open()

  // «/#how», «/#principles» и «/#faq» — ссылки шапки и подвала
  for (const id of ['how', 'principles', 'faq']) {
    expect(document.getElementById(id)?.querySelector('h2')).toBeTruthy()
  }
  const principles = document.getElementById('principles') as HTMLElement
  expect([...principles.querySelectorAll('article h3')].map((title) => title.textContent)).toEqual([
    'Нет чата',
    'Нет поиска и ленты',
    'Фото не для всех',
    'Телефон — после двух «да»',
  ])
  const data = within(principles).getByRole('link', { name: /Ваши данные — простыми словами/ })
  expect(data.getAttribute('href')).toBe('/privacy')

  const faq = document.getElementById('faq') as HTMLElement
  expect(faq.querySelectorAll('details')).toHaveLength(4)
  expect(within(faq).getByRole('link', { name: 'Все ответы — в разделе «Помощь»' }).getAttribute('href')).toBe('/help')
  // Ключа словаря вместо текста на странице нет
  expect(screen.getByRole('main').textContent).not.toMatch(/landing\.|theme\.|home\./)
})

test('оформление выбирают прямо у колец: выбор применяется сразу и запоминается', () => {
  open()

  const stage = document.querySelector('.hero-stage') as HTMLElement
  const [emerald, rose] = within(within(stage).getByRole('group', { name: 'Оформление' })).getAllByRole('button')
  expect(emerald.getAttribute('aria-pressed')).toBe('true')

  fireEvent.click(rose)

  expect(rose.getAttribute('aria-pressed')).toBe('true')
  expect(emerald.getAttribute('aria-pressed')).toBe('false')
  expect(document.documentElement.dataset.theme).toBe('rose')
  expect(localStorage.getItem('kismet.theme')).toBe('rose')
})

test('по-киргизски главная переведена целиком', async () => {
  open()
  await act(() => i18n.changeLanguage('ky'))

  expect(screen.getByRole('heading', { level: 1 }).textContent).toBe('Таанышуу — үй-бүлө үчүн, жазышуу үчүн эмес')
  expect(hrefs(/^Өтүнмө калтыруу/)).toEqual(['/invite', '/invite'])
  const how = document.getElementById('how') as HTMLElement
  expect([...how.querySelectorAll('ol.features > li h3')].map((title) => title.textContent)).toEqual([
    'Өтүнмө жана код',
    'Анкета жана тест',
    'Беш талапкерге чейин',
    'Өз ара кызыгуу — жана телефон',
  ])
  expect(screen.getByRole('main').textContent).not.toMatch(/landing\.|theme\.|home\./)
})
