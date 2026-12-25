import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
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
    myCompanionPhone: null,
    helpAsked: false,
    pressureReported: false,
    engagedByMe: false,
    engagedByOther: false,
    ...more,
  }
}

const introduced = (more: Record<string, unknown> = {}) => pair({ stage: 'INTRODUCED', decideBy: null, phone: '+996700000001', ...more })
/** Закрытая пара: ни имени, ни анкеты, ни кнопок. */
const closed = (more: Record<string, unknown> = {}) => pair({ stage: 'CLOSED', other: null, decideBy: null, ...more })

interface Plan {
  /** Какой пара станет после успешного действия (POST или DELETE). Список — по одному виду на каждое действие подряд. */
  after?: Record<string, unknown> | Record<string, unknown>[]
  /** Сервер отказывает в действии. */
  fail?: { status: number; code: string }
  /** Какой пара стала к моменту отказа: её изменил второй человек, менеджер или срок. */
  meanwhile?: Record<string, unknown>
  /** После действия список пар не отдаётся: связь пропала. */
  reloadFails?: boolean
  /** Отказ приходит не сразу: страница успевает выключить кнопку, как на настоящей связи. */
  slow?: boolean
}

/** Ответ, который приходит чуть позже: за это время страница успевает перерисоваться. */
function later(status: number, body: unknown) {
  return new Promise<Response>((resolve) => setTimeout(() => resolve(new Response(JSON.stringify(body), { status })), 30))
}

/**
 * Сервер с одной парой. Страница обязана перечитывать пару после действия, а не дорисовывать её
 * сама: что тест видит на экране после нажатия, пришло из второго ответа со списком.
 */
function server(first: Record<string, unknown>, plan: Plan = {}) {
  let current = first
  let acted = false
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    if (url === '/api/v1/auth/me') return respond(200, { id: 7, role: 'PARTICIPANT', mustChangePassword: false })
    if (url === '/api/v1/notifications/unread') return respond(200, { unread: 0 })
    if (url === '/api/v1/pairs') return acted && plan.reloadFails ? respond(500, { code: 'internal' }) : respond(200, [current])
    if (options?.method === 'POST' || options?.method === 'DELETE') {
      acted = true
      if (plan.fail) {
        if (plan.meanwhile) current = plan.meanwhile
        return (plan.slow ? later : respond)(plan.fail.status, { code: plan.fail.code })
      }
      const next = Array.isArray(plan.after) ? plan.after.shift() : plan.after
      if (next) current = next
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

/** Сколько раз страница запросила список пар. */
const reads = () => fetchMock.mock.calls.filter(([url, options]) => url === '/api/v1/pairs' && (options?.method ?? 'GET') === 'GET').length

async function card() {
  return (await screen.findByRole('heading', { name: 'Айжана' })).closest('article') as HTMLElement
}

/** Строка «что с парой сейчас». */
const status = (article: HTMLElement) => article.querySelector('.pair-status') as HTMLElement

/** Нажать так, как нажимает человек: кнопка получает фокус. */
function press(button: HTMLElement) {
  button.focus()
  fireEvent.click(button)
}

async function confirmWith(name: string) {
  fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name }))
}

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock)
  vi.stubGlobal('scrollTo', vi.fn())
})

afterEach(async () => {
  cleanup()
  fetchMock.mockReset()
  Reflect.deleteProperty(Element.prototype, 'scrollIntoView')
  await i18n.changeLanguage('ru')
})

