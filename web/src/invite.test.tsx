import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import App from './App'
import i18n from './i18n'

// Заявка на приглашение и ссылка с готовым кодом — без сервера: fetch подменён.
const fetchMock = vi.fn()

function respond(status: number, body?: unknown) {
  return Promise.resolve(new Response(body === undefined ? null : JSON.stringify(body), { status }))
}

function open(path: string) {
  window.history.pushState({}, '', path)
  render(<App />)
}

function posts(url: string) {
  return fetchMock.mock.calls
    .filter(([calledUrl, options]) => calledUrl === url && options?.method === 'POST')
    .map(([, options]) => JSON.parse(options.body))
}

/** Что «отвечает сервер» на заявку; по умолчанию — принял. */
let answer: () => Promise<Response>

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock)
  vi.stubGlobal('scrollTo', vi.fn())
  answer = () => respond(204)
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    if (url === '/api/v1/invite-requests' && options?.method === 'POST') return answer()
    if (url === '/api/v1/auth/me') return respond(200, { id: null, role: null, mustChangePassword: false })
    if (url === '/api/v1/consents/texts') {
      return respond(200, [{ purpose: 'PROFILE', version: 1, textRu: 'Согласие на анкету', textKy: 'Анкетага макулдук' }])
    }
    return respond(404, {})
  })
})

afterEach(async () => {
  cleanup()
  fetchMock.mockReset()
  await i18n.changeLanguage('ru')
})

function fillRequest() {
  fireEvent.change(screen.getByLabelText(/^Имя/), { target: { value: 'Айгуль' } })
  fireEvent.change(screen.getByLabelText(/^Телефон/), { target: { value: '0700 123 456' } })
  fireEvent.click(screen.getByLabelText('Женщина'))
  fireEvent.click(screen.getByRole('checkbox'))
}

test('заявка на приглашение: имя, телефон, пол и согласие уходят на сервер; человек видит, что будет дальше', async () => {
  open('/invite')
  await screen.findByRole('heading', { level: 1, name: 'Заявка на приглашение' })
  fillRequest()
  fireEvent.click(screen.getByRole('button', { name: 'Оставить заявку' }))

  await screen.findByRole('heading', { level: 1, name: 'Заявка принята' })
  // Поле-ловушку человек не заполнял: оно уходит пустым
  expect(posts('/api/v1/invite-requests')).toEqual([{ name: 'Айгуль', phone: '0700 123 456', sex: 'FEMALE', consent: true, website: '' }])
  // Номер показан обратно: так человек заметит опечатку
  expect(screen.getByRole('status').textContent).toBe('Менеджер свяжется с вами по номеру 0700 123 456 и даст код приглашения.')
  // И срок хранения — тот, что в коде сервера
  expect(screen.getByText(/Заявка хранится 30 дней/)).toBeTruthy()

  // Ошибся в номере — форма возвращается заполненной
  fireEvent.click(screen.getByRole('button', { name: 'Исправить номер и отправить снова' }))
  expect((screen.getByLabelText(/^Телефон/) as HTMLInputElement).value).toBe('0700 123 456')
  expect((screen.getByLabelText(/^Имя/) as HTMLInputElement).value).toBe('Айгуль')
})

test('заявка: отказ сервера показан словами, форма остаётся на месте', async () => {
  answer = () => respond(422, { code: 'name.invalid' })
  open('/invite')
  await screen.findByRole('heading', { level: 1, name: 'Заявка на приглашение' })
  fillRequest()
  fireEvent.click(screen.getByRole('button', { name: 'Оставить заявку' }))

  expect((await screen.findByRole('alert')).textContent).toBe('Напишите имя буквами, от 2 до 40 знаков — без цифр и ссылок.')
  expect(screen.getByRole('heading', { level: 1, name: 'Заявка на приглашение' })).toBeTruthy()

  // «Нужно согласие» в общем словаре сказано про регистрацию — здесь свой текст, про заявку
  answer = () => respond(422, { code: 'consent.required' })
  fireEvent.click(screen.getByRole('button', { name: 'Оставить заявку' }))
  await waitFor(() => expect(screen.getByRole('alert').textContent).toBe('Без вашего согласия мы не можем сохранить имя и телефон.'))
})

test('поле-ловушка: убрано от человека, а вписанное в него уходит на сервер, который такую заявку не сохранит', async () => {
  open('/invite')
  await screen.findByRole('heading', { level: 1, name: 'Заявка на приглашение' })
  const trap = document.querySelector<HTMLInputElement>('input[name="comment"]')
  // С клавиатуры на него не попасть, программа чтения с экрана его не называет
  expect(trap?.tabIndex).toBe(-1)
  expect(trap?.closest('[aria-hidden="true"]')).toBeTruthy()

  fillRequest()
  fireEvent.change(trap as HTMLInputElement, { target: { value: 'http://spam.example' } })
  fireEvent.click(screen.getByRole('button', { name: 'Оставить заявку' }))
  await screen.findByRole('heading', { level: 1, name: 'Заявка принята' })
  expect(posts('/api/v1/invite-requests')[0].website).toBe('http://spam.example')
})

test('со страницы регистрации есть дорога к заявке, а со страницы заявки — к регистрации', async () => {
  open('/register')
  await screen.findByRole('heading', { level: 1, name: 'Регистрация' })
  expect(screen.getByRole('link', { name: 'Оставьте заявку' }).getAttribute('href')).toBe('/invite')

  fireEvent.click(screen.getByRole('link', { name: 'Оставьте заявку' }))
  await screen.findByRole('heading', { level: 1, name: 'Заявка на приглашение' })
  expect(screen.getByRole('link', { name: 'Зарегистрироваться' }).getAttribute('href')).toBe('/register')
})

test('ссылка от менеджера /register#invite=КОД: код уже вписан, и об этом сказано', async () => {
  open('/register#invite=ABCD-2345')
  const code = (await screen.findByLabelText(/^Код приглашения/)) as HTMLInputElement
  expect(code.value).toBe('ABCD-2345')
  expect(screen.getByText('Код из ссылки уже вписан.')).toBeTruthy()

  // Человек исправил код — подсказка снова обычная
  fireEvent.change(code, { target: { value: 'ZZZZ-9999' } })
  expect(screen.queryByText('Код из ссылки уже вписан.')).toBeNull()
  expect(screen.getByText(/Код дают менеджеры/)).toBeTruthy()
})

test('без кода в ссылке поле пустое', async () => {
  open('/register')
  const code = (await screen.findByLabelText(/^Код приглашения/)) as HTMLInputElement
  expect(code.value).toBe('')
  expect(screen.queryByText('Код из ссылки уже вписан.')).toBeNull()
})
