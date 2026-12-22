import i18n from 'i18next'
import { initReactI18next } from 'react-i18next'
import { ky } from './ky'
import { ru } from './ru'

export const languages = ['ru', 'ky'] as const
export type Language = (typeof languages)[number]

export const languageNames: Record<Language, string> = {
  ru: 'Русский',
  ky: 'Кыргызча',
}

const STORAGE_KEY = 'kismet.language'

function savedLanguage(): Language {
  const saved = localStorage.getItem(STORAGE_KEY)
  return languages.includes(saved as Language) ? (saved as Language) : 'ru'
}

void i18n.use(initReactI18next).init({
  resources: { ru: { translation: ru }, ky: { translation: ky } },
  lng: savedLanguage(),
  // Нет перевода на киргизский — показываем русский текст, а не имя ключа
  fallbackLng: 'ru',
  // React сам экранирует текст
  interpolation: { escapeValue: false },
})

/** Язык страницы и заголовок вкладки — для программ чтения с экрана, поиска и закладок. */
function applyLanguage(language: string) {
  document.documentElement.lang = language
  document.title = `${i18n.t('appName')} — ${i18n.t('tagline')}`
}

i18n.on('languageChanged', (language) => {
  localStorage.setItem(STORAGE_KEY, language)
  applyLanguage(language)
})
applyLanguage(i18n.language)

export default i18n
