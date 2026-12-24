import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import App from './App'
import i18n from './i18n'

// «Мои пары»: знакомятся двое сами. Каждый нажимает «Обменяться телефонами», и номера открываются,
// когда нажали оба; менеджера зовут кнопкой. Сервера нет: fetch подменён.
const fetchMock = vi.fn()

function respond(status: number, body?: unknown) {
  return Promise.resolve(new Response(body === undefined ? null : JSON.stringify(body), { status }))
}

const other = {
  name: 'Айжана',
  general: { number: 12, sex: 'FEMALE', age: 27, heightCm: 165, preferredLanguage: 'RUSSIAN' },
}

/** Пара, какой её отдаёт сервер: двое решают, никто ещё не нажал. */
function pair(more: Record<string, unknown> = {}) {
  return {
    id: 3,
    stage: 'MUTUAL',
    otherNumber: 12,
    other,
    photoIds: [],
    match: null,
    phone: null,
    companionPhone: null,
    askMet: false,
    myMetAnswer: null,
    decideBy: '2099-01-05T10:00:00Z',
    agreed: false,
    helpAsked: false,
    engagedByMe: false,
    engagedByOther: false,
    ...more,
  }
}

/**
 * Сервер с одной парой. after — какой пара станет после успешного действия (POST или DELETE):
 * так тест видит, что страница перечитала пару, а не дорисовала её сама.
 */
function server(first: Record<string, unknown>, after?: Record<string, unknown>, fail?: { status: number; code: string }) {
  let current = first
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    if (url === '/api/v1/auth/me') return respond(200, { id: 7, role: 'PARTICIPANT', mustChangePassword: false })
    if (url === '/api/v1/notifications/unread') return respond(200, { unread: 0 })
    if (url === '/api/v1/pairs') return respond(200, [current])
    if (options?.method === 'POST' || options?.method === 'DELETE') {
      if (fail) return respond(fail.status, { code: fail.code })
      if (after) current = after
      return respond(204)
    }
    return respond(200, [])
  })
}

function open() {
  window.history.pushState({}, '', '/pairs')
  render(<App />)
}

/** Запросы с изменением: метод, адрес и тело. */
function changes() {
  return fetchMock.mock.calls
    .filter(([, options]) => options?.method === 'POST' || options?.method === 'DELETE')
    .map(([url, options]) => [options.method, url, options.body ? JSON.parse(options.body) : undefined])
}

