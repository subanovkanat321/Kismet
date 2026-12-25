// Заполняет демонстрационный стенд (compose.demo.yaml) вымышленными людьми — теми же запросами, что и сайт.
// Запускается один раз; если демо-люди уже есть, ничего не делает.
import zlib from 'node:zlib'

const BASE = process.env.BASE || 'http://web'
const MAIL = process.env.MAIL || 'http://mail:8025'
const TUNNEL = process.env.TUNNEL || 'http://tunnel:2000'
const PASSWORD = '12345678'
const CHIEF = { email: 'admin@a.kg', password: '1234567890' }

const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

// «Браузер»: помнит cookie и возвращает токен CSRF заголовком
function client() {
  const jar = new Map()
  async function request(method, path, body) {
    if (method !== 'GET' && !jar.has('XSRF-TOKEN')) await request('GET', '/api/v1/auth/me')
    const headers = { Cookie: [...jar].map(([k, v]) => `${k}=${v}`).join('; ') }
    if (method !== 'GET') headers['X-XSRF-TOKEN'] = decodeURIComponent(jar.get('XSRF-TOKEN') ?? '')
    let payload
    if (body instanceof FormData) payload = body
    else if (body !== undefined) {
      headers['Content-Type'] = 'application/json'
      payload = JSON.stringify(body)
    }
    const response = await fetch(BASE + path, { method, headers, body: payload })
    for (const line of response.headers.getSetCookie()) {
      const [pair] = line.split(';')
      const at = pair.indexOf('=')
      const value = pair.slice(at + 1)
      if (value) jar.set(pair.slice(0, at), value)
      else jar.delete(pair.slice(0, at))
    }
    const text = await response.text()
    if (!response.ok) throw Object.assign(new Error(`${method} ${path} → ${response.status} ${text}`), { status: response.status })
    return text ? JSON.parse(text) : null
  }
  return {
    get: (path) => request('GET', path),
    post: (path, body) => request('POST', path, body),
    put: (path, body) => request('PUT', path, body),
  }
}

// ── Картинка вместо фото: силуэт на цветном фоне (настоящих лиц здесь нет)
const crcTable = Array.from({ length: 256 }, (_, n) => {
  let c = n
  for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1
  return c >>> 0
})
function chunk(type, data) {
  const body = Buffer.concat([Buffer.from(type), data])
  let crc = 0xffffffff
  for (const byte of body) crc = crcTable[(crc ^ byte) & 0xff] ^ (crc >>> 8)
  const out = Buffer.alloc(body.length + 8)
  out.writeUInt32BE(data.length, 0)
  body.copy(out, 4)
  out.writeUInt32BE((crc ^ 0xffffffff) >>> 0, body.length + 4)
  return out
}
function picture([r, g, b]) {
  const width = 600
  const height = 800
  const rows = Buffer.alloc((width * 3 + 1) * height)
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      const head = ((x - 300) / 130) ** 2 + ((y - 310) / 160) ** 2 <= 1
      const body = ((x - 300) / 260) ** 2 + ((y - 800) / 270) ** 2 <= 1
      const [pr, pg, pb] = head || body ? [241, 224, 205] : [r, g, b]
      const at = y * (width * 3 + 1) + 1 + x * 3
      rows[at] = pr
      rows[at + 1] = pg
      rows[at + 2] = pb
    }
  }
  const header = Buffer.alloc(13)
  header.writeUInt32BE(width, 0)
  header.writeUInt32BE(height, 4)
  header.set([8, 2, 0, 0, 0], 8)
  const signature = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10])
  return Buffer.concat([signature, chunk('IHDR', header), chunk('IDAT', zlib.deflateSync(rows)), chunk('IEND', Buffer.alloc(0))])
}