test('«Обменяться телефонами»: согласие уходит только после подтверждения, и страница говорит, что дальше', async () => {
  server(pair(), { after: pair({ agreed: true }) })
  open()
  const article = await card()

  // Путь из трёх шагов: интерес уже взаимный, сейчас — согласие обоих. Звонка менеджера в нём нет
  const steps = within(article).getAllByRole('listitem')
  expect(steps.map((step) => step.textContent)).toEqual(['Взаимный интерес', 'Согласие обоих', 'Телефон открыт'])
  expect(steps.map((step) => step.className)).toEqual(['done', 'current', ''])
  expect(status(article).textContent).toMatch(/Номера откроются, когда кнопку нажмёте вы оба/)
  expect(within(article).getByText('Сомневаетесь или на вас давят?')).toBeTruthy()
  // Срок — с временем: пара закрывается не в конце дня, а минута в минуту
  expect(within(article).getByText(/^Решить нужно до 5 января, \d\d:00\. Если к этому времени согласятся не оба, пара закроется\.$/)).toBeTruthy()
  expect(article.textContent).not.toMatch(/енеджер позвонит|звон/)

  fireEvent.click(within(article).getByRole('button', { name: 'Обменяться телефонами' }))
  // Человек передумал в окне подтверждения — на сервер ничего не ушло
  const dialog = await screen.findByRole('dialog')
  expect(within(dialog).getByText(/он сразу увидит ваш номер, а вы — его/)).toBeTruthy()
  fireEvent.click(within(dialog).getByRole('button', { name: 'Отмена' }))
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
  expect(changes()).toEqual([])

  press(within(article).getByRole('button', { name: 'Обменяться телефонами' }))
  await confirmWith('Обменяться телефонами')

  await waitFor(() => expect(changes()).toEqual([['POST', '/api/v1/pairs/3/phones', { companionPhone: '' }]]))
  // Сервер записал согласие: вместо кнопки — что будет дальше и как передумать
  await waitFor(() => expect(status(article).textContent).toMatch(/Как только согласится второй человек, номера откроются обоим/))
  expect(within(article).queryByRole('button', { name: 'Обменяться телефонами' })).toBeNull()
  expect(within(article).getByRole('button', { name: 'Отозвать согласие' })).toBeTruthy()
  // Нажатой кнопки больше нет. Фокус не потерян: он на строке о паре, и её же произносит программа чтения
  await waitFor(() => expect(document.activeElement).toBe(status(article)))
  expect(status(article).getAttribute('aria-live')).toBe('polite')
})

// Итог действия и фокус на строке о паре появляются в одной отрисовке. Когда фокус вставал
// отложенно, следующее нажатие успевало раньше — и фокус уходил уже с него.
// Наблюдатель срабатывает сразу за изменением страницы, раньше всего отложенного
test('согласие записано — фокус на строке о паре в то же мгновение, что и новая карточка', async () => {
  server(pair(), { after: pair({ agreed: true }) })
  open()
  const article = await card()
  const seen: (Element | null)[] = []
  const observer = new MutationObserver(() => {
    if (/Как только согласится второй человек/.test(status(article).textContent ?? '')) seen.push(document.activeElement)
  })
  observer.observe(article, { childList: true, subtree: true, characterData: true })

  press(within(article).getByRole('button', { name: 'Обменяться телефонами' }))
  await confirmWith('Обменяться телефонами')
  await waitFor(() => expect(seen.length).toBeGreaterThan(0))
  observer.disconnect()

  expect(seen[0]).toBe(status(article))
})

test('с согласием можно оставить телефон родственника — поле появляется по просьбе, и свой номер потом виден', async () => {
  server(pair(), { after: pair({ agreed: true, myCompanionPhone: '+996555111222' }) })
  open()
  const article = await card()
  expect(within(article).queryByLabelText(/Телефон родственника/)).toBeNull()

  press(within(article).getByRole('button', { name: 'Добавить телефон родственника' }))
  // Кнопка исчезла — фокус сразу в новом поле
  const field = within(article).getByLabelText(/Телефон родственника/)
  expect(document.activeElement).toBe(field)
  fireEvent.change(field, { target: { value: '0555 111 222' } })
  fireEvent.click(within(article).getByRole('button', { name: 'Обменяться телефонами' }))
  await confirmWith('Обменяться телефонами')

  await waitFor(() => expect(changes()).toEqual([['POST', '/api/v1/pairs/3/phones', { companionPhone: '0555 111 222' }]]))
  // Номер показан таким, каким его получит второй человек, и сказано, как исправить опечатку
  const mine = await within(article).findByText(/второй человек получит телефон вашего родственника/)
  expect(mine.textContent).toBe(
    'Вместе с вашим номером второй человек получит телефон вашего родственника: +996 555 111 222. Ошиблись в номере — отзовите согласие и согласитесь заново.',
  )
  // «Видит» — это уже после обмена: пока телефоны закрыты, так не говорим
  expect(article.textContent).not.toContain('второй человек видит телефон')
})

