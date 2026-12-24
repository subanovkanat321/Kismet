import { createContext, startTransition, useCallback, useContext, useEffect, useRef, useState, type ReactNode } from 'react'
import { api, ApiError, onUnauthorized, type Me } from './api'

// Кто вошёл. Спрашиваем сервер при загрузке страницы: сессия живёт в cookie, которую
// JavaScript прочитать не может (HttpOnly), поэтому в браузере о входе ничего не хранится.

interface Session {
  me: Me | null // null — ещё не знаем
  /**
   * Сервер не ответил, кто вошёл (нет связи, сбой сервера), и мы этого так и не знаем: me === null.
   * Кабинет показывает эту ошибку и кнопку «Повторить», а не отправляет человека на страницу входа.
   */
  error: ApiError | null
  /** Спросить сервер заново. Ошибку не бросает: она остаётся в поле error. */
  refresh: () => Promise<void>
  /**
   * Выйти. Если запрос не прошёл, бросает ошибку и человек остаётся вошедшим: экран должен об этом
   * сказать. leave — куда увести человека после выхода, см. forget.
   */
  logout: (leave?: () => void) => Promise<void>
  /**
   * Вход уже закрыт на сервере (выход, удаление аккаунта): запомнить это, не спрашивая сервер ещё раз.
   * leave — переход на другую страницу. Его передают сюда, а не делают следом: «никто не вошёл»
   * и новый адрес должны появиться на экране вместе.
   */
  forget: (leave?: () => void) => void
}

interface Known {
  me: Me | null
  error: ApiError | null
}

const SessionContext = createContext<Session | null>(null)
const anonymous: Me = { id: null, role: null, mustChangePassword: false }

export function SessionProvider({ children }: { children: ReactNode }) {
  const [known, setKnown] = useState<Known>({ me: null, error: null })
  // Номер последнего вопроса «кто я». Ответы могут прийти не по порядку (страница открывается,
  // а человек уже входит), и поздний ответ на старый вопрос не должен затереть свежий.
  const asked = useRef(0)

  const refresh = useCallback(async () => {
    const turn = ++asked.current
    // «Повторить» после ошибки: пока ждём ответа, показываем «Загрузка…», а не старую ошибку
    setKnown((before) => (before.error ? { me: null, error: null } : before))
    try {
      const me = await api.get<Me>('/api/v1/auth/me')
      if (turn === asked.current) setKnown({ me, error: null })
    } catch (e) {
      if (turn !== asked.current) return
      const error = e instanceof ApiError ? e : new ApiError(0, {})
      // Нет ответа — не значит «не вошёл»: честно говорим «не знаем», и кабинет покажет ошибку
      // с кнопкой «Повторить», а не страницу входа. Прежние сведения не оставляем: спрашиваем мы
      // при загрузке страницы и сразу после входа, а в эти минуты они либо пусты, либо уже устарели.
      setKnown({ me: null, error })
    }
  }, [])

  const forget = useCallback((leave?: () => void) => {
    asked.current++
    // Переход на другую страницу React Router проводит как «несрочное» обновление (transition),
    // и React показывает его позже обычных. Если «никто не вошёл» записать обычным обновлением,
    // кабинет увидит его раньше нового адреса и сам уведёт человека на страницу входа —
    // вместо главной, куда его вели. В одном startTransition обе перемены приходят на экран вместе.
    startTransition(() => {
      setKnown({ me: anonymous, error: null })
      leave?.()
    })
  }, [])

  const logout = useCallback(
    async (leave?: () => void) => {
      await api.post('/api/v1/auth/logout')
      forget(leave)
    },
    [forget],
  )

  useEffect(() => {
    void refresh()
  }, [refresh])

  // Любой запрос может узнать, что вход пропал: он устарел или закрыт с другого устройства.
  // Тогда кабинет (layout/app.tsx) сам уведёт на страницу входа.
  useEffect(
    () =>
      onUnauthorized(() => {
        asked.current++
        setKnown({ me: anonymous, error: null })
      }),
    [],
  )

  return <SessionContext.Provider value={{ ...known, refresh, logout, forget }}>{children}</SessionContext.Provider>
}

export function useSession(): Session {
  const session = useContext(SessionContext)
  if (!session) throw new Error('useSession вне SessionProvider')
  return session
}
