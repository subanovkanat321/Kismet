import { cleanup, fireEvent, render, screen, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import App from '../App'
import i18n from '../i18n'
import { ky } from '../i18n/ky'
import { ru } from '../i18n/ru'

// Страницы «Ваши данные» и «Помощь» называют сроки. Правило проекта: сайт не обещает того, чего
// код не делает. Поэтому сроки здесь читаются из настоящего кода сервера: изменится число в
// коде — тест покажет, какую строку на сайте поправить.
const sources = {
  ...import.meta.glob<string>('../../../src/main/java/**/*.java', { query: '?raw', import: 'default', eager: true }),
  ...import.meta.glob<string>('../../../src/main/resources/application.yaml', { query: '?raw', import: 'default', eager: true }),
  ...import.meta.glob<string>('../../../deploy/backup.sh', { query: '?raw', import: 'default', eager: true }),
  ...import.meta.glob<string>('../../../src/main/resources/db/migration/V7__questionnaire.sql', { query: '?raw', import: 'default', eager: true }),
}

/** Число из исходника сервера: файл по концу пути, само число — первой скобкой шаблона. */
function fromServer(file: string, pattern: RegExp): number {
  const path = Object.keys(sources).find((name) => name.endsWith(file))
  if (!path) throw new Error(`Не найден файл сервера ${file}`)
  const found = pattern.exec(sources[path])
  if (!found) throw new Error(`В ${file} не найдено ${pattern}`)
  return Number(found[1])
}

const selfieDays = fromServer('MediaService.java', /SELFIE_KEPT = Duration\.ofDays\((\d+)\)/)
const claimDays = fromServer('ProfileService.java', /CLAIM_PERIOD = Duration\.ofDays\((\d+)\)/)
const requestDays = fromServer('application.yaml', /keep-for: (\d+)d/)
const codeMinutes = fromServer('EmailCodes.java', /VALID_FOR = Duration\.ofMinutes\((\d+)\)/)
const codeTries = fromServer('EmailCodes.java', /MAX_ATTEMPTS = (\d+)/)
const letterPauseSeconds = fromServer('EmailCodes.java', /PAUSE = Duration\.ofSeconds\((\d+)\)/)
const lettersPerHour = fromServer('EmailCodes.java', /MAX_PER_HOUR = (\d+)/)
const sessionDays = fromServer('application.yaml', /timeout: (\d+)d/)
const backupDays = fromServer('backup.sh', /^MAX_DAYS=(\d+)/m)
const reviewHours = fromServer('ReviewService.java', /REVIEW_PERIOD = Duration\.ofHours\((\d+)\)/)
const reportHours = fromServer('ModerationService.java', /REPORT_PERIOD = Duration\.ofHours\((\d+)\)/)
const interestDays = fromServer('PairingService.java', /INTEREST_LIFETIME = Duration\.ofDays\((\d+)\)/)
const decisionDays = fromServer('PairingService.java', /DECISION_PERIOD = Duration\.ofDays\((\d+)\)/)
const helpHours = fromServer('PairRepository.java', /HELP_PERIOD = java\.time\.Duration\.ofHours\((\d+)\)/)
const helpCalls = fromServer('HelpService.java', /MAX_ATTEMPTS = (\d+)/)

test('сроки на странице «Ваши данные» — те, по которым сервер на самом деле стирает', () => {
  for (const [texts, days, minutes] of [
    [ru.privacy.keep, 'дней', 'минут'],
    [ky.privacy.keep, 'күн', 'мүнөт'],
  ] as const) {
    expect(texts.selfie.term).toContain(`${selfieDays} ${days}`)
    expect(texts.claim.term).toContain(`${claimDays} ${days}`)
    expect(texts.request.term).toContain(`${requestDays} ${days}`)
    expect(texts.code.term).toContain(`${codeMinutes} ${minutes}`)
    expect(texts.session.term).toContain(`${sessionDays} ${days}`)
    expect(texts.backup.term).toContain(`${backupDays} ${days}`)
  }
})

test('форма заявки называет тот же срок хранения, что и сервер', () => {
  expect(ru.inviteRequest.consent).toContain(`${requestDays} дней`)
  expect(ru.inviteRequest.next[2]).toContain(`${requestDays} дней`)
  expect(ky.inviteRequest.consent).toContain(`${requestDays} күндөн`)
  expect(ky.inviteRequest.next[2]).toContain(`${requestDays} күн`)
})

test('«Помощь» называет те же числа, что и сервер: письма с кодом, проверка анкеты, жалоба', () => {
  // Числа в ответе про письмо написаны словами («через минуту», «пяти в час», «пять попыток»):
  // если число в коде изменится, слова в словаре нужно переписать — тест об этом напомнит
  expect([letterPauseSeconds, lettersPerHour, codeTries]).toEqual([60, 5, 5])
  expect(ru.help.login[2].a).toContain('через минуту')
  expect(ru.help.login[2].a).toContain('не больше пяти в час')
  expect(ru.help.login[2].a).toContain('пять попыток')
  expect(ru.help.login[2].a).toContain(`${codeMinutes} минут`)
  expect(ky.help.login[2].a).toContain(`${codeMinutes} мүнөт`)

  expect(ru.help.profile[2].a).toContain(`${reviewHours} часа`)
  expect(ky.help.profile[2].a).toContain(`${reviewHours} саат`)
  expect(ru.help.people[2].a).toContain(`${reportHours} часа`)
  expect(ky.help.people[2].a).toContain(`${reportHours} саат`)
})

test('знакомство без менеджера: срок на решение, срок звонка и число попыток — как в коде сервера', () => {
  // На решение о телефонах: об этом говорит «Помощь»; в самой паре стоит дата, а не число дней
  expect(ru.help.people[3].a).toContain(`На решение ${decisionDays} дней`)
  expect(ky.help.people[3].a).toContain(`Чечүүгө ${decisionDays} күн`)
  // Интерес без ответа
  expect(ru.match.pendingLead).toContain(`Каждый ждёт ${interestDays} дней`)
  expect(ky.match.pendingLead).toContain(`Ар бири ${interestDays} күн`)
  // Позвали менеджера: сколько у него на звонок
  for (const text of [ru.pairs.help.adviceNote, ru.pairs.help.asked]) expect(text).toContain(`${helpHours} часа`)
  for (const text of [ky.pairs.help.adviceNote, ky.pairs.help.asked]) expect(text).toContain(`${helpHours} саат`)
  // «Трижды» написано словом: изменится число попыток в коде — слово нужно переписать
  expect(helpCalls).toBe(3)
  expect(ru.inbox.codes['pair.help_unreached']).toContain('трижды')
  expect(ky.inbox.codes['pair.help_unreached']).toContain('үч жолу')
})

/** Текст файла сервера по концу пути. */
function serverFile(file: string): string {
  const path = Object.keys(sources).find((name) => name.endsWith(file))
  if (!path) throw new Error(`Не найден файл сервера ${file}`)
  return sources[path]
}

test('числа первого экрана главной — как на сервере: сколько вопросов в тесте и сколько кандидатов показывается', () => {
  // Вопросы теста заведены миграцией: считаем строки её вставки
  const seed = serverFile('V7__questionnaire.sql')
  const from = seed.indexOf('insert into questions (')
  const rows = seed.slice(from, seed.indexOf('update questions', from)).match(/^\s*(?:values )?\(\d+, '[A-Z_]+', '[A-Z0-9_]+', (?:true|false),/gm)
  const shown = fromServer('Matching.java', /int SHOWN = (\d+)/)
  expect(rows?.length).toBeGreaterThan(0)

  for (const texts of [ru, ky]) {
    expect(texts.landing.trust.questions.value).toBe(String(rows?.length))
    expect(texts.landing.trust.candidates.value).toBe(String(shown))
  }
})

test('«Ваши данные» обещают запись в журнале ровно там, где сервер её делает: телефон в анкете и в паре — да, в заявке — нет', () => {
  // Менеджер открыл дело по просьбе о помощи и получил ссылку согласия для анкеты от родственника — запись есть
  expect(serverFile('HelpService.java')).toContain('audit.record(manager.id(), "phone.viewed_by_manager"')
  expect(serverFile('ClaimService.java')).toContain('audit.record(manager.id(), "claim.link_issued"')
  // Очередь заявок на приглашение показывает телефон сразу, без записи о просмотре. Появится запись —
  // текст можно будет упростить до «каждое открытие»; пока её нет, обещать её нельзя
  const queue = /List<Item> queue\(CurrentUser manager\) \{([\s\S]*?)\n\t\}\n/.exec(serverFile('InviteRequestService.java'))
  expect(queue).not.toBeNull()
  expect(queue![1]).toContain('phoneSealed')
  expect(queue![1]).not.toContain('audit.record')

  expect(ru.privacy.see.manager.what).toContain('В двух последних случаях каждое открытие номера записывается в журнал.')
  expect(ru.privacy.see.manager.what).not.toContain('Каждое открытие записывается')
  expect(ky.privacy.see.manager.what).toContain('Акыркы эки учурда номердин ар бир ачылышы журналга жазылат.')
})

// ── Сами страницы ────────────────────────────────────────────────────────────

const fetchMock = vi.fn()

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock)
  vi.stubGlobal('scrollTo', vi.fn())
  fetchMock.mockImplementation(() =>
    Promise.resolve(new Response(JSON.stringify({ id: null, role: null, mustChangePassword: false }), { status: 200 })),
  )
})

