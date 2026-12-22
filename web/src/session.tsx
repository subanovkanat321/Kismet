import { createContext, useCallback, useContext, useEffect, useState, type ReactNode } from 'react'
import { api, type Me } from './api'

// Кто вошёл. Спрашиваем сервер при загрузке страницы: сессия живёт в cookie, которую
// JavaScript прочитать не может (HttpOnly), поэтому в браузере о входе ничего не хранится.

interface Session {
  me: Me | null // null — ещё не знаем
  refresh: () => Promise<void>
  logout: () => Promise<void>
}

const SessionContext = createContext<Session | null>(null)
const anonymous: Me = { id: null, role: null, mustChangePassword: false }

export function SessionProvider({ children }: { children: ReactNode }) {
  const [me, setMe] = useState<Me | null>(null)

  const refresh = useCallback(async () => {
    try {
      setMe(await api.get<Me>('/api/v1/auth/me'))
    } catch {
      setMe(anonymous)
    }
  }, [])

  const logout = useCallback(async () => {
    await api.post('/api/v1/auth/logout')
    setMe(anonymous)
  }, [])

  useEffect(() => {
    void refresh()
  }, [refresh])

  return <SessionContext.Provider value={{ me, refresh, logout }}>{children}</SessionContext.Provider>
}

export function useSession(): Session {
  const session = useContext(SessionContext)
  if (!session) throw new Error('useSession вне SessionProvider')
  return session
}
