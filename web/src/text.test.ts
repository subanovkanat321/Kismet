import { expect, test } from 'vitest'
import { ageKey, ageOn, countText, dateText, dayText, phoneText, waitText, weekdayText } from './text'

test('сколько подождать: до двух минут — секунды, дольше — минуты с округлением вверх', () => {
  expect(waitText(31, 'ru')).toBe('31 с')
  expect(waitText(119, 'ky')).toBe('119 секунд')
  expect(waitText(120, 'ru')).toBe('2 мин')
  expect(waitText(901, 'ru')).toBe('16 мин')
  expect(waitText(900, 'ky')).toBe('15 мүнөт')
})

test('телефон Кыргызстана разбит на группы, другой номер остаётся как есть', () => {
  expect(phoneText('+996700123456')).toBe('+996 700 123 456')
  expect(phoneText('+79001234567')).toBe('+79001234567')
  expect(phoneText('')).toBe('')
})

test('возраст считается по полным годам: до дня рождения — на год меньше', () => {
  expect(ageOn('2000-06-15', new Date(2026, 5, 14))).toBe(25)
  expect(ageOn('2000-06-15', new Date(2026, 5, 15))).toBe(26)
  expect(ageOn('2000-12-31', new Date(2026, 0, 1))).toBe(25)
  // 29 февраля: в невисокосный год день рождения наступает 1 марта
  expect(ageOn('2004-02-29', new Date(2026, 1, 28))).toBe(21)
  expect(ageOn('2004-02-29', new Date(2026, 2, 1))).toBe(22)
})

test('слово после возраста: год, года, лет', () => {
  const word = { 'match.ageOne': 'год', 'match.ageFew': 'года', 'match.age': 'лет' }
  const said = (age: number) => `${age} ${word[ageKey(age)]}`
  expect([18, 21, 22, 24, 25, 30, 31, 33, 40, 51].map(said)).toEqual([
    '18 лет', '21 год', '22 года', '24 года', '25 лет', '30 лет', '31 год', '33 года', '40 лет', '51 год',
  ])
  // 11–14 — всегда «лет», и после сотни тоже
  expect([11, 12, 14, 111, 112].map(said)).toEqual(['11 лет', '12 лет', '14 лет', '111 лет', '112 лет'])
})

test('даты пишутся своими словами на обоих языках и не зависят от браузера', () => {
  const day = new Date(2026, 11, 22, 9, 5)
  expect(dayText(day, 'ru')).toBe('22 декабря')
  expect(dayText(day, 'ky')).toBe('22-декабрь')
  expect(dateText(day, 'ru')).toBe('22.12.2026')
  expect(dateText(new Date(2027, 0, 5), 'ky')).toBe('05.01.2027')
  expect(dateText(day, 'ru', true)).toBe('22 декабря, 09:05')
  expect(dateText(day, 'ky', true)).toBe('22-декабрь, 09:05')
  expect(weekdayText(day, 'ru')).toBe('Вторник, 22 декабря')
  expect(weekdayText(day, 'ky')).toBe('Шейшемби, 22-декабрь')
})

test('большое число сокращается, чтобы поместиться в плитку', () => {
  expect(countText(0, 'ru')).toBe('0')
  expect(countText(999, 'ru')).toBe('999')
  expect(countText(1284, 'ru')).toBe('1\u00a0284')
  expect(countText(12900, 'ru')).toBe('12,9\u00a0тыс.')
  expect(countText(20000, 'ky')).toBe('20\u00a0миң')
})