test('согласие отозвано: номера родственника в форме больше нет, и следующее согласие его не отправит', async () => {
  server(pair(), { after: [pair({ agreed: true, myCompanionPhone: '+996555111222' }), pair(), pair({ agreed: true })] })
  open()
  const article = await card()
  press(within(article).getByRole('button', { name: 'Добавить телефон родственника' }))
  fireEvent.change(within(article).getByLabelText(/Телефон родственника/), { target: { value: '0555 111 222' } })
  fireEvent.click(within(article).getByRole('button', { name: 'Обменяться телефонами' }))
  await confirmWith('Обменяться телефонами')

  press(await within(article).findByRole('button', { name: 'Отозвать согласие' }))

  // Сервер номер стёр — и в форме его нет: поле снова появляется только по просьбе
  expect(await within(article).findByRole('button', { name: 'Добавить телефон родственника' })).toBeTruthy()
  expect(within(article).queryByLabelText(/Телефон родственника/)).toBeNull()
  // Кнопки «Отозвать согласие» больше нет, а поле фокус не забрало: он на строке о паре
  await waitFor(() => expect(document.activeElement).toBe(status(article)))

  fireEvent.click(within(article).getByRole('button', { name: 'Обменяться телефонами' }))
  await confirmWith('Обменяться телефонами')
  await waitFor(() => expect(changes()).toHaveLength(3))
  expect(changes().at(-1)).toEqual(['POST', '/api/v1/pairs/3/phones', { companionPhone: '' }])
})

test('согласие отзывается одной кнопкой, пока телефоны не открыты; второе нажатие ничего не отправляет', async () => {
  server(pair({ agreed: true }), { after: pair() })
  open()
  const article = await card()
  expect(article.textContent).not.toMatch(/телефон вашего родственника/)

  const withdraw = within(article).getByRole('button', { name: 'Отозвать согласие' })
  fireEvent.click(withdraw)
  fireEvent.click(withdraw)

  expect((await within(article).findByRole('status')).textContent).toBe('Согласие отозвано.')
  expect(changes()).toEqual([['DELETE', '/api/v1/pairs/3/phones', undefined]])
  expect(await within(article).findByRole('button', { name: 'Обменяться телефонами' })).toBeTruthy()
})

test('пока страница была открыта, телефоны открылись: после отказа сервера карточка перечитана', async () => {
  // Человек согласился и оставил вкладку. Второй тоже согласился — отозвать согласие уже нельзя
  server(pair({ agreed: true }), { fail: { status: 409, code: 'pair.not_deciding' }, meanwhile: introduced() })
  open()
  const article = await card()

  press(within(article).getByRole('button', { name: 'Отозвать согласие' }))

  // Не «решение недоступно» при прежней кнопке, а то, что есть на самом деле: телефон открыт
  expect((await within(article).findByRole('alert')).textContent).toBe(
    'Пара изменилась, пока страница была открыта. Ниже — как она выглядит сейчас.',
  )
  expect(within(article).getByRole('link', { name: '+996 700 000 001' })).toBeTruthy()
  expect(status(article).textContent).toBe('Вы оба согласились. Телефон открыт.')
  expect(within(article).queryByRole('button', { name: 'Отозвать согласие' })).toBeNull()
  await waitFor(() => expect(document.activeElement).toBe(status(article)))
})

test('сервер отказал, а перечитать пару не удалось: не сказано, что ниже — её нынешний вид', async () => {
  server(pair({ agreed: true }), { fail: { status: 409, code: 'pair.not_deciding' }, meanwhile: introduced(), reloadFails: true })
  open()
  const article = await card()
  const withdraw = within(article).getByRole('button', { name: 'Отозвать согласие' })

  press(withdraw)

  expect((await within(article).findByRole('alert')).textContent).toBe(
    'Пара изменилась, пока страница была открыта, а обновить страницу не удалось. Проверьте связь и откройте страницу заново.',
  )
  // Карточка прежняя — другой у страницы нет; кнопка на месте, и фокус вернулся на неё
  expect(within(article).getByRole('button', { name: 'Отозвать согласие' })).toBe(withdraw)
  await waitFor(() => expect((withdraw as HTMLButtonElement).disabled).toBe(false))
  await waitFor(() => expect(document.activeElement).toBe(withdraw))
})

test('пару закрыли, пока страница была открыта: после отказа имени и анкеты на экране нет', async () => {
  server(pair(), { fail: { status: 409, code: 'pair.closed' }, meanwhile: closed() })
  open()
  const article = await card()

  fireEvent.click(within(article).getByRole('button', { name: 'Остановить' }))
  await confirmWith('Остановить')

  // У закрытой карточки нижних кнопок нет — объяснение стоит наверху, рядом со строкой о паре
  expect((await within(article).findByRole('alert')).textContent).toMatch(/^Пара изменилась, пока страница была открыта/)
  expect(status(article).textContent).toBe('Пара закрыта.')
  expect(article.textContent).not.toContain('Айжана')
  expect(within(article).queryByRole('button', { name: 'Остановить' })).toBeNull()
})

