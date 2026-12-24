import { Suspense, useCallback, useEffect, useState, type ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, Navigate, NavLink, Outlet, useLocation, useOutletContext } from 'react-router-dom'
import { Bell, HeartHandshake, House, Settings, Users } from 'lucide-react'
import { api } from '../api'
import { LogoMark } from '../brand'
import { useSession } from '../session'
import { ErrorText, LanguageSwitch, Loading, useErrorText } from '../ui'

interface AppContext {
  /** Пересчитать число непрочитанных сообщений (после того как их прочли). */
  refreshUnread: () => void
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

  const refreshUnread = useCallback(() => {
    api
      .get<{ unread?: number }>('/api/v1/notifications')
      .then((inbox) => setUnread(inbox?.unread ?? 0))
      .catch(() => undefined)
  }, [])

  useEffect(() => {
    if (signedIn) refreshUnread()
  }, [signedIn, pathname, refreshUnread])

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
          {/* Код страницы подгружается отдельно; шапка и меню при этом остаются на месте */}
          <Suspense fallback={<Loading />}>
            <Outlet context={{ refreshUnread } satisfies AppContext} />
          </Suspense>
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
