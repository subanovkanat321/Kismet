import { useEffect, useRef } from 'react'
import { useSeen } from '../ui'
import { prefersCalm } from './motion'

const DURATION_MS = 1400

// Счёт идёт только там, где браузер умеет следить за появлением блока на экране
const canAnimate = typeof IntersectionObserver !== 'undefined'

/**
 * Число, которое «набегает», когда блок появляется на экране: от from до value.
 *
 * Бегущие цифры видит только глаз. Для программ чтения с экрана рядом лежит обычный невидимый
 * текст с итоговым числом: иначе она могла бы прочитать промежуточное значение.
 * Цифры меняются прямо в элементе страницы, без перерисовки React: это 60 обновлений в секунду.
 */
export function CountUp({ value, from = 0 }: { value: number; from?: number }) {
  const [element, seen] = useSeen<HTMLSpanElement>('0px')
  const digits = useRef<HTMLSpanElement>(null)
  // Где счёт невозможен или человек просил «меньше движения», сразу стоит итоговое число
  const animated = canAnimate && !prefersCalm()

  useEffect(() => {
    const node = digits.current
    if (!node || !seen || !animated) return
    let frame = 0
    const start = performance.now()
    const tick = (now: number) => {
      const part = Math.min(1, (now - start) / DURATION_MS)
      // Быстро в начале, медленно в конце: число «докатывается» до итога
      const eased = 1 - Math.pow(1 - part, 3)
      node.textContent = String(Math.round(from + (value - from) * eased))
      if (part < 1) frame = requestAnimationFrame(tick)
    }
    frame = requestAnimationFrame(tick)
    return () => cancelAnimationFrame(frame)
  }, [seen, animated, value, from])

  return (
    <span ref={element} className="countup">
      <span ref={digits} aria-hidden="true">
        {animated ? from : value}
      </span>
      <span className="visually-hidden">{value}</span>
    </span>
  )
}
