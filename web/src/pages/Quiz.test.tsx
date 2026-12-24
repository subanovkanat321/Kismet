import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import App from '../App'
import i18n from '../i18n'

// Страница теста. Сервера нет: fetch подменён, каждый тест сам говорит, что «ответил сервер».
const fetchMock = vi.fn()

function respond(status: number, body?: unknown) {
  return Promise.resolve(new Response(body === undefined ? null : JSON.stringify(body), { status }))
}

/** Ответ, который придёт, когда тест скажет: так видно, что происходит, пока запрос в пути. */
function later() {
  let send: (response: Response) => void = () => undefined
  const response = new Promise<Response>((resolve) => (send = resolve))
  return { response, send: (status: number, body?: unknown) => send(new Response(body === undefined ? null : JSON.stringify(body), { status })) }
}

const participant = { id: 7, role: 'PARTICIPANT', mustChangePassword: false }
type Routes = (url: string, options?: RequestInit) => Promise<Response> | undefined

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

function requestsTo(url: string, method: string) {
  return fetchMock.mock.calls.filter(([calledUrl, options]) => calledUrl === url && (options?.method ?? 'GET') === method)
}

const bodies = (url: string) => requestsTo(url, 'PUT').map(([, options]) => JSON.parse(options.body))

function question(id: number, textRu: string, asksImportance = false) {
  return { id, section: 'FAMILY', kind: 'SCALE5', textRu, textKy: textRu, asksImportance, options: [] }
}

const children = question(1, 'Я хочу детей')
const soon = question(5, 'Детей хочу в первые годы брака', true)
const forgive = question(22, 'Я легко прощаю обиды')

function view(items: { question: ReturnType<typeof question>; answer: { value: number; importance: number | null } | null }[]) {
  return {
    items,
    total: items.length,
    answered: items.filter((item) => item.answer).length,
    religionConsentNeeded: false,
    ownerOnlyHidden: false,
    edits: null,
  }
}

