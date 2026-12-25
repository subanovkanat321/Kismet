import i18n, { type BackendModule } from 'i18next'
import { initReactI18next } from 'react-i18next'
import kyrgyzLetters from '@fontsource-variable/onest/files/onest-cyrillic-ext-wght-normal.woff2?url'
import { BRAND } from '../brandName'
import { ru, type Messages } from './ru'

export const languages = ['ru', 'ky'] as const
export type Language = (typeof languages)[number]

export const languageNames: Record<Language, string> = {
  ru: 'Русский',
  ky: 'Кыргызча',
}

const STORAGE_KEY = 'kismet.language'

/** Язык сменили в этой вкладке, а запомнить это браузер не дал (хранилище запрещено). */
let chosenUnsaved = false

/**
 * Выбирали ли язык в этом браузере: нажали кнопку языка или сайт сам перешёл на язык аккаунта.
 * Нет — сайт открыт на языке по умолчанию, и о человеке это ничего не говорит: кабинет тогда
 * берёт язык из аккаунта, а не записывает в аккаунт русский (session.tsx).
 */
export function languageChosenHere(): boolean {
  if (chosenUnsaved) return true
  try {
    return languages.includes(localStorage.getItem(STORAGE_KEY) as Language)
  } catch {
    return false
  }
}

function savedLanguage(): Language {
  // В режиме «инкогнито» некоторые браузеры запрещают хранилище — тогда язык по умолчанию
  try {
    const saved = localStorage.getItem(STORAGE_KEY)
    return languages.includes(saved as Language) ? (saved as Language) : 'ru'
  } catch {
    return 'ru'
  }
}

/**
 * Буквы ң, ө, ү лежат в отдельном файле шрифта. Основные файлы браузер начинает качать сразу
 * (index.html), а этот — только когда понадобился киргизский: вместе со словарём, чтобы к
 * появлению текста буквы уже были и не менялись на глазах.
 */
function preloadKyrgyzLetters() {
  if (document.head.querySelector(`link[rel="preload"][href="${kyrgyzLetters}"]`)) return
  const link = document.createElement('link')
  link.rel = 'preload'
  link.setAttribute('as', 'font')
  link.type = 'font/woff2'
  // Шрифты браузер запрашивает «анонимно»; без этой отметки он скачал бы файл второй раз
  link.crossOrigin = 'anonymous'
  link.href = kyrgyzLetters
  document.head.append(link)
}

/**
 * Откуда i18next берёт словарь языка, которого у него ещё нет.
 *
 * Русский словарь лежит в основном коде сайта: он нужен всем — это и язык по умолчанию, и
 * запасной текст. Киргизский — отдельный файл: браузер скачивает его, только когда он
 * понадобился (язык выбран в прошлый раз или человек нажал «Кыр»). Иначе каждый посетитель
 * качал бы оба словаря, а читал один.
 *
 * i18next сам ждёт словарь и только потом меняет язык: пока файл в пути, страница остаётся
 * на прежнем языке — без пустых мест и имён ключей.
 */
const dictionaries: BackendModule = {
  type: 'backend',
  // Словарь отдаём обещанием (Promise), а не через функцию обратного вызова
  callbackApi: false,
  init() {},
  read: (language: string) => {
    if (language !== 'ky') return {}
    preloadKyrgyzLetters()
    return withDeadline(
      import('./ky').then((module) => module.ky),
      DICTIONARY_WAIT_MS,
    )
  },
}

/**
 * Сколько ждём файл словаря. Сайт, открытый на киргизском, до словаря ничего не рисует; на
 * зависшей связи человек смотрел бы на белый лист, пока браузер сам не сдастся, — это минуты.
 * Дольше не ждём: считаем, что словарь не скачался. Сайт открывается по-русски, а «Кыр»
 * пробует снова (файл к тому времени мог уже дойти).
 */
const DICTIONARY_WAIT_MS = 10_000

/** То же обещание, но не дольше ms: потом — отказ. */
function withDeadline<T>(work: Promise<T>, ms: number): Promise<T> {
  return new Promise<T>((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('словарь не пришёл вовремя')), ms)
    work.then(
      (value) => {
        clearTimeout(timer)
        resolve(value)
      },
      (error: unknown) => {
        clearTimeout(timer)
        reject(error instanceof Error ? error : new Error(String(error)))
      },
    )
  })
}