test('ошибка не из-за перемен в паре показана своим текстом, а кнопка остаётся', async () => {
  server(pair(), { fail: { status: 422, code: 'phone.invalid' } })
  open()
  const article = await card()

  fireEvent.click(within(article).getByRole('button', { name: 'Добавить телефон родственника' }))
  fireEvent.change(within(article).getByLabelText(/Телефон родственника/), { target: { value: '12' } })
  fireEvent.click(within(article).getByRole('button', { name: 'Обменяться телефонами' }))
  await confirmWith('Обменяться телефонами')

  expect((await within(article).findByRole('alert')).textContent).toBe('Проверьте номер телефона.')
  expect(within(article).getByRole('button', { name: 'Обменяться телефонами' })).toBeTruthy()
  // Набранный номер на месте: исправить одну цифру, а не вводить заново
  expect((within(article).getByLabelText(/Телефон родственника/) as HTMLInputElement).value).toBe('12')
})

test('отказ 409 не о паре — обычная ошибка: «пара изменилась» про него не говорят', async () => {
  server(pair({ agreed: true }), { fail: { status: 409, code: 'conflict' } })
  open()
  const article = await card()

  fireEvent.click(within(article).getByRole('button', { name: 'Отозвать согласие' }))

  expect((await within(article).findByRole('alert')).textContent).toBe('Что-то пошло не так. Попробуйте ещё раз.')
})

test('действие выполнено, а перечитать пару не удалось: страница говорит это, а не «готово»', async () => {
  server(pair({ agreed: true }), { after: pair(), reloadFails: true })
  open()
  const article = await card()

  fireEvent.click(within(article).getByRole('button', { name: 'Отозвать согласие' }))

  expect((await within(article).findByRole('alert')).textContent).toBe(
    'Действие выполнено, но обновить страницу не удалось. Проверьте связь и откройте страницу заново.',
  )
  expect(within(article).queryByRole('status')).toBeNull()
  expect(changes()).toEqual([['DELETE', '/api/v1/pairs/3/phones', undefined]])
})

