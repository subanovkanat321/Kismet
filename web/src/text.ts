// Мелкие правила «как написать»: телефон, возраст. Чистые функции — их проверяют тесты.

/** Телефон для чтения глазами: «+996700123456» → «+996 700 123 456». Другой вид номера не трогаем. */
export function phoneText(phone: string): string {
  const parts = /^\+996(\d{3})(\d{3})(\d{3})$/.exec(phone)
  return parts ? `+996 ${parts[1]} ${parts[2]} ${parts[3]}` : phone
}

/** Сколько полных лет человеку на указанный день. Дата рождения — «гггг-мм-дд». */
export function ageOn(birthDate: string, day: Date): number {
  const [year, month, date] = birthDate.split('-').map(Number)
  const hadBirthday = day.getMonth() + 1 > month || (day.getMonth() + 1 === month && day.getDate() >= date)
  return day.getFullYear() - year - (hadBirthday ? 0 : 1)
}

/**
 * Какой текст взять для возраста: «21 год», «22 года», «25 лет». В русском форма слова зависит
 * от числа; в кыргызском она одна («25 жашта»), поэтому там все три текста одинаковые.
 */
export function ageKey(age: number): 'match.age' | 'match.ageOne' | 'match.ageFew' {
  const last = age % 10
  const teens = age % 100 >= 11 && age % 100 <= 14
  if (teens || last === 0 || last >= 5) return 'match.age'
  return last === 1 ? 'match.ageOne' : 'match.ageFew'
}

export type Lang = 'ru' | 'ky'

// Названия месяцев и дней недели держим у себя: не каждый браузер знает кыргызский,
// и тогда вместо «22-декабрь» человек видел бы «December 22».
const months: Record<Lang, string[]> = {
  ru: ['января', 'февраля', 'марта', 'апреля', 'мая', 'июня', 'июля', 'августа', 'сентября', 'октября', 'ноября', 'декабря'],
  ky: ['январь', 'февраль', 'март', 'апрель', 'май', 'июнь', 'июль', 'август', 'сентябрь', 'октябрь', 'ноябрь', 'декабрь'],
}
const weekdays: Record<Lang, string[]> = {
  ru: ['воскресенье', 'понедельник', 'вторник', 'среда', 'четверг', 'пятница', 'суббота'],
  ky: ['жекшемби', 'дүйшөмбү', 'шейшемби', 'шаршемби', 'бейшемби', 'жума', 'ишемби'],
}
const thousand: Record<Lang, string> = { ru: 'тыс.', ky: 'миң' }

const two = (value: number) => String(value).padStart(2, '0')

/** День и месяц словами: «22 декабря» по-русски, «22-декабрь» по-кыргызски. */
export function dayText(date: Date, language: Lang): string {
  const month = months[language][date.getMonth()]
  return language === 'ky' ? `${date.getDate()}-${month}` : `${date.getDate()} ${month}`
}

/** Дата числами — «22.12.2026»; со временем — «22 декабря, 23:39». Время — по часам человека. */
export function dateText(date: Date, language: Lang, withTime = false): string {
  return withTime
    ? `${dayText(date, language)}, ${two(date.getHours())}:${two(date.getMinutes())}`
    : `${two(date.getDate())}.${two(date.getMonth() + 1)}.${date.getFullYear()}`
}

/** Сколько подождать: до двух минут — в секундах («45 с»), дольше — в минутах («15 мин»). */
export function waitText(seconds: number, language: Lang): string {
  if (seconds < 120) return language === 'ky' ? `${seconds} секунд` : `${seconds} с`
  const minutes = Math.ceil(seconds / 60)
  return language === 'ky' ? `${minutes} мүнөт` : `${minutes} мин`
}

/** День недели с датой: «Вторник, 22 декабря». */
export function weekdayText(date: Date, language: Lang): string {
  const day = weekdays[language][date.getDay()]
  return `${day[0].toUpperCase()}${day.slice(1)}, ${dayText(date, language)}`
}

/** Число для плитки: 1284 → «1 284», 12 900 → «12,9 тыс.» (длинное число в плитку не помещается). */
export function countText(value: number, language: Lang): string {
  if (value < 10000) return String(value).replace(/\B(?=(\d{3})+$)/g, '\u00a0')
  const short = (Math.round(value / 100) / 10).toString().replace('.', ',')
  return `${short}\u00a0${thousand[language]}`
}
