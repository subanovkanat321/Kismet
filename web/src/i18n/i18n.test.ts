import { expect, test } from 'vitest'
import { ky } from './ky'
import { ru } from './ru'

// Тип Messages ловит пропущенный ключ при сборке; этот тест ловит пустой перевод
test('у каждого русского текста есть непустой киргизский', () => {
  expect(Object.keys(ky).sort()).toEqual(Object.keys(ru).sort())
  for (const [key, text] of Object.entries(ky)) {
    expect(text.trim(), key).not.toBe('')
  }
})