// ── Люди. Все вымышленные
const people = [
  { key: 'aizhana', login: 'a', name: 'Айжана', sex: 'FEMALE', age: 25, color: [45, 122, 104], occupation: 'Врач', work: 'MEDICINE', region: 'BISHKEK', about: 'Спокойная, люблю горы и книги.' },
  { key: 'meerim', login: 'm', name: 'Мээрим', sex: 'FEMALE', age: 24, color: [168, 111, 96], occupation: 'Учитель', work: 'EDUCATION', region: 'CHUY', about: 'Преподаю в школе, люблю готовить.' },
  { key: 'bermet', login: 'b', name: 'Бермет', sex: 'FEMALE', age: 27, color: [110, 96, 150], occupation: 'Бухгалтер', work: 'FINANCE', region: 'ISSYK_KUL', about: 'Ценю семью и порядок.' },
  { key: 'azamat', login: 'z', name: 'Азамат', sex: 'MALE', age: 28, color: [68, 104, 146], occupation: 'Инженер', work: 'IT', region: 'BISHKEK', about: 'Работаю программистом, по выходным бегаю.' },
  { key: 'daniyar', login: 'd', name: 'Данияр', sex: 'MALE', age: 29, color: [120, 126, 72], occupation: 'Строитель', work: 'CONSTRUCTION', region: 'CHUY', about: 'Строю дома, хочу свой.' },
  { key: 'nurlan', login: 'n', name: 'Нурлан', sex: 'MALE', age: 26, color: [132, 90, 66], occupation: 'Предприниматель', work: 'OWN_BUSINESS', region: 'NARYN', about: 'Небольшой магазин в Бишкеке.' },
  // Остаётся в очереди на проверку: на ней можно попробовать звонок менеджера
  { key: 'gulnara', login: 'g', name: 'Гульнара', sex: 'FEMALE', age: 26, color: [58, 130, 150], occupation: 'Дизайнер', work: 'SERVICES', region: 'BISHKEK', about: 'Рисую и путешествую.', pending: true },
].map((p, i) => ({ ...p, email: `${p.login}@a.kg`, phone: `070000010${i}` }))

const profileFields = (p) => ({
  name: p.name, sex: p.sex, birthDate: `${new Date().getFullYear() - p.age - 1}-01-15`,
  heightCm: p.sex === 'MALE' ? 176 : 164, weightKg: p.sex === 'MALE' ? 72 : 55,
  region: p.region, district: 'Центральный', birthRegion: p.region, education: 'HIGHER', school: null, workField: p.work, occupation: p.occupation,
  languages: ['KYRGYZ', 'RUSSIAN'], preferredLanguage: 'RUSSIAN', maritalStatus: 'NEVER_MARRIED', children: 'NONE', readyToMarry: 'IN_6_MONTHS',
  futureLiving: 'CITY', topValues: ['FAMILY', 'EDUCATION', 'HEALTH'], ownMeans: 'INCOME_NO_HOME', partnerMeans: 'NOT_IMPORTANT',
  partnerAgeFrom: 21, partnerAgeTo: 35, partnerMarital: ['NEVER_MARRIED'], partnerWithChildren: false,
  partnerReligionLevels: ['BELIEVER_NOT_PRACTISING', 'PARTLY_PRACTISING', 'FULLY_PRACTISING'], partnerRegions: [], about: p.about, healthNote: null,
})

async function emailCode(email, after) {
  for (let i = 0; i < 100; i++) {
    const list = await (await fetch(`${MAIL}/api/v1/search?query=${encodeURIComponent('to:' + email)}&limit=1`)).json()
    const found = list.messages?.[0]
    if (found && new Date(found.Created).getTime() >= after) {
      const full = await (await fetch(`${MAIL}/api/v1/message/${found.ID}`)).json()
      return full.Text.match(/\b\d{6}\b/)[0]
    }
    await sleep(200)
  }
  throw new Error('письмо с кодом не пришло: ' + email)
}

async function register(chief, person, seed) {
  const me = client()
  const invite = await chief.post('/api/admin/v1/invites')
  const form = { inviteCode: invite.code, email: person.email, phone: person.phone, password: PASSWORD, forRelative: false,
    adult: true, notMarried: true, consents: ['PROFILE', 'PHOTO', 'RELIGION'], language: 'ru' }
  const before = Date.now() - 5000
  await me.post('/api/v1/auth/register/code', form)
  await me.post('/api/v1/auth/register', { ...form, emailCode: await emailCode(person.email, before) })

  const profile = await me.post('/api/v1/profiles')
  await me.put(`/api/v1/profiles/${profile.id}`, profileFields(person))
  for (let round = 0; round < 3; round++) {
    const test = await me.get(`/api/v1/profiles/${profile.id}/questions`)
    for (const item of test.items.filter((i) => !i.answer)) {
      const max = item.question.kind === 'SCALE5' ? 5 : item.question.options.length
      // Основные ответы у всех совпадают (чтобы люди подходили друг другу), часть — различается
      const value = item.question.id > 12 && (item.question.id + seed) % 4 === 0 ? 4 : 2
      await me.put(`/api/v1/profiles/${profile.id}/answers/${item.question.id}`, {
        value: Math.min(value, max), importance: item.question.asksImportance ? 1 : null })
    }
  }
  for (const selfie of [false, true]) {
    const form = new FormData()
    form.append('file', new Blob([picture(person.color)], { type: 'image/png' }), 'photo.png')
    await me.post(`/api/v1/profiles/${profile.id}/photos?selfie=${selfie}`, form)
  }
  await me.post(`/api/v1/profiles/${profile.id}/submit`)
  console.log(`анкета: ${person.name}`)
  return { ...person, id: profile.id, me }
}

