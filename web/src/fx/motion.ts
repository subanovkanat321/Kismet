import { useEffect, useRef, useSyncExternalStore, type PointerEvent as ReactPointerEvent } from 'react'

// Мышь или тачпад: только там есть «наведение», и только там сцена поворачивается за указателем
const FINE_POINTER = '(hover: hover) and (pointer: fine)'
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

const clamp = (value: number) => Math.max(-1, Math.min(1, value))

/**
 * Объём сцены: она слегка поворачивается вслед за указателем мыши.
 *
 * Хук ничего не перерисовывает в React. Он пишет в стиль элемента две переменные от −1 до 1:
 * --tx — указатель левее или правее середины сцены, --ty — выше или ниже. Сам поворот и сдвиг
 * слоёв описаны в CSS (styles/scene.css). Значения догоняют указатель плавно, кадр за кадром:
 * резкий рывок мышью не дёргает картинку.
 *
 * На сенсорных экранах и при «меньше движения» хук ничего не делает: там сцена только «дышит».
 */
export function useTilt<T extends HTMLElement>() {
  const element = useRef<T>(null)

  useEffect(() => {
    const node = element.current
    if (!node || typeof matchMedia !== 'function' || typeof IntersectionObserver === 'undefined') return
    if (!matchMedia(FINE_POINTER).matches || prefersCalm()) return

    let frame = 0
    let last = 0
    // Где указатель; null — мышь ушла из окна, и сцена возвращается в ровное положение
    let pointer: { x: number; y: number } | null = null
    let x = 0
    let y = 0

    const step = (now: number) => {
      // Сначала читаем положение сцены, потом пишем стили: так браузер пересчитывает вёрстку один раз
      let targetX = 0
      let targetY = 0
      if (pointer) {
        const box = node.getBoundingClientRect()
        // Считаем от середины сцены; половина окна в сторону — полный наклон
        targetX = clamp((pointer.x - (box.left + box.width / 2)) / (window.innerWidth / 2))
        targetY = clamp((pointer.y - (box.top + box.height / 2)) / (window.innerHeight / 2))
      }
      // Доля пути за кадр считается от времени, а не от числа кадров: на экране 120 Гц и на
      // слабом телефоне сцена догоняет указатель с одной и той же скоростью
      const ease = last ? 1 - Math.exp(-(now - last) / 150) : 0.1
      last = now
      x += (targetX - x) * ease
      y += (targetY - y) * ease
      node.style.setProperty('--tx', x.toFixed(4))
      node.style.setProperty('--ty', y.toFixed(4))
      if (Math.abs(targetX - x) + Math.abs(targetY - y) > 0.002) {
        frame = requestAnimationFrame(step)
      } else {
        frame = 0
        last = 0
      }
    }
    const wake = () => {
      if (!frame) frame = requestAnimationFrame(step)
    }

    const onMove = (event: PointerEvent) => {
      if (event.pointerType !== 'mouse') return
      pointer = { x: event.clientX, y: event.clientY }
      wake()
    }
    const onLeave = () => {
      pointer = null
      wake()
    }

    // Слушаем мышь, только пока сцена на экране: под ней длинная страница
    let listening = false
    const observer = new IntersectionObserver((entries) => {
      const visible = entries[entries.length - 1].isIntersecting
      if (visible === listening) return
      listening = visible
      if (visible) window.addEventListener('pointermove', onMove, { passive: true })
      else window.removeEventListener('pointermove', onMove)
    })
    observer.observe(node)
    document.documentElement.addEventListener('pointerleave', onLeave)

    return () => {
      observer.disconnect()
      window.removeEventListener('pointermove', onMove)
      document.documentElement.removeEventListener('pointerleave', onLeave)
      cancelAnimationFrame(frame)
    }
  }, [])

  return element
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
