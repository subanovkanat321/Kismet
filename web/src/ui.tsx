import { useEffect, useRef, type InputHTMLAttributes, type ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { ApiError } from './api'
import { languageNames, languages } from './i18n'
import { ky } from './i18n/ky'
import { ru } from './i18n/ru'

/**
 * Текст ошибки для человека: по коду с сервера, на выбранном языке. Берём прямо из словаря,
 * а не через t(): в кодах есть точки («auth.invalid»), которые i18next принял бы за вложенность.
 */
export function useErrorText() {
  const { i18n } = useTranslation()
  return (error: unknown): string => {
    const texts: Record<string, string> = (i18n.language === 'ky' ? ky : ru).errors
    if (!(error instanceof ApiError)) return texts.unknown
    const text = texts[error.code] ?? texts.unknown
    return text.replace('{{seconds}}', String(error.retryAfterSeconds ?? ''))
  }
}

/** Выполнить один раз при открытии экрана (обычно — загрузить данные). */
export function useOnMount(effect: () => void) {
  const first = useRef(effect)
  useEffect(() => {
    first.current()
  }, [])
}

export function Field({ label, hint, ...input }: { label: string; hint?: string } & InputHTMLAttributes<HTMLInputElement>) {
  return (
    <label className="field">
      <span>{label}</span>
      <input {...input} />
      {hint && <small>{hint}</small>}
    </label>
  )
}

export function Check({ label, ...input }: { label: ReactNode } & InputHTMLAttributes<HTMLInputElement>) {
  return (
    <label className="check">
      <input type="checkbox" {...input} />
      <span>{label}</span>
    </label>
  )
}

export function ErrorText({ children }: { children?: string }) {
  return children ? (
    <p className="error" role="alert">
      {children}
    </p>
  ) : null
}

export function LanguageSwitch() {
  const { t, i18n } = useTranslation()
  return (
    <nav aria-label={t('language')} className="languages">
      {languages.map((language) => (
        <button
          key={language}
          type="button"
          aria-pressed={i18n.language === language}
          onClick={() => void i18n.changeLanguage(language)}
        >
          {languageNames[language]}
        </button>
      ))}
    </nav>
  )
}

/** Словарь анкеты на выбранном языке — для ключей с точками и для списков вариантов. */
export function useProfileTexts() {
  const { i18n } = useTranslation()
  return (i18n.language === 'ky' ? ky : ru).profile
}

/** Дата так, как её пишут на выбранном языке. */
export function useDateText() {
  const { i18n } = useTranslation()
  return (iso: string, withTime = false) => {
    const locale = i18n.language === 'ky' ? 'ky-KG' : 'ru-RU'
    const date = new Date(iso)
    return withTime
      ? date.toLocaleString(locale, { day: 'numeric', month: 'long', hour: '2-digit', minute: '2-digit' })
      : date.toLocaleDateString(locale)
  }
}