/** Варианты ответа на вопрос с таким текстом, по порядку шкалы. */
async function optionsOf(text: string) {
  const heading = await screen.findByRole('heading', { level: 3, name: text })
  return within(heading.closest('article') as HTMLElement).getAllByRole('radio') as HTMLInputElement[]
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

test('ответ сохранён: счётчик и отметка берутся из ответа сервера, тест заново не загружается', async () => {
  server((url, options) => {
    if (url === '/api/v1/profiles/5/answers/22' && options?.method === 'PUT') {
      return respond(200, { total: 2, answered: 1, listChanged: false, edits: null })
    }
    if (url === '/api/v1/profiles/5/questions') {
      return respond(200, view([{ question: children, answer: null }, { question: forgive, answer: null }]))
    }
    return undefined
  })
  open('/profile/5/test')
  expect(await screen.findByText('Отвечено 0 из 2')).toBeTruthy()

  fireEvent.click((await optionsOf('Я легко прощаю обиды'))[3])

  expect(await screen.findByText('Отвечено 1 из 2')).toBeTruthy()
  expect(bodies('/api/v1/profiles/5/answers/22')).toEqual([{ value: 4, importance: null }])
  // Вопрос отмечен как отвеченный, выбор на месте
  const answered = (await optionsOf('Я легко прощаю обиды'))[3]
  expect(answered.checked).toBe(true)
  expect(answered.closest('article')?.className).toContain('answered')
  // Один запрос теста на всю страницу: раньше он повторялся после каждого ответа
  expect(requestsTo('/api/v1/profiles/5/questions', 'GET')).toHaveLength(1)
})

test('ответ открыл новые вопросы: список загружается заново', async () => {
  let opened = false
  server((url, options) => {
    if (url === '/api/v1/profiles/5/answers/1' && options?.method === 'PUT') {
      opened = true
      return respond(200, { total: 2, answered: 1, listChanged: true, edits: null })
    }
    if (url === '/api/v1/profiles/5/questions') {
      return respond(
        200,
        view(
          opened
            ? [{ question: children, answer: { value: 4, importance: null } }, { question: soon, answer: null }]
            : [{ question: children, answer: null }],
        ),
      )
    }
    return undefined
  })
  open('/profile/5/test')
  expect(await screen.findByText('Отвечено 0 из 1')).toBeTruthy()

  fireEvent.click((await optionsOf('Я хочу детей'))[3])

  expect(await screen.findByRole('heading', { level: 3, name: 'Детей хочу в первые годы брака' })).toBeTruthy()
  expect(screen.getByText('Отвечено 1 из 2')).toBeTruthy()
  expect(requestsTo('/api/v1/profiles/5/questions', 'GET')).toHaveLength(2)
})

test('два быстрых ответа на один вопрос уходят по очереди, и сохраняется последний', async () => {
  const first = later()
  let puts = 0
  server((url, options) => {
    if (url === '/api/v1/profiles/5/answers/22' && options?.method === 'PUT') {
      puts++
      return puts === 1 ? first.response : respond(200, { total: 1, answered: 1, listChanged: false, edits: null })
    }
    if (url === '/api/v1/profiles/5/questions') return respond(200, view([{ question: forgive, answer: null }]))
    return undefined
  })
  open('/profile/5/test')

  const options = await optionsOf('Я легко прощаю обиды')
  fireEvent.click(options[0])
  await waitFor(() => expect(requestsTo('/api/v1/profiles/5/answers/22', 'PUT')).toHaveLength(1))
  // Первый ответ ещё в пути, а человек уже передумал. Варианты не выключены — выбор принят…
  expect(options[4].disabled).toBe(false)
  fireEvent.click(options[4])
  expect(options[4].checked).toBe(true)
  // …но второй запрос ждёт ответа на первый: иначе они могли бы дойти до сервера не по порядку.
  // Даём ему время уйти, если бы он не ждал
  await new Promise((done) => setTimeout(done, 30))
  expect(requestsTo('/api/v1/profiles/5/answers/22', 'PUT')).toHaveLength(1)

  first.send(200, { total: 1, answered: 1, listChanged: false, edits: null })

  await waitFor(() => expect(bodies('/api/v1/profiles/5/answers/22')).toEqual([{ value: 1, importance: null }, { value: 5, importance: null }]))
  await screen.findByText('Отвечено 1 из 1')
  expect((await optionsOf('Я легко прощаю обиды'))[4].checked).toBe(true)
  expect((await optionsOf('Я легко прощаю обиды'))[0].checked).toBe(false)
})

test('первый из двух ответов не сохранился: ошибка показана, а новый выбор остаётся и сохраняется', async () => {
  const first = later()
  const second = later()
  let puts = 0
  server((url, options) => {
    if (url === '/api/v1/profiles/5/answers/22' && options?.method === 'PUT') {
      puts++
      return puts === 1 ? first.response : second.response
    }
    if (url === '/api/v1/profiles/5/questions') return respond(200, view([{ question: forgive, answer: { value: 2, importance: null } }]))
    return undefined
  })
  open('/profile/5/test')

  const options = await optionsOf('Я легко прощаю обиды')
  fireEvent.click(options[0])
  await waitFor(() => expect(requestsTo('/api/v1/profiles/5/answers/22', 'PUT')).toHaveLength(1))
  fireEvent.click(options[4])

  first.send(500, { code: 'server.error' })

  // Об отказе сказано у вопроса. Но сброшен только первый выбор: второй уже стоит в очереди,
  // остаётся отмеченным и уходит следом
  expect(await screen.findByRole('alert')).toBeTruthy()
  await waitFor(() => expect(bodies('/api/v1/profiles/5/answers/22')).toHaveLength(2))
  expect((await optionsOf('Я легко прощаю обиды'))[4].checked).toBe(true)

  second.send(200, { total: 1, answered: 1, listChanged: false, edits: null })

  // Второй выбор сохранён — прежний отказ с экрана убран
  await waitFor(() => expect(screen.queryByRole('alert')).toBeNull())
  expect((await optionsOf('Я легко прощаю обиды'))[4].checked).toBe(true)
})

const staleNote = 'Список вопросов изменился, но загрузить его не удалось. Проверьте связь и повторите.'

// Раньше список скачивался после каждого ответа, и один сбой исправлялся следующим ответом.
// Теперь он скачивается, только когда сервер говорит «список изменился»: сбой нужно запомнить
test('ответ изменил список, а скачать его не вышло: сказано у счётчика, следующий ответ берёт список заново', async () => {
  let asked = 0
  server((url, options) => {
    if (url === '/api/v1/profiles/5/answers/1' && options?.method === 'PUT') {
      return respond(200, { total: 3, answered: 1, listChanged: true, edits: null })
    }
    if (url === '/api/v1/profiles/5/answers/22' && options?.method === 'PUT') {
      return respond(200, { total: 3, answered: 2, listChanged: false, edits: null })
    }
    if (url === '/api/v1/profiles/5/questions') {
      asked++
      if (asked === 1) return respond(200, view([{ question: children, answer: null }, { question: forgive, answer: null }]))
      // Связь пропала ровно на этот запрос
      if (asked === 2) return respond(503)
      return respond(
        200,
        view([
          { question: children, answer: { value: 1, importance: null } },
          { question: soon, answer: null },
          { question: forgive, answer: { value: 4, importance: null } },
        ]),
      )
    }
    return undefined
  })
  open('/profile/5/test')
  expect(await screen.findByText('Отвечено 0 из 2')).toBeTruthy()

  fireEvent.click((await optionsOf('Я хочу детей'))[0])

  // Счётчик уже новый, вопросы прежние — и об этом сказано там же, где счётчик
  const note = await screen.findByText(staleNote)
  expect(note.closest('[role="alert"]')?.closest('.quiz-progress')).toBeTruthy()
  expect(screen.getByText('Отвечено 1 из 3')).toBeTruthy()
  expect(screen.getAllByRole('heading', { level: 3 })).toHaveLength(2)

  // Следующий ответ сам по себе списка не меняет, но список устарел — он скачивается заново
  fireEvent.click((await optionsOf('Я легко прощаю обиды'))[3])

  expect(await screen.findByRole('heading', { level: 3, name: 'Детей хочу в первые годы брака' })).toBeTruthy()
  expect(screen.getByText('Отвечено 2 из 3')).toBeTruthy()
  expect(screen.queryByText(staleNote)).toBeNull()
  expect(requestsTo('/api/v1/profiles/5/questions', 'GET')).toHaveLength(3)
})

test('список устарел: «тест пройден» не показан; «Повторить» скачивает список, второе нажатие ничего не шлёт', async () => {
  let asked = 0
  const retried = later()
  server((url, options) => {
    if (url === '/api/v1/profiles/5/answers/22' && options?.method === 'PUT') {
      return respond(200, { total: 1, answered: 1, listChanged: true, edits: null })
    }
    if (url === '/api/v1/profiles/5/questions') {
      asked++
      if (asked === 1) return respond(200, view([{ question: forgive, answer: null }]))
      if (asked === 2) return respond(503)
      return retried.response
    }
    return undefined
  })
  open('/profile/5/test')
  fireEvent.click((await optionsOf('Я легко прощаю обиды'))[3])

  expect(await screen.findByText(staleNote)).toBeTruthy()
  // Отвечено 1 из 1, но список мог измениться: пока он не скачан, «тест пройден» не говорим
  expect(screen.getByText('Отвечено 1 из 1')).toBeTruthy()
  expect(screen.queryByText(/Тест пройден/)).toBeNull()

  const retry = screen.getByRole('button', { name: 'Повторить' })
  fireEvent.click(retry)
  fireEvent.click(retry)
  await waitFor(() => expect(requestsTo('/api/v1/profiles/5/questions', 'GET')).toHaveLength(3))
  retried.send(200, view([{ question: forgive, answer: { value: 4, importance: null } }]))

  expect(await screen.findByText(/Тест пройден/)).toBeTruthy()
  expect(screen.queryByText(staleNote)).toBeNull()
  expect(requestsTo('/api/v1/profiles/5/questions', 'GET')).toHaveLength(3)
})

test('вопрос скрылся и вернулся: начатый по нему выбор не стоит отмеченным', async () => {
  let wantsChildren = true
  server((url, options) => {
    if (url === '/api/v1/profiles/5/answers/1' && options?.method === 'PUT') {
      wantsChildren = JSON.parse(String(options.body)).value === 4
      return respond(200, { total: wantsChildren ? 2 : 1, answered: 1, listChanged: true, edits: null })
    }
    if (url === '/api/v1/profiles/5/questions') {
      const first = { question: children, answer: { value: wantsChildren ? 4 : 1, importance: null } }
      return respond(200, view(wantsChildren ? [first, { question: soon, answer: null }] : [first]))
    }
    return undefined
  })
  open('/profile/5/test')

  // Вопрос с «важностью»: выбран только ответ — на сервер он ещё не ушёл
  fireEvent.click((await optionsOf('Детей хочу в первые годы брака'))[2])
  expect((await optionsOf('Детей хочу в первые годы брака'))[2].checked).toBe(true)

  fireEvent.click((await optionsOf('Я хочу детей'))[0])
  await waitFor(() => expect(screen.queryByRole('heading', { level: 3, name: 'Детей хочу в первые годы брака' })).toBeNull())
  fireEvent.click((await optionsOf('Я хочу детей'))[3])

  for (const option of await optionsOf('Детей хочу в первые годы брака')) expect(option.checked).toBe(false)
})

test('согласие на вопросы о религии: второе нажатие, пока идёт запрос, ничего не отправляет', async () => {
  const consent = later()
  let given = false
  server((url, options) => {
    if (url === '/api/v1/consents/RELIGION' && options?.method === 'PUT') return consent.response
    if (url === '/api/v1/profiles/5/questions') {
      return respond(200, { ...view([{ question: forgive, answer: null }]), religionConsentNeeded: !given })
    }
    return undefined
  })
  open('/profile/5/test')

  const button = (await screen.findByRole('button', { name: 'Согласиться' })) as HTMLButtonElement
  fireEvent.click(button)
  await waitFor(() => expect(button.disabled).toBe(true))
  fireEvent.click(button)

  given = true
  consent.send(204)

  await waitFor(() => expect(screen.queryByRole('button', { name: 'Согласиться' })).toBeNull())
  // Второй запрос, если бы он был, ушёл бы следом за первым: даём ему на это время
  await new Promise((done) => setTimeout(done, 30))
  expect(requestsTo('/api/v1/consents/RELIGION', 'PUT')).toHaveLength(1)
})