/**
 * Словари готовы. Первая отрисовка ждёт этого (main.tsx): у сайта, открытого на киргизском,
 * до тех пор ещё нет текстов. Для русского ждать нечего — словарь уже здесь.
 * Киргизский словарь не скачался (нет связи) — готовность всё равно наступает: тексты будут
 * русскими (fallbackLng), а выбор языка сохранится до следующего открытия сайта.
 */
export const ready: Promise<unknown> = i18n
  .use(dictionaries)
  .use(initReactI18next)
  .init({
    resources: { ru: { translation: ru } },
    // Словари в коде есть не для всех языков: остальные i18next просит у dictionaries
    partialBundledLanguages: true,
    lng: savedLanguage(),
    // Нет перевода на киргизский — показываем русский текст, а не имя ключа
    fallbackLng: 'ru',
    // React сам экранирует текст. {{brand}} в любом тексте словаря — название сервиса
    interpolation: { escapeValue: false, defaultVariables: { brand: BRAND } },
  })

/** Номер последнего нажатия на кнопку языка (см. switchLanguage). */
let presses = 0

/**
 * Сменить язык по нажатию кнопки.
 *
 * Словаря может ещё не быть: киргизский скачивается при первом выборе, а без связи не скачивается
 * вовсе. Обычная смена языка (changeLanguage) неудачную загрузку не повторяет — человеку пришлось
 * бы перезагружать сайт. Поэтому словарь сначала запрашиваем сами (reloadResources пробует
 * заново при каждом вызове) и язык меняем, только когда он на месте.
 *
 * Словарь может идти долго. Если за это время человек нажал другую кнопку, действует последнее
 * нажатие: ответ на более раннее языка уже не меняет и о неудаче не сообщает.
 *
 * @returns false — словарь не скачался, язык остался прежним
 */
export async function switchLanguage(language: Language): Promise<boolean> {
  const press = ++presses
  if (!i18n.hasResourceBundle(language, 'translation')) {
    await i18n.reloadResources([language])
    if (press !== presses) return true
    if (!i18n.hasResourceBundle(language, 'translation')) return false
  }
  await i18n.changeLanguage(language)
  return true
}

/**
 * Язык текста на экране. От выбранного (i18n.language) он отличается в одном случае: словарь
 * выбранного языка не скачался, и тексты русские. Всё, что страница подбирает под язык сама, —
 * тексты вопросов и согласий с сервера, даты, числа, — идёт за этим языком: иначе на русской
 * странице стояли бы киргизские вопросы.
 */
export function shownLanguage(): Language {
  return (i18n.resolvedLanguage ?? i18n.language) === 'ky' ? 'ky' : 'ru'
}

/**
 * Словарь языка целиком — для ключей с точками внутри (коды ошибок, коды сообщений): t() принял
 * бы точку за вложенность. Словаря этого языка нет (киргизский не скачался) — отдаём русский,
 * как это делает и сам i18next.
 */
export function messages(language: string): Messages {
  return (i18n.getResourceBundle(language, 'translation') as Messages | undefined) ?? ru
}

/**
 * Заголовок вкладки на выбранном языке: «Правила — Kismet». Без названия страницы (главная и
 * пока страница загружается) — имя сайта и девиз: «Kismet — Знакомства для брака».
 * Название страницы подставляет ScrollManager (layout/site.tsx).
 */
export function tabTitle(page?: string): string {
  return page ? `${page} — ${i18n.t('appName')}` : `${i18n.t('appName')} — ${i18n.t('tagline')}`
}

/** Язык страницы и заголовок вкладки — для программ чтения с экрана, поиска и закладок. */
function applyLanguage(language: string) {
  // Язык текста на странице. Он отличается от выбранного, только если словарь выбранного языка
  // не скачался: тогда текст русский, и странице честнее называться русской
  document.documentElement.lang = i18n.resolvedLanguage ?? language
  document.title = tabTitle()
}

/** Язык сменился: запомнить его в браузере и назвать им страницу. */
function rememberLanguage(language: string) {
  try {
    localStorage.setItem(STORAGE_KEY, language)
  } catch {
    // Не сохранилось (хранилище запрещено) — выбор действует до закрытия вкладки
    chosenUnsaved = true
  }
  applyLanguage(language)
}

// О языке, с которого сайт стартовал без выбора (русский), i18next сообщает ещё внутри init() —
// до этой строки. Поэтому в браузере, где язык не выбирали, запись о языке не появляется:
// этим «не выбирали» и отличается от «выбрали русский» (languageChosenHere)
i18n.on('languageChanged', rememberLanguage)
applyLanguage(i18n.language)

export default i18n
