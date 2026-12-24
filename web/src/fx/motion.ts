import { useSyncExternalStore, type PointerEvent as ReactPointerEvent } from 'react'

const CALM = '(prefers-reduced-motion: reduce)'

/** true, если человек попросил в настройках устройства «меньше движения». */
export function prefersCalm(): boolean {
  return typeof matchMedia === 'function' && matchMedia(CALM).matches
}

/**
 * true, пока экран подходит под условие CSS (например, '(min-width: 60rem)').
 * Нужен там, где на узком экране блок не просто прячется, а вовсе не создаётся:
 * так кольца на WebGL не занимают память телефона, на котором их не видно.
 */
export function useMedia(query: string): boolean {
  return useSyncExternalStore(
    (notify) => {
      if (typeof matchMedia !== 'function') return () => undefined
      const list = matchMedia(query)
      list.addEventListener('change', notify)
      return () => list.removeEventListener('change', notify)
    },
    () => typeof matchMedia === 'function' && matchMedia(query).matches,
    () => false,
  )
}

/**
 * Где указатель внутри плитки. Вешается один раз на весь список плиток, а нужную плитку находит
 * по атрибуту data-glow. В стиль плитки пишутся: --px и --py — точка под указателем (для
 * светового пятна), --rx и --ry — отклонение от середины от −0.5 до 0.5 (для наклона).
 * Касания пальцем пропускаем: у них нет «наведения».
 */
export function trackPointer(event: ReactPointerEvent<HTMLElement>) {
  if (event.pointerType !== 'mouse') return
  const tile = (event.target as Element).closest<HTMLElement>('[data-glow]')
  if (!tile) return
  const box = tile.getBoundingClientRect()
  const x = (event.clientX - box.left) / box.width
  const y = (event.clientY - box.top) / box.height
  tile.style.setProperty('--px', `${(x * 100).toFixed(1)}%`)
  tile.style.setProperty('--py', `${(y * 100).toFixed(1)}%`)
  tile.style.setProperty('--rx', (0.5 - y).toFixed(3))
  tile.style.setProperty('--ry', (x - 0.5).toFixed(3))
}
