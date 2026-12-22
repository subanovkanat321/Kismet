import { expect, test } from 'vitest'
import { ky } from './ky'
import { ru } from './ru'

function flatten(value: unknown, prefix = ''): Record<string, string> {
  if (typeof value === 'string') return { [prefix]: value }
  return Object.entries(value as Record<string, unknown>).reduce(
    (all, [key, nested]) => ({ ...all, ...flatten(nested, prefix ? `${prefix}/${key}` : key) }),
    {},
  )
}

// Тип Messages ловит пропущенный ключ при сборке; этот тест ловит пустой перевод
// и потерянную подстановку вроде {{seconds}}
test('у каждого русского текста есть непустой киргизский с теми же подстановками', () => {
  const russian = flatten(ru)
  const kyrgyz = flatten(ky)
  expect(Object.keys(kyrgyz).sort()).toEqual(Object.keys(russian).sort())
  for (const [key, text] of Object.entries(kyrgyz)) {
    expect(text.trim(), key).not.toBe('')
    expect(text.match(/{{\w+}}/g)?.sort(), key).toEqual(russian[key].match(/{{\w+}}/g)?.sort())
  }
})
