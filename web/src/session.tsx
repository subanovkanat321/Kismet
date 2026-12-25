import { createContext, startTransition, useCallback, useContext, useEffect, useRef, useState, type ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { api, ApiError, onUnauthorized, type Me } from './api'
import { languageChosenHere, languages, switchLanguage } from './i18n'

// Кто вошёл. Спрашиваем сервер при загрузке страницы: сессия живёт в cookie, которую
// JavaScript прочитать не может (HttpOnly), поэтому в браузере о входе ничего не хранится.

interface Session {
  me: Me | null // null — ещё не знаем
  /**
   * Сервер не ответил, кто вошёл (нет связи, сбой сервера), и мы этого так и не знаем: me === null.
   * Кабинет показывает эту ошибку и кнопку «Повторить», а не отправляет человека на страницу входа.
   */
  error: ApiError | null
  /**
   * Вход пропал, пока человек был на сайте: устарел или закрыт с другого устройства. Форма входа
   * говорит об этом — иначе человек не поймёт, почему его вдруг просят войти ещё раз.
   * Сбрасывается, когда человек снова вошёл или вышел сам.
   */
  expired: boolean
  /** Спросить сервер заново. Ошибку не бросает: она остаётся в поле error. */
  refresh: () => Promise<void>
  /**
   * Человек только что вошёл или зарегистрировался. Кто он, сервер говорит в том же ответе:
   * запоминаем это и «кто я» второй раз не спрашиваем. Ответа без роли быть не должно; если он
   * всё же пришёл, спрашиваем сервер, как раньше.
   */
  enter: (me: Me | undefined) => Promise<void>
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
  expired: boolean
}

const SessionContext = createContext<Session | null>(null)
const anonymous: Me = { id: null, role: null, mustChangePassword: false }

export function SessionProvider({ children }: { children: ReactNode }) {
  const [known, setKnown] = useState<Known>({ me: null, error: null, expired: false })
  // Номер последнего вопроса «кто я». Ответы могут прийти не по порядку (страница открывается,
  // а человек уже входит), и поздний ответ на старый вопрос не должен затереть свежий.
  const asked = useRef(0)

  const refresh = useCallback(async () => {
    const turn = ++asked.current
    // «Повторить» после ошибки: пока ждём ответа, показываем «Загрузка…», а не старую ошибку
    setKnown((before) => (before.error ? { ...before, me: null, error: null } : before))
    try {
      const me = await api.get<Me>('/api/v1/auth/me')
      // Человек вошёл — причина «вход пропал» больше не нужна. Пока не вошёл, она остаётся
      if (turn === asked.current) setKnown((before) => ({ me, error: null, expired: before.expired && !me?.role }))
    } catch (e) {
      if (turn !== asked.current) return
      const error = e instanceof ApiError ? e : new ApiError(0, {})
      // Нет ответа — не значит «не вошёл»: честно говорим «не знаем», и кабинет покажет ошибку
      // с кнопкой «Повторить», а не страницу входа. Прежние сведения не оставляем: спрашиваем мы
      // при загрузке страницы и сразу после входа, а в эти минуты они либо пусты, либо уже устарели.
      setKnown((before) => ({ ...before, me: null, error }))
    }
  }, [])

  const enter = useCallback(
    async (me: Me | undefined) => {
      if (!me?.role) return refresh()
      // Вопрос «кто я», который ещё в пути, задан до входа: его ответ уже не нужен
      asked.current++
      setKnown({ me, error: null, expired: false })
    },
    [refresh],
  )

  const forget = useCallback((leave?: () => void) => {
    asked.current++
    // Переход на другую страницу React Router проводит как «несрочное» обновление (transition),
    // и React показывает его позже обычных. Если «никто не вошёл» записать обычным обновлением,
    // кабинет увидит его раньше нового адреса и сам уведёт человека на страницу входа —
    // вместо главной, куда его вели. В одном startTransition обе перемены приходят на экран вместе.
    startTransition(() => {
      setKnown({ me: anonymous, error: null, expired: false })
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
        // «Вход пропал» запоминаем, только если знали, что человек вошёл. Ответ «нужно войти»
        // тому, кто и не входил или только что вышел сам, — не новость, и говорить о нём незачем
        setKnown((before) => ({ me: anonymous, error: null, expired: before.expired || Boolean(before.me?.role) }))
      }),
    [],
  )

  // Язык, на котором человек пользуется сайтом, запоминаем в аккаунте: на нём сервер напишет
  // письмо «В кабинете есть новости». Выбор языка лежит в этом браузере, а письмо уходит, когда
  // человека на сайте нет, — без этой записи серверу неоткуда узнать язык.
  // Записываем выбранный язык (i18n.language), а не язык текста на экране: если киргизский
  // словарь не скачался, человек всё равно выбрал киргизский.
  // Исключение — браузер, в котором язык ещё не выбирали (новый телефон, другой браузер, ссылка
  // из письма открылась в почтовой программе). Сайт там на языке по умолчанию, и записать его
  // значило бы стереть выбор, сделанный на другом устройстве: следующее письмо пришло бы не на
  // том языке. Здесь наоборот — сайт переходит на язык аккаунта.
  const { i18n } = useTranslation()
  const chosen = i18n.language === 'ky' ? 'ky' : 'ru'
  const id = known.me?.id
  const stored = known.me?.language
  const participant = known.me?.role === 'PARTICIPANT' || known.me?.role === 'REPRESENTATIVE'
  useEffect(() => {
    // typeof: сервер, который языка ещё не знает, его не присылает — тогда и записывать некуда
    if (!participant || typeof stored !== 'string' || stored === chosen) return
    if (!languageChosenHere() && languages.includes(stored)) {
      // Словарь не скачался — сайт остаётся как был, а язык аккаунта не тронут
      void switchLanguage(stored)
      return
    }
    api.put('/api/v1/auth/language', { language: chosen }).then(
      // Запоминаем, что записано, даже если язык за это время сменили ещё раз: тогда этот же
      // эффект увидит разницу и запишет новый. Вошёл уже кто-то другой — ответ не про него
      () => setKnown((before) => (before.me && before.me.id === id ? { ...before, me: { ...before.me, language: chosen } } : before)),
      // Не записалось — попробуем при следующем открытии сайта или смене языка
      () => undefined,
    )
  }, [participant, id, stored, chosen])

  return <SessionContext.Provider value={{ ...known, refresh, enter, logout, forget }}>{children}</SessionContext.Provider>
}

export function useSession(): Session {
  const session = useContext(SessionContext)
  if (!session) throw new Error('useSession вне SessionProvider')
  return session
}
