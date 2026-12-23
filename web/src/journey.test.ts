import { expect, test } from 'vitest'
import type { ProfileView } from './api'
import { nextStep, type Missing } from './journey'

function progress(status: ProfileView['status'], missing: Missing[] = [], hidden = false, pending = false) {
  const edits = status === 'APPROVED' ? { pending, left: 4, availableAt: null } : null
  const profile = { id: 5, status, hidden, returnReason: null, access: 'OWNER', claimed: true, claimExpiresAt: null, edits, fields: {} } as ProfileView
  return { profile, missing, answered: 0, total: 36, photos: 0 }
}

test('анкеты ещё нет — предлагаем её начать', () => {
  expect(nextStep(null)).toEqual({ todo: 'create', step: 0, fields: 0 })
})

test('пока в анкете пустые поля, тест и фото подождут', () => {
  const missing = [
    { field: 'name', code: 'required' },
    { field: 'region', code: 'required' },
    { field: '_', code: 'test.incomplete' },
    { field: '_', code: 'photo.required' },
  ]
  expect(nextStep(progress('DRAFT', missing))).toEqual({ todo: 'profile', step: 0, fields: 2 })
})

test('анкета заполнена — дальше тест, потом фото, потом отправка', () => {
  const test_ = { field: '_', code: 'test.incomplete' }
  const photo = { field: '_', code: 'photo.required' }
  const selfie = { field: '_', code: 'selfie.required' }
  expect(nextStep(progress('DRAFT', [test_, photo])).todo).toBe('test')
  expect(nextStep(progress('DRAFT', [{ field: '_', code: 'consent.religion_required' }, selfie])).todo).toBe('test')
  expect(nextStep(progress('DRAFT', [photo, selfie]))).toMatchObject({ todo: 'photos', step: 2 })
  expect(nextStep(progress('DRAFT', [selfie])).todo).toBe('photos')
  expect(nextStep(progress('DRAFT'))).toMatchObject({ todo: 'submit', step: 3 })
})

test('возвращённая анкета: сначала исправить поля, потом отправить заново', () => {
  expect(nextStep(progress('RETURNED', [{ field: 'about', code: 'required' }]))).toMatchObject({ todo: 'returned', step: 0 })
  expect(nextStep(progress('RETURNED'))).toMatchObject({ todo: 'returned', step: 3 })
  // Не хватает только фото — ведём туда, где это исправить, а не просто в анкету
  expect(nextStep(progress('RETURNED', [{ field: '_', code: 'photo.required' }])).todo).toBe('photos')
})

test('на проверке ждём, после одобрения — подбор; скрытую анкету никому не предлагают', () => {
  expect(nextStep(progress('SUBMITTED'))).toMatchObject({ todo: 'review', step: 3 })
  expect(nextStep(progress('APPROVED'))).toMatchObject({ todo: 'approved', step: 4 })
  expect(nextStep(progress('APPROVED', [], true))).toMatchObject({ todo: 'hidden', step: 4 })
})

test('после изменения ответов кандидатов нет до утра — к ним не зовём', () => {
  expect(nextStep(progress('APPROVED', [], false, true))).toMatchObject({ todo: 'updating', step: 4 })
  // Скрытая анкета важнее: человека и так никому не предлагают
  expect(nextStep(progress('APPROVED', [], true, true))).toMatchObject({ todo: 'hidden', step: 4 })
})
