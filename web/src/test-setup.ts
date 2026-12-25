// Настоящий браузер снимает фокус с кнопки, которая стала выключенной (disabled): фокус уходит на
// <body> и сам не возвращается. jsdom так не делает, и тест «фокус не потерян» проходил бы там, где в
// браузере фокус теряется. Повторяем поведение браузера для всех тестов
import { afterEach, beforeEach } from 'vitest'

let fixup: MutationObserver | undefined

beforeEach(() => {
  fixup = new MutationObserver(() => {
    const active = document.activeElement
    if (active instanceof HTMLElement && active !== document.body && active.matches(':disabled')) active.blur()
  })
  fixup.observe(document, { attributes: true, attributeFilter: ['disabled'], subtree: true })
})

afterEach(() => fixup?.disconnect())