afterEach(async () => {
  cleanup()
  fetchMock.mockReset()
  await i18n.changeLanguage('ru')
})

function open(path: string) {
  window.history.pushState({}, '', path)
  render(<App />)
}

test('«Ваши данные»: четыре раздела, у каждого срока — и что хранится, и сколько', async () => {
  open('/privacy')
  await screen.findByRole('heading', { level: 1, name: 'Ваши данные — простыми словами' })
  expect(screen.getAllByRole('heading', { level: 2 }).map((heading) => heading.textContent)).toEqual([
    'Что мы спрашиваем и зачем',
    'Кто что видит',
    'Сколько хранится',
    'Как скрыть или удалить',
    // Заголовки подвала
    'Сервис',
    'Аккаунт',
  ])
  // Строка срока: название и срок стоят рядом, как термин и определение
  const selfie = screen.getByText('Селфи', { selector: 'dt' })
  expect(selfie.nextElementSibling?.textContent).toBe('30 дней после одобрения анкеты')
  // То, чего пока нет, сказано прямо, а не обещано
  expect(screen.getByText('срок назовёт юрист до запуска')).toBeTruthy()
  expect(screen.getByText(/анкеты пока вымышленные/)).toBeTruthy()
  // Во вкладке — короткое название
  expect(document.title).toContain('Ваши данные — ')
  expect(document.title).not.toContain('простыми словами')
})

