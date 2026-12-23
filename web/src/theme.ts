import { useSyncExternalStore } from 'react'

/**
 * Оформление сайта. Их два: зелёное и розовое. Выбор хранится на устройстве человека
 * (localStorage), а не на сервере: это вкус, а не данные. Само переключение — один атрибут
 * data-theme на <html>; все цвета и формы для него заданы в styles/tokens.css.
 */
export const themes = ['emerald', 'rose'] as const
export type Theme = (typeof themes)[number]

const STORAGE_KEY = 'kismet.theme'
const DEFAULT: Theme = 'emerald'

function isTheme(value: unknown): value is Theme {
  return themes.includes(value as Theme)
}

function saved(): Theme {
  // В режиме «инкогнито» некоторые браузеры запрещают хранилище — тогда просто тема по умолчанию
  try {
    const value = localStorage.getItem(STORAGE_KEY)
    return isTheme(value) ? value : DEFAULT
  } catch {
    return DEFAULT
  }
}

let current: Theme = saved()
const listeners = new Set<() => void>()

function apply(theme: Theme) {
  const root = document.documentElement
  root.dataset.theme = theme
  // Значок во вкладке браузера — в цветах выбранного оформления
  root.querySelector<HTMLLinkElement>('link[rel="icon"]')?.setAttribute('href', `/favicon-${theme}.svg`)
}

export function getTheme(): Theme {
  return current
}

export function setTheme(theme: Theme) {
  if (theme === current) return
  current = theme
  try {
    localStorage.setItem(STORAGE_KEY, theme)
  } catch {
    // Не сохранилось — выбор действует до закрытия вкладки
  }
  apply(theme)
  listeners.forEach((listener) => listener())
}

function subscribe(listener: () => void) {
  listeners.add(listener)
  return () => listeners.delete(listener)
}

/** Текущее оформление. Компонент перерисуется, когда человек его сменит. */
export function useTheme(): Theme {
  return useSyncExternalStore(subscribe, getTheme)
}

// Сменили оформление в другой вкладке — эта вкладка подхватывает
window.addEventListener('storage', (event) => {
  if (event.key !== STORAGE_KEY || !isTheme(event.newValue) || event.newValue === current) return
  current = event.newValue
  apply(current)
  listeners.forEach((listener) => listener())
})

// Выполняется при загрузке модуля, то есть до первой отрисовки: страница сразу в нужных цветах.
// Встроенным скриптом в index.html это сделать нельзя: такие скрипты запрещает политика сайта (CSP).
apply(current)