// Как менеджер: открыть номер, отметить звонок, одобрить
async function approve(chief, id) {
  const { phone } = await chief.get(`/api/admin/v1/reviews/${id}/phone`)
  await chief.post(`/api/admin/v1/reviews/${id}/phone/confirm`, { phone })
  await chief.post(`/api/admin/v1/reviews/${id}/approve`)
}

// Подбор считается в фоне после одобрения
async function interest(from, to) {
  for (let i = 0; i < 120; i++) {
    const list = await from.me.get('/api/v1/candidates')
    if (list.candidates?.some((c) => c.profile?.number === to.id)) return from.me.post(`/api/v1/candidates/${to.id}/interest`)
    await sleep(1000)
  }
  throw new Error(`${from.name} не видит среди кандидатов: ${to.name}`)
}

async function main() {
  console.log('Жду, пока приложение запустится…')
  const chief = client()
  for (let i = 0; ; i++) {
    try {
      await chief.get('/api/v1/auth/me')
      break
    } catch (e) {
      if (i > 180) throw e
      await sleep(2000)
    }
  }
  try {
    await chief.post('/api/admin/v1/auth/login', CHIEF)
  } catch {
    throw new Error('не вошёл менеджер: осталась база от прошлого запуска. Начните заново: docker compose -f compose.demo.yaml down -v')
  }

  try {
    const first = client()
    await first.post('/api/v1/auth/login', { email: people[0].email, password: PASSWORD })
    // Пара Айжаны создаётся последней: нет пары — прошлый запуск оборвался на середине
    if ((await first.get('/api/v1/pairs')).length === 0) {
      throw new Error('демо-данные заполнены не до конца. Начните заново: docker compose -f compose.demo.yaml down -v')
    }
    console.log('Демо-данные уже есть, ничего не меняю.')
    return await finish()
  } catch (e) {
    if (e.status !== 401 && e.status !== 422) throw e
  }

  const made = {}
  for (const [index, person] of people.entries()) {
    made[person.key] = await register(chief, person, index)
    if (!person.pending) await approve(chief, made[person.key].id)
  }
  const { aizhana, meerim, azamat, daniyar } = made

  // Мээрим и Данияр: оба согласились — телефоны открыты
  await interest(daniyar, meerim)
  await interest(meerim, daniyar)
  const opened = (await daniyar.me.get('/api/v1/pairs'))[0].id
  await daniyar.me.post(`/api/v1/pairs/${opened}/phones`, {})
  await meerim.me.post(`/api/v1/pairs/${opened}/phones`, {})

  // Айжана и Азамат: интерес взаимный, Азамат уже согласился обменяться — остаётся её кнопка
  await interest(azamat, aizhana)
  await interest(aizhana, azamat)
  const waiting = (await azamat.me.get('/api/v1/pairs'))[0].id
  await azamat.me.post(`/api/v1/pairs/${waiting}/phones`, {})

  await finish()
}

// Адрес туннеля cloudflared отдаёт на служебном порту; появляется через 10–20 секунд
async function publicLink() {
  for (let i = 0; i < 30; i++) {
    try {
      const { hostname } = await (await fetch(`${TUNNEL}/quicktunnel`)).json()
      if (hostname) return `https://${hostname}`
    } catch {
      // туннель ещё поднимается
    }
    await sleep(2000)
  }
  return null
}

async function finish() {
  const link = await publicLink()
  const port = process.env.DEMO_PORT || '8080'
  const mail = process.env.DEMO_MAIL_PORT || '8025'
  console.log(`
══════════════ ДЕМО ГОТОВО ══════════════
Ссылка для телефона: ${link ?? 'не получена — смотрите: docker compose -f compose.demo.yaml logs tunnel'}
На компьютере:       http://localhost:${port}   (в той же Wi-Fi: http://<адрес-компьютера>:${port})
Письма и коды:       http://localhost:${mail}
Пароль у всех участников: ${PASSWORD}
  a@a.kg  — Айжана: есть пара, осталось нажать «Обменяться телефонами»
  m@a.kg  — Мээрим: телефоны уже открыты
  n@a.kg  — Нурлан: есть кандидаты, пары пока нет
Менеджер:        <ссылка>/admin   ${CHIEF.email} / ${CHIEF.password}
  анкета Гульнары ждёт проверки (звонок → «Номер подтверждён» → «Одобрить»)
═════════════════════════════════════════`)
}

main().catch((e) => {
  console.error('Демо-данные не созданы:', e.message)
  process.exit(1)
})
