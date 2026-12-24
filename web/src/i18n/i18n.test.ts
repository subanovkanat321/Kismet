import { expect, test } from 'vitest'
import { BRAND } from '../brandName'
import i18n from './index'
import { ky } from './ky'
import { ru } from './ru'

function flatten(value: unknown, prefix = ''): Record<string, string> {
  if (typeof value === 'string') return { [prefix]: value }
  return Object.entries(value as Record<string, unknown>).reduce(
    (all, [key, nested]) => ({ ...all, ...flatten(nested, prefix ? `${prefix}/${key}` : key) }),
    {},
  )
}

// Исходники сервера: Vite отдаёт каждый файл текстом (?raw). Путь — от этого файла до src/main/java.
const serverSources = import.meta.glob<string>('../../../src/main/java/**/*.java', {
  query: '?raw',
  import: 'default',
  eager: true,
})

/**
 * Коды ошибок, которыми отвечает сервер. В его коде это строка сразу после статуса ответа:
 * ApiProblem.exception(HttpStatus.CONFLICT, "invite.invalid").
 */
function serverErrorCodes(): string[] {
  const codes = new Set<string>()
  for (const source of Object.values(serverSources)) {
    for (const [, code] of source.matchAll(/HttpStatus\.[A-Z_]+,\s*"([a-z_]+(?:\.[a-z_0-9]+)+)"/g)) codes.add(code)
  }
  return [...codes].sort()
}

// Код без текста человек видит как «Что-то пошло не так» — и не понимает, что ему делать.
// Новый код на сервере без строки в словаре этот тест не пропустит.
test('у каждого кода ошибки сервера есть текст', () => {
  const codes = serverErrorCodes()
  // Исходники не нашлись — проверять было бы нечего, и тест «прошёл» бы впустую
  expect(codes.length).toBeGreaterThan(40)
  expect(codes.filter((code) => !(code in ru.errors))).toEqual([])
})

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

// Название сервиса задаётся в одном месте (src/main/resources/brand.yaml). В текстах оно стоит
// подстановкой {{brand}}: вписанное буквами не сменилось бы вместе с остальными
test('название сервиса в текстах — подстановкой, и i18n её заполняет', async () => {
  for (const [key, text] of Object.entries({ ...flatten(ru, 'ru'), ...flatten(ky, 'ky') })) {
    expect(/kismet/i.test(text), key).toBe(false)
  }
  expect(i18n.t('appName')).toBe(BRAND)
  expect(i18n.t('register.inviteHint')).toBe(`Код дают менеджеры ${BRAND}.`)
  // В киргизском словаре — та же подстановка
  await i18n.loadLanguages('ky')
  expect(i18n.t('appName', { lng: 'ky' })).toBe(BRAND)
  expect(i18n.t('rules.title', { lng: 'ky' })).toContain(BRAND)
})
