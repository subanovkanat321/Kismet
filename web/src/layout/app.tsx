import { Suspense, useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, Navigate, NavLink, Outlet, useLocation, useOutletContext } from 'react-router-dom'
import { Bell, HeartHandshake, House, Settings, Users } from 'lucide-react'
import { api } from '../api'
import { LogoMark } from '../brand'
import { useSession } from '../session'
import { ErrorText, LanguageSwitch, Loading, PageBoundary, useErrorText } from '../ui'

/** Сколько число непрочитанных сообщений считается свежим. Старше — спрашиваем сервер заново. */
const UNREAD_FRESH_MS = 60 * 1000
/** Как часто проверяем, не устарело ли число, пока вкладка на экране. Сама проверка запросов не делает. */
const UNREAD_CHECK_MS = 30 * 1000

interface AppContext {
  /** Сообщения только что прочитаны (страница «Сообщения» сама сказала об этом серверу): число в меню убрать. */
  clearUnread: () => void
}

export function useApp() {
  return useOutletContext<AppContext>()
}

/**
 * Оболочка кабинета: шапка с разделами на широком экране и панель вкладок внизу на телефоне.
 * Сюда попадает только вошедший участник или представитель; менеджера ведём в его панель.
 */
export default function AppLayout() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const { me, error, refresh } = useSession()
  const { pathname } = useLocation()
  const [unread, setUnread] = useState(0)
  const signedIn = me?.role === 'PARTICIPANT' || me?.role === 'REPRESENTATIVE'
  // Когда число непрочитанных спрашивали в последний раз и номер этого вопроса: ответ на старый
  // вопрос не должен вернуть число, которое страница «Сообщения» уже убрала
  const unreadAskedAt = useRef(0)
  const unreadTurn = useRef(0)

  // Число у слова «Сообщения» — подсказка: не пришло, значит, остаётся прежним
  const refreshUnreadIfStale = useCallback(() => {
    // На скрытой вкладке число никто не видит: обновим, когда человек вернётся
    if (document.visibilityState !== 'visible') return
    if (Date.now() - unreadAskedAt.current < UNREAD_FRESH_MS) return
    unreadAskedAt.current = Date.now()
    const turn = ++unreadTurn.current
    api
      .get<{ unread?: number }>('/api/v1/notifications/unread')
      .then((answer) => {
        if (turn === unreadTurn.current) setUnread(answer?.unread ?? 0)
      })
      .catch(() => {
        // Неудачный запрос «свежим» не считаем: следующая проверка спросит снова
        if (turn === unreadTurn.current) unreadAskedAt.current = 0
      })
  }, [])

  const clearUnread = useCallback(() => {
    unreadAskedAt.current = Date.now()
    unreadTurn.current++
    setUnread(0)
  }, [])
  const context = useMemo<AppContext>(() => ({ clearUnread }), [clearUnread])

  // Код страниц кабинета — отдельный кусок. Скачивать его начинаем сразу, не дожидаясь ответа
  // «кто вошёл»: два запроса идут одновременно, а не один за другим. Не скачался — страница
  // попросит его ещё раз, когда будет рисоваться
  useEffect(() => {
    import('../pages/app').catch(() => undefined)
  }, [])

  // Когда спрашиваем число непрочитанных: при входе в кабинет, при переходе между разделами,
  // когда человек вернулся на вкладку, и по таймеру — но не чаще раза в минуту и одним лёгким
  // запросом. Раньше ради числа при каждом переходе скачивался весь список сообщений
  useEffect(() => {
    if (signedIn) refreshUnreadIfStale()
  }, [signedIn, pathname, refreshUnreadIfStale])

  useEffect(() => {
    if (!signedIn) return
    const timer = window.setInterval(refreshUnreadIfStale, UNREAD_CHECK_MS)
    document.addEventListener('visibilitychange', refreshUnreadIfStale)
    return () => {
      window.clearInterval(timer)
      document.removeEventListener('visibilitychange', refreshUnreadIfStale)
    }
  }, [signedIn, refreshUnreadIfStale])

  if (!me) {
    // Кто вошёл, ещё не знаем или узнать не удалось. Разделы кабинета показать нельзя, но шапка
    // сайта остаётся: логотип ведёт на главную, язык можно сменить. Без неё человек с ошибкой
    // связи видел бы голую страницу и не понимал, на каком он сайте
    return (
      <>
        <Header home="/" />
        <main id="main" className="app-main">
          <div className="container narrow stack">
            {error ? (
              // Сервер не ответил, кто вошёл. Это не значит «не вошёл»: остаёмся на этом адресе и даём повторить
              <>
                <ErrorText>{errorText(error)}</ErrorText>
                <div>
                  <button className="button" type="button" onClick={() => void refresh()}>
                    {t('ui.retry')}
                  </button>
                </div>
              </>
            ) : (
              <Loading />
            )}
          </div>
        </main>
      </>
    )
  }
  if (me.role === 'MANAGER' || me.role === 'CHIEF_MANAGER') return <Navigate to="/admin" replace />
  // Адрес, с которого увели, запоминаем: после входа человек вернётся туда, где был
  if (!signedIn) return <Navigate to="/login" replace state={{ from: pathname }} />

  const links: { to: string; label: string; icon: ReactNode; count?: number }[] = [
    { to: '/cabinet', label: t('layout.cabinet'), icon: <House /> },
    ...(me.role === 'PARTICIPANT'
      ? [
          { to: '/candidates', label: t('nav.candidates'), icon: <Users /> },
          { to: '/pairs', label: t('nav.pairs'), icon: <HeartHandshake /> },
        ]
      : []),
    { to: '/inbox', label: t('nav.inbox'), icon: <Bell />, count: unread },
    { to: '/settings', label: t('layout.settings'), icon: <Settings /> },
  ]

  const items = links.map((link) => (
    <NavLink key={link.to} to={link.to}>
      {link.icon}
      <span>{link.label}</span>
      {link.count ? (
        <span className="badge count" aria-label={t('nav.inboxUnread', { count: link.count })}>
          {link.count}
        </span>
      ) : null}
    </NavLink>
  ))

  return (
    <>
      <Header home="/cabinet">
        <nav className="site-nav" aria-label={t('layout.appNav')}>
          {items}
        </nav>
      </Header>
      <main id="main" className="app-main">
        <div className="container narrow">
          {/* Код страницы подгружается отдельно; шапка и меню при этом остаются на месте.
              Не скачался — на месте страницы сообщение об этом. Ключ — адрес: переход в другой
              раздел убирает сообщение, а раздел, чей код не скачался, запросит его заново (lazyPage) */}
          <PageBoundary key={pathname}>
            <Suspense fallback={<Loading />}>
              <Outlet context={context} />
            </Suspense>
          </PageBoundary>
        </div>
      </main>
      <nav className="tabbar" aria-label={t('layout.appNav')}>
        {items}
      </nav>
    </>
  )
}

/** Шапка кабинета: логотип, разделы (когда знаем, кто вошёл) и язык. home — куда ведёт логотип. */
function Header({ home, children }: { home: string; children?: ReactNode }) {
  const { t } = useTranslation()
  return (
    <>
      <a className="skip-link" href="#main">
        {t('ui.skip')}
      </a>
      <header className="site-header">
        <div className="container bar">
          <Link className="brand" to={home}>
            <LogoMark />
            {t('appName')}
          </Link>
          {children}
          <LanguageSwitch />
        </div>
      </header>
    </>
  )
}