test('«Помощь»: ответ открывается по нажатию, у ответа «нет кода» — ссылка на заявку', async () => {
  open('/help')
  await screen.findByRole('heading', { level: 1, name: 'Помощь' })
  const login = within(screen.getByRole('region', { name: 'Вход и регистрация' }))
  const question = login.getByText('У меня нет кода приглашения')
  const answer = question.closest('details') as HTMLDetailsElement
  expect(answer.open).toBe(false)
  fireEvent.click(question)
  expect(within(answer).getByRole('link', { name: 'Оставить заявку' }).getAttribute('href')).toBe('/invite')
  expect(login.getByRole('link', { name: 'Сменить пароль', hidden: true }).getAttribute('href')).toBe('/reset')
  // Вопросов — столько, сколько в словаре: ни один не потерян и не показан пустым
  expect(document.querySelectorAll('main details')).toHaveLength(14)
  for (const details of document.querySelectorAll('main details')) {
    expect(details.querySelector('summary')?.textContent?.trim()).not.toBe('')
    expect(details.querySelector('p')?.textContent?.trim()).not.toBe('')
    // Ключа словаря вместо текста на экране нет
    expect(details.textContent).not.toMatch(/help\.\w+\.\d/)
  }
})

test('в подвале сайта есть дорога к «Вашим данным» и «Помощи»; страницы ссылаются друг на друга', async () => {
  open('/privacy')
  await screen.findByRole('heading', { level: 1 })
  const footer = within(screen.getByRole('contentinfo'))
  expect(footer.getByRole('link', { name: 'Ваши данные' }).getAttribute('href')).toBe('/privacy')
  expect(footer.getByRole('link', { name: 'Помощь' }).getAttribute('href')).toBe('/help')

  fireEvent.click(within(screen.getByRole('main')).getByRole('link', { name: 'Помощь' }))
  await screen.findByRole('heading', { level: 1, name: 'Помощь' })
  expect(within(screen.getByRole('main')).getByRole('link', { name: 'Ваши данные' }).getAttribute('href')).toBe('/privacy')
})
