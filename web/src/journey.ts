import type { ProfileView } from './api'

// Путь человека от анкеты до подбора: что уже сделано и что делать дальше.
// Отдельно от экрана, чтобы правила можно было проверить тестом без браузера.

export interface Missing {
  /** Имя поля анкеты; «_» — требование вне анкеты (тест, фото, селфи). */
  field: string
  code: string
}

/** Всё, что кабинету нужно знать об анкете, чтобы показать путь и следующий шаг. */
export interface Progress {
  profile: ProfileView
  missing: Missing[]
  answered: number
  total: number
  photos: number
}

export type Todo = 'create' | 'profile' | 'test' | 'photos' | 'submit' | 'review' | 'returned' | 'hidden' | 'approved' | 'updating'

/**
 * Что человеку делать дальше — по состоянию анкеты. Порядок проверок и есть порядок пути:
 * анкета → тест → фото → проверка → подбор. step — номер текущего шага (с нуля).
 */
export function nextStep(progress: Progress | null): { todo: Todo; step: number; fields: number } {
  if (!progress) return { todo: 'create', step: 0, fields: 0 }
  const { profile, missing } = progress
  const fields = missing.filter((item) => item.field !== '_').length
  const has = (code: string) => missing.some((item) => item.code === code)
  if (profile.status === 'SUBMITTED') return { todo: 'review', step: 3, fields }
  if (profile.status === 'APPROVED') {
    if (profile.hidden) return { todo: 'hidden', step: 4, fields }
    // Человек менял ответы: до ночного пересчёта кандидатов нет, звать к ним незачем
    return { todo: profile.edits?.pending ? 'updating' : 'approved', step: 4, fields }
  }
  const returned = profile.status === 'RETURNED'
  if (fields > 0) return { todo: returned ? 'returned' : 'profile', step: 0, fields }
  if (has('test.incomplete') || has('consent.religion_required')) return { todo: 'test', step: 1, fields }
  if (has('photo.required') || has('selfie.required')) return { todo: 'photos', step: 2, fields }
  return { todo: returned ? 'returned' : 'submit', step: 3, fields }
}
