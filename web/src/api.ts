// Обёртка над fetch для нашего API.
// - Cookie сессии браузер шлёт сам (тот же сайт).
// - Токен CSRF читаем из cookie XSRF-TOKEN и возвращаем заголовком: так сервер отличает
//   наш фронт от чужого сайта.
// - Ошибка сервера приходит с постоянным полем code; текст для человека берём из переводов.

export class ApiError extends Error {
  readonly status: number
  readonly code: string
  readonly fields: { field: string; code: string }[]
  readonly retryAfterSeconds?: number
  /** Для «changes.limit»: с какого времени снова можно менять ответы. */
  readonly availableAt?: string

  constructor(status: number, body: Record<string, unknown>) {
    const code = typeof body.code === 'string' ? body.code : `http.${status}`
    super(code)
    this.status = status
    this.code = code
    this.fields = Array.isArray(body.errors) ? (body.errors as { field: string; code: string }[]) : []
    this.retryAfterSeconds = typeof body.retryAfterSeconds === 'number' ? body.retryAfterSeconds : undefined
    this.availableAt = typeof body.availableAt === 'string' ? body.availableAt : undefined
  }
}

function csrfToken(): string | undefined {
  return document.cookie
    .split('; ')
    .find((cookie) => cookie.startsWith('XSRF-TOKEN='))
    ?.slice('XSRF-TOKEN='.length)
}

/**
 * Токен CSRF сервер кладёт в cookie при первом же ответе. Если его ещё нет (страница только
 * открылась, а человек уже нажал кнопку), сначала получаем его лёгким запросом — иначе сервер
 * отклонил бы отправку формы.
 */
async function ensureCsrfToken(): Promise<string | undefined> {
  if (!csrfToken()) {
    await fetch('/api/v1/auth/me', { credentials: 'same-origin' }).catch(() => undefined)
  }
  return csrfToken()
}

async function request<T>(method: string, url: string, body?: unknown): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json' }
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const token = method === 'GET' ? undefined : await ensureCsrfToken()
  if (method !== 'GET' && token) headers['X-XSRF-TOKEN'] = decodeURIComponent(token)

  let response: Response
  try {
    response = await fetch(url, {
      method,
      headers,
      credentials: 'same-origin',
      body: body === undefined ? undefined : JSON.stringify(body),
    })
  } catch {
    throw new ApiError(0, { code: 'network' })
  }
  const text = await response.text()
  let json: unknown = undefined
  if (text) {
    try {
      json = JSON.parse(text)
    } catch {
      json = undefined
    }
  }
  if (!response.ok) {
    throw new ApiError(response.status, (json ?? {}) as Record<string, unknown>)
  }
  return json as T
}

/**
 * Лимит сервера на файл — 12 МБ (deploy/nginx). Килобайт запаса — на служебные строки запроса
 * вокруг файла.
 */
const MAX_UPLOAD_BYTES = 12 * 1024 * 1024 - 1024

async function upload<T>(url: string, file: File): Promise<T> {
  // Проверяем до отправки: иначе человек сначала отправил бы весь файл через мобильный интернет
  // и только потом узнал, что он не подходит. Ответ — тот же, что дал бы сервер
  if (file.size > MAX_UPLOAD_BYTES) throw new ApiError(413, {})
  const form = new FormData()
  form.append('file', file)
  const token = await ensureCsrfToken()
  let response: Response
  try {
    response = await fetch(url, {
      method: 'POST',
      headers: token ? { 'X-XSRF-TOKEN': decodeURIComponent(token) } : {},
      credentials: 'same-origin',
      body: form,
    })
  } catch {
    throw new ApiError(0, { code: 'network' })
  }
  const json: unknown = await response.json().catch(() => ({}))
  if (!response.ok) throw new ApiError(response.status, (json ?? {}) as Record<string, unknown>)
  return json as T
}

export const api = {
  upload,
  get: <T>(url: string) => request<T>('GET', url),
  post: <T>(url: string, body?: unknown) => request<T>('POST', url, body),
  put: <T>(url: string, body?: unknown) => request<T>('PUT', url, body),
  delete: <T>(url: string) => request<T>('DELETE', url),
}

export type Role = 'PARTICIPANT' | 'REPRESENTATIVE' | 'MANAGER' | 'CHIEF_MANAGER'
export type Sex = 'MALE' | 'FEMALE'
export type Purpose = 'PROFILE' | 'RELIGION' | 'HEALTH' | 'PHOTO'

export interface Me {
  id: number | null
  role: Role | null
  mustChangePassword: boolean
}

export interface AdminMe {
  id: number | null
  role: Role | null
  managesSex: Sex | null
  totpSetupRequired: boolean
}

export interface ConsentText {
  purpose: Purpose
  version: number
  textRu: string
  textKy: string
}

export type ProfileStatus = 'DRAFT' | 'SUBMITTED' | 'APPROVED' | 'RETURNED'
export type ProfileAccess = 'OWNER' | 'REPRESENTATIVE_EDIT' | 'REPRESENTATIVE_VIEW'