test('ошибка нижней кнопки стоит рядом с ней, под анкетой, и её показывают на экране', async () => {
  const scrolled: Element[] = []
  Element.prototype.scrollIntoView = function (this: Element) {
    scrolled.push(this)
  }
  server(pair(), { fail: { status: 500, code: 'internal' }, slow: true })
  open()
  const article = await card()
  const stop = within(article).getByRole('button', { name: 'Остановить' })

  press(stop)
  await confirmWith('Остановить')
  // Окно закрылось, запрос в пути: кнопка выключена, и браузер снял с неё фокус
  await waitFor(() => expect((stop as HTMLButtonElement).disabled).toBe(true))
  await waitFor(() => expect(document.activeElement).toBe(document.body))

  const alert = await within(article).findByRole('alert')
  expect(alert.textContent).toBe('Что-то пошло не так. Попробуйте ещё раз.')
  const facts = within(article).getByText('Удобнее общаться')
  expect(facts.compareDocumentPosition(alert) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
  expect(within(article).getByRole('button', { name: 'Остановить' })).toBe(stop)
  expect(alert.compareDocumentPosition(stop) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
  await waitFor(() => expect(scrolled.at(-1)).toBe(alert))
  // Кнопка на месте, и фокус снова на ней: нажать ещё раз можно сразу. Наверх, к строке о паре, он не уходит
  await waitFor(() => expect(document.activeElement).toBe(stop))

  // То же у «Заблокировать»
  fireEvent.click(within(article).getByRole('button', { name: 'Заблокировать' }))
  await confirmWith('Заблокировать')
  await waitFor(() => expect(changes()).toContainEqual(['POST', '/api/v1/blocks/12', undefined]))
  const again = await within(article).findByRole('alert')
  expect(facts.compareDocumentPosition(again) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
})

test('сватовство не состоялось: ошибка кнопки «Мы расстались» стоит рядом с ней', async () => {
  server(pair({ stage: 'ENGAGED', other: null, decideBy: null }), { fail: { status: 500, code: 'internal' } })
  open()
  const article = (await screen.findByRole('heading', { name: 'Анкета №12' })).closest('article') as HTMLElement

  fireEvent.click(within(article).getByRole('button', { name: 'Мы расстались' }))
  await confirmWith('Мы расстались')

  const alert = await within(article).findByRole('alert')
  const hint = within(article).getByText(/Если сватовство не состоялось, закройте пару/)
  expect(status(article).compareDocumentPosition(alert) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
  expect(alert.compareDocumentPosition(hint) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
})

test('просьба о помощи после обмена телефонами: о сроке не говорится, о давлении сообщить нельзя', async () => {
  server(introduced({ helpAsked: true }))
  open()
  const article = await card()

  expect(within(article).getByRole('heading', { name: 'Вы позвали менеджера' })).toBeTruthy()
  expect(article.textContent).not.toMatch(/Срок решения/)
  expect(within(article).queryByRole('button', { name: /На меня давят/ })).toBeNull()
})

test('«Позвать менеджера»: обычная просьба уходит без отметки о давлении, её можно отменить', async () => {
  server(pair(), { after: pair({ helpAsked: true }) })
  open()
  const article = await card()

  // Кнопка стоит рядом с решением о телефонах, выше анкеты человека: под длинной анкетой её не найти
  const call = within(article).getByRole('button', { name: 'Позвать менеджера' })
  expect(within(article).getByText('Сомневаетесь или на вас давят?')).toBeTruthy()
  const facts = within(article).getByText('Удобнее общаться')
  expect(call.compareDocumentPosition(facts) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()

  press(call)
  // Кнопки больше нет — фокус на блоке, который открылся на её месте
  const panel = within(article).getByRole('group', { name: 'Позвать менеджера' })
  expect(document.activeElement).toBe(panel)
  expect(within(panel).getByText('Менеджер позвонит вам. Второй человек об этом не узнает.')).toBeTruthy()
  // Просьба срок пары не продлевает — об этом сказано до нажатия
  expect(within(panel).getByText(/Срок решения от этого не меняется: пара закроется в назначенное время/)).toBeTruthy()
  expect(panel.textContent).not.toContain('Кнопки — под анкетой')
  // И выбор открывается там же, где была кнопка
  const choice = within(panel).getByRole('button', { name: /Нужен совет или помощь/ })
  expect(choice.compareDocumentPosition(facts) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
  // Передумал — панель закрылась, на сервер ничего не ушло, фокус снова на «Позвать менеджера»
  press(within(panel).getByRole('button', { name: 'Отмена' }))
  expect(changes()).toEqual([])
  expect(document.activeElement).toBe(within(article).getByRole('button', { name: 'Позвать менеджера' }))

  fireEvent.click(within(article).getByRole('button', { name: 'Позвать менеджера' }))
  press(within(article).getByRole('button', { name: /Нужен совет или помощь/ }))

  await waitFor(() => expect(changes()).toEqual([['POST', '/api/v1/pairs/3/help', { pressure: false }]]))
  expect(await within(article).findByRole('heading', { name: 'Вы позвали менеджера' })).toBeTruthy()
  expect(within(article).getByRole('status').textContent).toBe('Просьба отправлена менеджеру.')
  expect(within(article).getAllByText(/Срок решения от этого не меняется/)).toHaveLength(1)
  await waitFor(() => expect(document.activeElement).toBe(status(article)))
  // Второй раз позвать нельзя, пока просьба не закрыта
  expect(within(article).queryByRole('button', { name: 'Позвать менеджера' })).toBeNull()

  // Просьбу отменили: выбор «совет или давление» сам заново не открывается
  server(pair({ helpAsked: true }), { after: pair() })
  fireEvent.click(within(article).getByRole('button', { name: 'Отменить просьбу' }))
  await waitFor(() => expect(changes()).toContainEqual(['DELETE', '/api/v1/pairs/3/help', undefined]))
  expect((await within(article).findByRole('status')).textContent).toBe('Просьба отменена.')
  expect(within(article).getByRole('button', { name: 'Позвать менеджера' })).toBeTruthy()
  expect(within(article).queryByRole('group', { name: 'Позвать менеджера' })).toBeNull()
})

test('«На меня давят»: сообщение уходит только после вопроса, и кнопки обмена телефонами больше нет', async () => {
  server(pair(), { after: pair({ stage: 'ESCALATED', pressureReported: true }) })
  open()
  const article = await card()

  fireEvent.click(within(article).getByRole('button', { name: 'Позвать менеджера' }))
  press(within(article).getByRole('button', { name: /На меня давят или мне страшно/ }))
  // Одно касание ничего не отправляет: сообщение снимает согласие, и отменить его сам человек не может
  const dialog = await screen.findByRole('dialog')
  expect(within(dialog).getByRole('heading', { name: 'Сообщить, что на вас давят?' })).toBeTruthy()
  expect(within(dialog).getByText(/Ваше согласие на обмен телефонами будет снято, и номера не откроются/)).toBeTruthy()
  expect(within(dialog).getByText(/Второй человек об этом не узнает\. Отменить сообщение сами вы не сможете\./)).toBeTruthy()
  fireEvent.click(within(dialog).getByRole('button', { name: 'Отмена' }))
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
  expect(changes()).toEqual([])
  // Выбор остался открытым, фокус вернулся на кнопку, с которой человек начал
  expect(document.activeElement).toBe(within(article).getByRole('button', { name: /На меня давят или мне страшно/ }))

  press(within(article).getByRole('button', { name: /На меня давят или мне страшно/ }))
  await confirmWith('Сообщить')

  await waitFor(() => expect(changes()).toEqual([['POST', '/api/v1/pairs/3/help', { pressure: true }]]))
  await waitFor(() => expect(status(article).textContent).toMatch(/Вы сообщили, что на вас давят\. Телефоны не откроются/))
  // Срок у пары прежний, и сообщившему он виден: пара закроется по нему, даже если звонка ещё не было
  expect(within(article).getByText(/^Срок этой пары — до 5 января, \d\d:00: потом она закроется сама\. Главный менеджер свяжется с вами в любом случае\.$/)).toBeTruthy()
  expect(article.textContent).not.toContain('Решить нужно до')
  expect(article.textContent).not.toContain('Пара закрыта')
  expect(within(article).queryByRole('button', { name: 'Обменяться телефонами' })).toBeNull()
  expect(within(article).queryByRole('button', { name: 'Позвать менеджера' })).toBeNull()
  await waitFor(() => expect(document.activeElement).toBe(status(article)))
  // Остановить пару, заблокировать и пожаловаться можно по-прежнему
  for (const name of ['Остановить', 'Заблокировать', 'Пожаловаться']) {
    expect(within(article).getByRole('button', { name })).toBeTruthy()
  }
})

test('давить начали, когда человек уже ждёт звонка: сообщить можно, не отменяя просьбу', async () => {
  server(pair({ helpAsked: true }), { after: pair({ stage: 'ESCALATED', pressureReported: true }) })
  open()
  const article = await card()

  fireEvent.click(within(article).getByRole('button', { name: 'На меня давят или мне страшно' }))
  await confirmWith('Сообщить')

  await waitFor(() => expect(changes()).toEqual([['POST', '/api/v1/pairs/3/help', { pressure: true }]]))
  await waitFor(() => expect(status(article).textContent).toMatch(/Вы сообщили, что на вас давят/))
})

test('пара закрылась раньше, чем главный менеджер позвонил: сообщившему сказано, что звонок всё равно будет', async () => {
  server(closed({ pressureReported: true }))
  open()

  const article = (await screen.findByRole('heading', { name: 'Анкета №12' })).closest('article') as HTMLElement
  expect(status(article).textContent).toBe('Пара закрыта.')
  expect(within(article).getByText('Вы сообщали, что на вас давят. Пара закрыта, но главный менеджер всё равно свяжется с вами.')).toBeTruthy()
  cleanup()

  // Второму человеку в той же закрытой паре об этом не говорится ничего
  server(closed())
  open()
  const plain = (await screen.findByRole('heading', { name: 'Анкета №12' })).closest('article') as HTMLElement
  expect(plain.textContent).not.toMatch(/давят|менеджер/)
})

test('после обмена телефонами о давлении уже не сообщают: в помощи один выбор и подсказка, что делать', async () => {
  server(introduced({ myCompanionPhone: '+996555111222' }))
  open()
  const article = await card()

  expect(within(article).getByRole('link', { name: '+996 700 000 001' }).getAttribute('href')).toBe('tel:+996700000001')
  // Свой номер родственника виден и после обмена: его видит второй человек
  expect(within(article).getByText(/второй человек видит телефон вашего родственника/).textContent).toBe(
    'Вместе с вашим номером второй человек видит телефон вашего родственника: +996 555 111 222',
  )
  const steps = within(article).getAllByRole('listitem')
  expect(steps.map((step) => step.className)).toEqual(['done', 'done', 'done'])
  // О давлении здесь уже не спрашивают
  expect(within(article).getByText('Нужен совет?')).toBeTruthy()
  expect(article.textContent).not.toContain('Сомневаетесь или на вас давят?')
  fireEvent.click(within(article).getByRole('button', { name: 'Позвать менеджера' }))

  expect(within(article).getByRole('button', { name: /Нужен совет или помощь/ })).toBeTruthy()
  expect(within(article).queryByRole('button', { name: /На меня давят/ })).toBeNull()
  expect(within(article).getByText(/пару можно остановить кнопкой «Остановить», а этого человека — заблокировать или пожаловаться/)).toBeTruthy()
  // Срока у такой пары нет — и про срок ничего не сказано
  expect(article.textContent).not.toMatch(/Срок решения/)
})

test('«Вы встретились?»: ответ уходит одним нажатием', async () => {
  server(introduced({ askMet: true }), { after: introduced() })
  open()
  const article = await card()

  expect(within(article).getByRole('heading', { name: 'Вы встретились?' })).toBeTruthy()
  press(within(article).getByRole('button', { name: 'Ещё нет' }))

  await waitFor(() => expect(changes()).toEqual([['POST', '/api/v1/pairs/3/met', { answer: 'NOT_YET' }]]))
  expect((await within(article).findByRole('status')).textContent).toBe('Спасибо, ответ записан.')
  expect(within(article).queryByRole('heading', { name: 'Вы встретились?' })).toBeNull()
  await waitFor(() => expect(document.activeElement).toBe(status(article)))
})

test('ответ «Вы встретились?» в паре, которую уже закрыли: сказано, что пара изменилась, и она перечитана', async () => {
  // Такой отказ приходит с кодом 404: пары «с открытыми телефонами» под этим номером уже нет
  server(introduced({ askMet: true }), { fail: { status: 404, code: 'pair.not_found' }, meanwhile: closed() })
  open()
  const article = await card()

  fireEvent.click(within(article).getByRole('button', { name: 'Да' }))

  expect((await within(article).findByRole('alert')).textContent).toBe('Пара изменилась, пока страница была открыта. Ниже — как она выглядит сейчас.')
  await waitFor(() => expect(status(article).textContent).toBe('Пара закрыта.'))
  expect(within(article).queryByRole('heading', { name: 'Вы встретились?' })).toBeNull()
})

test('жалоба отправлена: формы больше нет, итог — в карточке, фокус не потерян', async () => {
  server(pair())
  open()
  const article = await card()

  fireEvent.click(within(article).getByRole('button', { name: 'Пожаловаться' }))
  press(within(article).getByRole('button', { name: 'Отправить жалобу' }))

  expect((await within(article).findByRole('status')).textContent).toMatch(/^Жалоба отправлена/)
  expect(changes()).toEqual([['POST', '/api/v1/reports', { profileNumber: 12, reason: 'PRESSURE', text: '' }]])
  expect(within(article).queryByRole('button', { name: 'Отправить жалобу' })).toBeNull()
  // Нажатая кнопка исчезла вместе с формой: фокус — на строке о паре
  await waitFor(() => expect(document.activeElement).toBe(status(article)))
})

test('жалоба не ушла: форма на месте, фокус снова на «Отправить жалобу»; отправленная дважды — один запрос', async () => {
  server(pair(), { fail: { status: 500, code: 'internal' } })
  open()
  const article = await card()
  fireEvent.click(within(article).getByRole('button', { name: 'Пожаловаться' }))
  const send = within(article).getByRole('button', { name: 'Отправить жалобу' })

  press(send)
  // Нетерпеливый Enter в поле формы, пока ответа нет
  fireEvent.submit(send.closest('form') as HTMLFormElement)

  expect((await within(article).findByRole('alert')).textContent).toBe('Что-то пошло не так. Попробуйте ещё раз.')
  expect(changes()).toHaveLength(1)
  await waitFor(() => expect(document.activeElement).toBe(send))
})

test('сватовство отмечают оба: первый ждёт подтверждения и может снять отметку', async () => {
  server(introduced(), { after: introduced({ engagedByMe: true }) })
  open()
  const article = await card()

  fireEvent.click(within(article).getByRole('button', { name: 'Мы договорились' }))
  const dialog = await screen.findByRole('dialog')
  expect(within(dialog).getByText(/Когда это отметите вы оба, ваши анкеты закроются для подбора/)).toBeTruthy()
  // Номер из карточки пропадёт — об этом сказано до нажатия
  expect(within(dialog).getByText(/Телефон, имя и фото в этой карточке после этого не показываются — сохраните номер у себя/)).toBeTruthy()
  fireEvent.click(within(dialog).getByRole('button', { name: 'Мы договорились' }))

  await waitFor(() => expect(changes()).toEqual([['POST', '/api/v1/pairs/3/engaged', undefined]]))
  expect(await within(article).findByRole('heading', { name: 'Ждём второго человека' })).toBeTruthy()
  expect(within(article).getByRole('status').textContent).toBe('Отметка поставлена.')
  expect(within(article).queryByRole('button', { name: 'Мы договорились' })).toBeNull()

  server(introduced({ engagedByMe: true }), { after: introduced() })
  fireEvent.click(within(article).getByRole('button', { name: 'Снять отметку' }))
  await waitFor(() => expect(changes()).toContainEqual(['DELETE', '/api/v1/pairs/3/engaged', undefined]))
  expect((await within(article).findByRole('status')).textContent).toBe('Отметка снята.')
  expect(within(article).getByRole('button', { name: 'Мы договорились' })).toBeTruthy()
})

test('сватовство отметил второй человек: страница спрашивает и ждёт подтверждения', async () => {
  const asked = introduced({ engagedByOther: true })
  server(asked, { after: { ...asked, stage: 'ENGAGED', other: null, phone: null } })
  open()
  const article = await card()

  expect(within(article).getByRole('heading', { name: 'Вы договорились о сватовстве или никахе?' })).toBeTruthy()
  expect(within(article).getByText(/телефон, имя и фото в этой карточке больше не будут показаны\. Если нет — ничего не нажимайте/)).toBeTruthy()
  fireEvent.click(within(article).getByRole('button', { name: 'Да, это так' }))
  await confirmWith('Мы договорились')

  await waitFor(() => expect(changes()).toEqual([['POST', '/api/v1/pairs/3/engaged', undefined]]))
  expect(await screen.findByText(/Поздравляем! Ваши анкеты закрыты/)).toBeTruthy()
})

test('запоздавший ответ со списком пар не затирает более свежий', async () => {
  let current = pair({ agreed: true })
  let release = () => undefined as void
  let asked = 0
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    if (url === '/api/v1/auth/me') return respond(200, { id: 7, role: 'PARTICIPANT', mustChangePassword: false })
    if (url === '/api/v1/notifications/unread') return respond(200, { unread: 0 })
    if (url === '/api/v1/pairs') {
      asked += 1
      if (asked !== 2) return respond(200, [current])
      // Второй ответ задержался в сети. В нём пара ещё такая, какой была до отзыва согласия
      const old = JSON.stringify([current])
      return new Promise<Response>((resolve) => {
        release = () => resolve(new Response(old, { status: 200 }))
      })
    }
    if (options?.method === 'DELETE') current = pair()
    return options?.method ? respond(204) : respond(200, [])
  })
  open()
  const article = await card()

  // После жалобы страница перечитывает пары — этот ответ и задержался
  fireEvent.click(within(article).getByRole('button', { name: 'Пожаловаться' }))
  fireEvent.click(within(article).getByRole('button', { name: 'Отправить жалобу' }))
  await within(article).findByText(/^Жалоба отправлена/)
  await waitFor(() => expect(asked).toBe(2))
  fireEvent.click(within(article).getByRole('button', { name: 'Отозвать согласие' }))
  expect(await within(article).findByRole('button', { name: 'Обменяться телефонами' })).toBeTruthy()
  expect(asked).toBe(3)

  await act(async () => {
    release()
    await new Promise((resolve) => setTimeout(resolve, 20))
  })

  expect(within(article).getByRole('button', { name: 'Обменяться телефонами' })).toBeTruthy()
  expect(within(article).queryByRole('button', { name: 'Отозвать согласие' })).toBeNull()
})

test('пары не открылись: ошибка на месте списка', async () => {
  fetchMock.mockImplementation((url: string) => {
    if (url === '/api/v1/auth/me') return respond(200, { id: 7, role: 'PARTICIPANT', mustChangePassword: false })
    if (url === '/api/v1/notifications/unread') return respond(200, { unread: 0 })
    if (url === '/api/v1/pairs') return respond(500, { code: 'internal' })
    return respond(200, [])
  })
  open()

  expect((await screen.findByRole('alert')).textContent).toBe('Что-то пошло не так. Попробуйте ещё раз.')
  expect(reads()).toBe(1)
})

test('по-киргизски кнопки и стадии пары переведены', async () => {
  server(pair({ agreed: true, helpAsked: true }))
  await i18n.changeLanguage('ky')
  open()
  const article = await card()

  expect(status(article).textContent).toMatch(/Экинчи адам макул болору менен номерлер экөөңүзгө тең ачылат/)
  expect(within(article).getByText(/^5-январь, \d\d:00 чейин чечүү керек\. Ошол убакытка чейин/)).toBeTruthy()
  expect(within(article).getByRole('button', { name: 'Макулдукту кайтарып алуу' })).toBeTruthy()
  expect(within(article).getByRole('button', { name: 'Өтүнүчтү жокко чыгаруу' })).toBeTruthy()
  expect(within(article).getByRole('button', { name: 'Мага кысым көрсөтүп жатышат же корком' })).toBeTruthy()
  expect(within(article).getByText('Чечим күтүлүүдө')).toBeTruthy()
})
