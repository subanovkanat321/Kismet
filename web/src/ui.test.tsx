import { act, renderHook } from '@testing-library/react'
import { afterEach, expect, test } from 'vitest'
import { ApiError } from './api'
import i18n from './i18n'
import { useErrorText } from './ui'

afterEach(async () => {
  await i18n.changeLanguage('ru')
})

// Страницы ставят эту функцию в зависимости своей загрузки (useCallback(load, [errorText])).
// Новая функция при каждой отрисовке делала бы новой и загрузку: эффект, который от неё
// зависит, запрашивал бы данные снова и снова
test('текст ошибки: функция одна и та же, пока язык не сменился', async () => {
  const wrongPassword = new ApiError(401, { code: 'auth.invalid' })
  const { result, rerender } = renderHook(() => useErrorText())
  const russian = result.current
  expect(russian(wrongPassword)).toBe('Неверный телефон или пароль.')

  rerender()
  expect(result.current).toBe(russian)

  await act(() => i18n.changeLanguage('ky'))
  expect(result.current).not.toBe(russian)
  expect(result.current(wrongPassword)).toBe('Телефон же сырсөз туура эмес.')
  // Ошибка без кода с сервера и не ошибка сервера вовсе — общий текст
  expect(result.current(new ApiError(500, {}))).toBe('Бир нерсе туура эмес болду. Кайра аракет кылыңыз.')
  expect(result.current(new Error('boom'))).toBe('Бир нерсе туура эмес болду. Кайра аракет кылыңыз.')
})
