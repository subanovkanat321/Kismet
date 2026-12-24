import { createContext, useContext } from 'react'
import type { AdminMe } from '../api'

/** Сколько дел ждёт менеджера в каждом разделе: числа для меню и страницы «Сегодня». */
export interface Work {
  reviews: number
  reviewsOverdue: number
  claims: number
  /** Просьбы о помощи по парам и сообщения о давлении. */
  help: number
  helpOverdue: number
  reports: number
  reportsOverdue: number
  appeals: number
  /** Новые заявки на приглашение (код ещё не выдан). */
  requests: number
}

interface AdminContext {
  me: AdminMe
  /** Главный менеджер: видит обе стороны пар, ответы о здоровье, обжалования и команду. */
  chief: boolean
  /** undefined — ещё не загрузились. */
  work: Work | undefined
  /** Пересчитать числа после того, как дело сделано. */
  refreshWork: () => void
}

const Context = createContext<AdminContext | null>(null)

export const AdminProvider = Context.Provider

export function useAdmin(): AdminContext {
  const context = useContext(Context)
  if (!context) throw new Error('useAdmin вне панели менеджера')
  return context
}