async function card() {
  return (await screen.findByRole('heading', { name: 'Айжана' })).closest('article') as HTMLElement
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

test('«Обменяться телефонами»: согласие уходит только после подтверждения, и страница говорит, что дальше', async () => {
  server(pair(), pair({ agreed: true }))
  open()
  const article = await card()

  // Путь из трёх шагов: интерес уже взаимный, сейчас — согласие обоих. Звонка менеджера в нём нет
  const steps = within(article).getAllByRole('listitem')
  expect(steps.map((step) => step.textContent)).toEqual(['Взаимный интерес', 'Согласие обоих', 'Телефон открыт'])
  expect(steps.map((step) => step.className)).toEqual(['done', 'current', ''])
  expect(within(article).getByText(/Номера откроются, когда кнопку нажмёте вы оба/)).toBeTruthy()
  expect(within(article).getByText('Решить нужно до 05.01.2099. Если к этому дню согласятся не оба, пара закроется.')).toBeTruthy()
  expect(article.textContent).not.toMatch(/енеджер позвонит|звон/)

  fireEvent.click(within(article).getByRole('button', { name: 'Обменяться телефонами' }))
  // Человек передумал в окне подтверждения — на сервер ничего не ушло
  let dialog = await screen.findByRole('dialog')
  expect(within(dialog).getByText(/он сразу увидит ваш номер, а вы — его/)).toBeTruthy()
  fireEvent.click(within(dialog).getByRole('button', { name: 'Отмена' }))
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
  expect(changes()).toEqual([])

  fireEvent.click(within(article).getByRole('button', { name: 'Обменяться телефонами' }))
  dialog = await screen.findByRole('dialog')
  fireEvent.click(within(dialog).getByRole('button', { name: 'Обменяться телефонами' }))

  await waitFor(() => expect(changes()).toEqual([['POST', '/api/v1/pairs/3/phones', { companionPhone: '' }]]))
  // Сервер записал согласие: вместо кнопки — что будет дальше и как передумать
  expect(await within(article).findByText(/Как только согласится второй человек, номера откроются обоим/)).toBeTruthy()
  expect(within(article).queryByRole('button', { name: 'Обменяться телефонами' })).toBeNull()
  expect(within(article).getByRole('button', { name: 'Отозвать согласие' })).toBeTruthy()
})

test('с согласием можно оставить телефон родственника — поле появляется по просьбе', async () => {
  server(pair(), pair({ agreed: true }))
  open()
  const article = await card()
  expect(within(article).queryByLabelText(/Телефон родственника/)).toBeNull()

  fireEvent.click(within(article).getByRole('button', { name: 'Добавить телефон родственника' }))
  fireEvent.change(within(article).getByLabelText(/Телефон родственника/), { target: { value: '0555 111 222' } })
  fireEvent.click(within(article).getByRole('button', { name: 'Обменяться телефонами' }))
  fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Обменяться телефонами' }))

  await waitFor(() => expect(changes()).toEqual([['POST', '/api/v1/pairs/3/phones', { companionPhone: '0555 111 222' }]]))
})

test('согласие отзывается одной кнопкой, пока телефоны не открыты', async () => {
  server(pair({ agreed: true }), pair())
  open()
  const article = await card()

  fireEvent.click(within(article).getByRole('button', { name: 'Отозвать согласие' }))

  await waitFor(() => expect(changes()).toEqual([['DELETE', '/api/v1/pairs/3/phones', undefined]]))
  expect((await within(article).findByRole('status')).textContent).toBe('Согласие отозвано.')
  expect(await within(article).findByRole('button', { name: 'Обменяться телефонами' })).toBeTruthy()
})

test('сервер отказал — ошибка стоит в карточке этой пары, а кнопка остаётся', async () => {
  server(pair(), undefined, { status: 409, code: 'pair.not_deciding' })
  open()
  const article = await card()

  fireEvent.click(within(article).getByRole('button', { name: 'Обменяться телефонами' }))
  fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Обменяться телефонами' }))

  expect((await within(article).findByRole('alert')).textContent).toBe('Сейчас в этой паре решение о телефонах недоступно.')
  expect(within(article).getByRole('button', { name: 'Обменяться телефонами' })).toBeTruthy()
})

test('«Позвать менеджера»: обычная просьба уходит без отметки о давлении, её можно отменить', async () => {
  server(pair(), pair({ helpAsked: true }))
  open()
  const article = await card()

  // Кнопка стоит рядом с решением о телефонах, выше анкеты человека: под длинной анкетой её не найти
  const call = within(article).getByRole('button', { name: 'Позвать менеджера' })
  expect(within(article).getByText('Сомневаетесь или на вас давят?')).toBeTruthy()
  const facts = within(article).getByText('Удобнее общаться')
  expect(call.compareDocumentPosition(facts) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()

  fireEvent.click(call)
  expect(within(article).getByText('Менеджер позвонит вам. Второй человек об этом не узнает.')).toBeTruthy()
  // И выбор открывается там же, где была кнопка
  const choice = within(article).getByRole('button', { name: /Нужен совет или помощь/ })
  expect(choice.compareDocumentPosition(facts) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
  // Передумал — панель закрылась, на сервер ничего не ушло
  fireEvent.click(within(article).getByRole('button', { name: 'Отмена' }))
  expect(changes()).toEqual([])

  fireEvent.click(within(article).getByRole('button', { name: 'Позвать менеджера' }))
  fireEvent.click(within(article).getByRole('button', { name: /Нужен совет или помощь/ }))

  await waitFor(() => expect(changes()).toEqual([['POST', '/api/v1/pairs/3/help', { pressure: false }]]))
  expect(await within(article).findByRole('heading', { name: 'Вы позвали менеджера' })).toBeTruthy()
  // Второй раз позвать нельзя, пока просьба не закрыта
  expect(within(article).queryByRole('button', { name: 'Позвать менеджера' })).toBeNull()

  fireEvent.click(within(article).getByRole('button', { name: 'Отменить просьбу' }))
  await waitFor(() => expect(changes()).toContainEqual(['DELETE', '/api/v1/pairs/3/help', undefined]))
})

test('«На меня давят»: пара уходит главному менеджеру, а кнопки обмена телефонами больше нет', async () => {
  server(pair(), pair({ stage: 'ESCALATED', decideBy: null }))
  open()
  const article = await card()

  fireEvent.click(within(article).getByRole('button', { name: 'Позвать менеджера' }))
  fireEvent.click(within(article).getByRole('button', { name: /На меня давят или мне страшно/ }))

  await waitFor(() => expect(changes()).toEqual([['POST', '/api/v1/pairs/3/help', { pressure: true }]]))
  expect(await within(article).findByText(/Вы сообщили, что на вас давят\. Телефоны не откроются/)).toBeTruthy()
  expect(within(article).queryByRole('button', { name: 'Обменяться телефонами' })).toBeNull()
  expect(within(article).queryByRole('button', { name: 'Позвать менеджера' })).toBeNull()
  // Остановить пару, заблокировать и пожаловаться можно по-прежнему
  for (const name of ['Остановить', 'Заблокировать', 'Пожаловаться']) {
    expect(within(article).getByRole('button', { name })).toBeTruthy()
  }
})

test('после обмена телефонами о давлении уже не сообщают: в помощи остаётся один выбор', async () => {
  server(pair({ stage: 'INTRODUCED', decideBy: null, phone: '+996700000001' }))
  open()
  const article = await card()

  expect(within(article).getByRole('link', { name: '+996 700 000 001' }).getAttribute('href')).toBe('tel:+996700000001')
  const steps = within(article).getAllByRole('listitem')
  expect(steps.map((step) => step.className)).toEqual(['done', 'done', 'done'])
  fireEvent.click(within(article).getByRole('button', { name: 'Позвать менеджера' }))

  expect(within(article).getByRole('button', { name: /Нужен совет или помощь/ })).toBeTruthy()
  expect(within(article).queryByRole('button', { name: /На меня давят/ })).toBeNull()
})

test('сватовство отмечают оба: первый ждёт подтверждения и может снять отметку', async () => {
  const introduced = pair({ stage: 'INTRODUCED', decideBy: null, phone: '+996700000001' })
  server(introduced, { ...introduced, engagedByMe: true })
  open()
  const article = await card()

  fireEvent.click(within(article).getByRole('button', { name: 'Мы договорились' }))
  const dialog = await screen.findByRole('dialog')
  expect(within(dialog).getByText(/Когда это отметите вы оба, ваши анкеты закроются для подбора/)).toBeTruthy()
  fireEvent.click(within(dialog).getByRole('button', { name: 'Мы договорились' }))

  await waitFor(() => expect(changes()).toEqual([['POST', '/api/v1/pairs/3/engaged', undefined]]))
  expect(await within(article).findByRole('heading', { name: 'Ждём второго человека' })).toBeTruthy()
  expect(within(article).queryByRole('button', { name: 'Мы договорились' })).toBeNull()

  fireEvent.click(within(article).getByRole('button', { name: 'Снять отметку' }))
  await waitFor(() => expect(changes()).toContainEqual(['DELETE', '/api/v1/pairs/3/engaged', undefined]))
})

test('сватовство отметил второй человек: страница спрашивает и ждёт подтверждения', async () => {
  const asked = pair({ stage: 'INTRODUCED', decideBy: null, phone: '+996700000001', engagedByOther: true })
  server(asked, { ...asked, stage: 'ENGAGED', other: null, phone: null })
  open()
  const article = await card()

  expect(within(article).getByRole('heading', { name: 'Вы договорились о сватовстве или никахе?' })).toBeTruthy()
  expect(within(article).getByText(/Если нет — ничего не нажимайте/)).toBeTruthy()
  fireEvent.click(within(article).getByRole('button', { name: 'Да, это так' }))
  fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Мы договорились' }))

  await waitFor(() => expect(changes()).toEqual([['POST', '/api/v1/pairs/3/engaged', undefined]]))
  expect(await screen.findByText(/Поздравляем! Ваши анкеты закрыты/)).toBeTruthy()
})

test('по-киргизски кнопки и стадии пары переведены', async () => {
  server(pair({ agreed: true }))
  await i18n.changeLanguage('ky')
  open()
  const article = await card()

  expect(within(article).getByText(/Экинчи адам макул болору менен номерлер экөөңүзгө тең ачылат/)).toBeTruthy()
  expect(within(article).getByRole('button', { name: 'Макулдукту кайтарып алуу' })).toBeTruthy()
  expect(within(article).getByRole('button', { name: 'Менеджерди чакыруу' })).toBeTruthy()
  expect(within(article).getByText('Чечим күтүлүүдө')).toBeTruthy()
})