/** Поля анкеты. Всё необязательно: анкета сохраняется по ходу заполнения. */
export interface ProfileFields {
  name: string | null
  sex: Sex | null
  birthDate: string | null
  heightCm: number | null
  weightKg: number | null
  region: string | null
  district: string | null
  birthRegion: string | null
  education: string | null
  school: string | null
  workField: string | null
  occupation: string | null
  languages: string[] | null
  maritalStatus: string | null
  children: string | null
  readyToMarry: string | null
  futureLiving: string | null
  topValues: string[] | null
  ownMeans: string | null
  partnerMeans: string | null
  partnerAgeFrom: number | null
  partnerAgeTo: number | null
  partnerMarital: string[] | null
  partnerWithChildren: boolean | null
  partnerReligionLevels: string[] | null
  partnerRegions: string[] | null
  about: string | null
  healthNote: string | null
}

/**
 * «Дни изменений» одобренной анкеты. Изменение ответа теста или пожеланий к супругу скрывает
 * кандидатов до ночного пересчёта; таких дней — не больше пяти за 30.
 */
export interface EditsState {
  /** Сегодня уже меняли: кандидаты появятся после ночного пересчёта, менять можно дальше. */
  pending: boolean
  /** Сколько дней изменений осталось в этом периоде. */
  left: number
  /** Когда снова можно будет менять, если дни кончились. */
  availableAt: string | null
}

export interface ProfileView {
  id: number
  status: ProfileStatus
  returnReason: string | null
  hidden: boolean
  access: ProfileAccess
  claimed: boolean
  claimExpiresAt: string | null
  /** Только у одобренной анкеты и только для её владельца. */
  edits: EditsState | null
  fields: ProfileFields
}

export interface Question {
  id: number
  section: 'RELIGION' | 'FAMILY' | 'CHARACTER' | 'COMMUNICATION' | 'LIVING' | 'DAILY'
  kind: 'SCALE5' | 'CHOICE'
  textRu: string
  textKy: string
  asksImportance: boolean
  options: { value: number; textRu: string; textKy: string }[]
}

export interface TestView {
  items: { question: Question; answer: { value: number; importance: number | null } | null }[]
  total: number
  answered: number
  religionConsentNeeded: boolean
  ownerOnlyHidden: boolean
  /** Только у одобренной анкеты и только для её владельца. */
  edits: EditsState | null
}

export interface PhotoItem {
  id: number
  selfie: boolean
  present: boolean
}

/** Тема карточки совпадения: вопрос теста, пункт анкеты или целый раздел. */
export interface Topic {
  section: string
  questionId: number | null
  item: string | null
}

export interface MatchCard {
  percent: number
  similar: Topic[]
  different: Topic[]
  talkAbout: Topic[]
  redFlags: Topic[]
}

/** Что видно о кандидате: без имени, веса и фото. */
export interface CandidateProfile {
  number: number
  sex: Sex
  age: number
  heightCm: number | null
  region: string | null
  birthRegion: string | null
  education: string | null
  workField: string | null
  maritalStatus: string | null
  children: string | null
  languages: string[] | null
  readyToMarry: string | null
  futureLiving: string | null
  topValues: string[] | null
}

/** После взаимного интереса: добавляются имя, вес, точное место, работа, рассказ о себе. */
export interface PairedProfile {
  general: CandidateProfile
  name: string | null
  weightKg: number | null
  district: string | null
  school: string | null
  occupation: string | null
  about: string | null
}

export interface CandidatesView {
  /** UPDATING — человек менял ответы, подбор пересчитывается до утра. */
  state: 'READY' | 'WAITING' | 'NOT_APPROVED' | 'HIDDEN' | 'UPDATING'
  gate: { open: boolean; men: number; women: number; needed: number }
  candidates: { profile: CandidateProfile; match: MatchCard }[]
}

export type PairStage = 'CALLING' | 'PAUSED' | 'ESCALATED' | 'INTRODUCED' | 'ENGAGED' | 'CLOSED'

export interface PairView {
  id: number
  stage: PairStage
  otherNumber: number
  other: PairedProfile | null
  photoIds: number[]
  match: MatchCard | null
  phone: string | null
  companionPhone: string | null
  askMet: boolean
  myMetAnswer: 'YES' | 'NO' | 'NOT_YET' | null
}

/** Прежняя мера в карточке жалобы: без текста обжалования — он менеджеру не нужен. */
export interface EarlierPenalty {
  id: number
  kind: 'WARNING' | 'RESTRICTION' | 'BAN'
  reason: string
  createdAt: string
  until: string | null
  appealStatus: 'PENDING' | 'UPHELD' | 'CANCELLED' | null
}

export interface Penalty {
  id: number
  profileId: number
  kind: 'WARNING' | 'RESTRICTION' | 'BAN'
  reason: string
  createdAt: string
  until: string | null
  appealUntil: string
  appealText: string | null
  appealStatus: 'PENDING' | 'UPHELD' | 'CANCELLED' | null
}
