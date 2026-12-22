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

  constructor(status: number, body: Record<string, unknown>) {
    const code = typeof body.code === 'string' ? body.code : `http.${status}`
    super(code)
    this.status = status
    this.code = code
    this.fields = Array.isArray(body.errors) ? (body.errors as { field: string; code: string }[]) : []
    this.retryAfterSeconds = typeof body.retryAfterSeconds === 'number' ? body.retryAfterSeconds : undefined
  }
}

function csrfToken(): string | undefined {
  return document.cookie
    .split('; ')
    .find((cookie) => cookie.startsWith('XSRF-TOKEN='))
    ?.slice('XSRF-TOKEN='.length)
}

async function request<T>(method: string, url: string, body?: unknown): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json' }
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const token = csrfToken()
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

async function upload<T>(url: string, file: File): Promise<T> {
  const form = new FormData()
  form.append('file', file)
  const token = csrfToken()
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

export interface ProfileView {
  id: number
  status: ProfileStatus
  returnReason: string | null
  hidden: boolean
  access: ProfileAccess
  claimed: boolean
  claimExpiresAt: string | null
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
}

export interface PhotoItem {
  id: number
  selfie: boolean
  present: boolean
}
