import { lazy, Suspense, useCallback, useEffect, useRef, useState, type ComponentType, type FormEvent, type ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, Navigate, NavLink, Route, Routes, useLocation } from 'react-router-dom'
import {
  ArrowLeft,
  ClipboardCheck,
  Flag,
  KeyRound,
  LayoutDashboard,
  LogOut,
  PhoneCall,
  Settings,
  ShieldCheck,
  Smartphone,
  Ticket,
  UsersRound,
  type LucideIcon,
} from 'lucide-react'
import { api, ApiError, onUnauthorized, type AdminMe } from '../api'
import { LogoMark } from '../brand'
import { screenChanged } from '../layout/site'
import { useSession } from '../session'
import { ById, ErrorText, Field, LanguageSwitch, Loading, OkText, PasswordField, ThemeSwitch, useBusy, useErrorText } from '../ui'
import { AdminProvider, type Work } from './context'
import Invites from './Invites'
import Managers from './Managers'
import MyPassword from './MyPassword'
import PairTasks from './PairTasks'
import { CopyButton } from './parts'
import PasswordReset from './PasswordReset'
import Reports from './Reports'
import Review from './Review'
import Reviews from './Reviews'
import Today from './Today'

// Панель менеджера. Позже переедет на отдельный адрес (admin.…); пока живёт по пути /admin.

// QR-код нужен один раз — когда менеджер включает второй шаг входа. Его код (и библиотека,
// которая строит QR) грузится отдельным куском и только на этом экране, а не с каждой панелью.
// Кусок не скачался (нет связи) — на месте кода пусто, а экран работает: ключ под ним можно
// ввести вручную. Без catch ошибка загрузки уронила бы всю страницу
const QrCode = lazy<ComponentType<{ text: string; label: string }>>(() => import('./QrCode').catch(() => ({ default: () => null })))

/**
 * Как давно числа в меню считаются свежими. Старше — панель запрашивает их заново сама,
 * если она на экране.
 */
const WORK_FRESH_MS = 2 * 60 * 1000
/** Как часто панель проверяет, не устарели ли числа. Сама проверка запросов не делает. */
const WORK_CHECK_MS = 30 * 1000

const nobody: AdminMe = { id: null, role: null, managesSex: null, totpSetupRequired: false }
/** Тоже «никто не вошёл», но вход был и пропал посреди работы. Отдельный объект — чтобы отличить. */
const lostSignIn: AdminMe = { ...nobody }

export default function Admin() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  // Вход у панели и у сайта один (одна cookie). Панель помнит менеджера сама, но о каждом
  // входе и выходе говорит и сайту: иначе его шапка и кабинет жили бы по старым сведениям
  const session = useSession()
  const [me, setMe] = useState<AdminMe | null>(null)
  const [failure, setFailure] = useState<ApiError>()

  const refresh = useCallback(async () => {
    setFailure(undefined)
    try {
      setMe(await api.get<AdminMe>('/api/admin/v1/auth/me'))
    } catch (e) {
      // Нет ответа — не значит «не вошёл»: форму входа не показываем, даём повторить
      setFailure(e instanceof ApiError ? e : new ApiError(0, {}))
    }
  }, [])

  useEffect(() => {
    void refresh()
  }, [refresh])

  // Сервер ответил «нужно войти» на запрос панели: вход пропал (устарел или закрыт с другого
  // устройства) — показываем форму входа, а не ошибки в каждом разделе. Если до этого менеджер
  // был в панели, форма скажет, почему она появилась (lostSignIn). Того, кто и не входил или
  // только что вышел сам, оставляем как есть: ему объяснять нечего
  useEffect(() => onUnauthorized(() => setMe((before) => (before?.role ? lostSignIn : (before ?? nobody)))), [])

  // Какой экран панели показан. Экраны сменяют друг друга на одном адресе, поэтому о смене
  // говорим сами (screenChanged): фокус переходит на заголовок нового экрана. Иначе он остался
  // бы на исчезнувшей кнопке «Войти» или «Повторить», то есть нигде
  const screen = !me ? 'wait' : !me.role ? 'login' : me.totpSetupRequired ? 'totp' : 'panel'
  const shown = useRef(screen)
  useEffect(() => {
    if (shown.current === screen) return
    shown.current = screen
    screenChanged()
  }, [screen])

  if (!me) {
    if (!failure) return <Loading />
    return (
      <Gate>
        <div className="card stack admin-gate-card">
          <ErrorText>{errorText(failure)}</ErrorText>
          <button className="button primary wide" type="button" onClick={() => void refresh()}>
            {t('ui.retry')}
          </button>
        </div>
      </Gate>
    )
  }
  if (!me.role) {
    return (
      <AdminLogin
        expired={me === lostSignIn}
        onDone={(signedIn) => {
          setMe(signedIn)
          void session.refresh()
        }}
      />
    )
  }
  if (me.totpSetupRequired) {
    // Включив второй шаг, сервер закрывает все входы этого менеджера — спрашивать «кто я» незачем
    return (
      <TotpSetup
        onDone={() => {
          session.forget()
          setMe(nobody)
        }}
      />
    )
  }
  return (
    <Shell
      me={me}
      onLogout={async () => {
        await session.logout()
        setMe(nobody)
      }}
    />
  )
}

/** Оболочка панели: меню разделов слева (на телефоне — сверху) и сам раздел. */
function Shell({ me, onLogout }: { me: AdminMe; onLogout: () => Promise<void> }) {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const { pathname } = useLocation()
  const chief = me.role === 'CHIEF_MANAGER'
  const [work, setWork] = useState<Work>()
  const [busy, run] = useBusy()
  const [logoutError, setLogoutError] = useState<string>()

  async function logout() {
    setLogoutError(undefined)
    try {
      await onLogout()
    } catch (e) {
      // Выйти не получилось — менеджер всё ещё вошёл. Молчать нельзя: он ушёл бы от чужого
      // компьютера, думая, что вышел
      setLogoutError(errorText(e))
    }
  }

  // Сообщение о неудачном выходе относится к разделу, где нажали «Выйти»: в другом оно уже лишнее
  useEffect(() => setLogoutError(undefined), [pathname])

  // Когда числа в меню запрашивали в последний раз и номер этого запроса: ответ на более ранний
  // запрос (он мог зависнуть) не должен заменить числа, которые уже принёс более поздний
  const workAskedAt = useRef(0)
  const workTurn = useRef(0)

  // Числа в меню — подсказка. Не загрузились — на экране остаются прежние (если были), а сам
  // раздел покажет свою ошибку
  const refreshWork = useCallback(() => {
    workAskedAt.current = Date.now()
    const turn = ++workTurn.current
    void (async () => {
      try {
        const [reviews, claims, calls, reports, appeals] = await Promise.all([
          api.get<{ overdue: boolean }[]>('/api/admin/v1/reviews'),
          api.get<unknown[]>('/api/admin/v1/claims'),
          api.get<{ overdue: boolean }[]>('/api/admin/v1/pairs'),
          api.get<{ overdue: boolean }[]>('/api/admin/v1/reports'),
          chief ? api.get<unknown[]>('/api/admin/v1/appeals') : Promise.resolve([]),
        ])
        if (turn !== workTurn.current) return
        const overdue = (items: { overdue: boolean }[]) => items.filter((item) => item.overdue).length
        setWork({
          reviews: reviews.length,
          reviewsOverdue: overdue(reviews),
          claims: claims.length,
          calls: calls.length,
          callsOverdue: overdue(calls),
          reports: reports.length,
          reportsOverdue: overdue(reports),
          appeals: appeals.length,
        })
      } catch {
        // Неудачный запрос «свежим» не считаем: ближайшая проверка (раз в полминуты) спросит снова
        if (turn === workTurn.current) workAskedAt.current = 0
      }
    })()
  }, [chief])

  const refreshWorkIfStale = useCallback(() => {
    // На скрытой вкладке числа никто не видит: обновим, когда менеджер вернётся
    if (document.visibilityState !== 'visible') return
    if (Date.now() - workAskedAt.current >= WORK_FRESH_MS) refreshWork()
  }, [refreshWork])

  // Когда числа обновляются: при открытии панели; после действия менеджера (раздел сам зовёт
  // refreshWork); и сами, если им больше двух минут, а панель на экране — в том числе когда
  // менеджер вернулся на вкладку. Раньше они запрашивались при каждом переходе между разделами:
  // пять полных списков ради восьми чисел. А раздел, который после действия обновлял числа и
  // переходил к списку, запрашивал их два раза подряд
  useEffect(() => {
    refreshWork()
    const timer = window.setInterval(refreshWorkIfStale, WORK_CHECK_MS)
    document.addEventListener('visibilitychange', refreshWorkIfStale)
    return () => {
      window.clearInterval(timer)
      document.removeEventListener('visibilitychange', refreshWorkIfStale)
    }
  }, [refreshWork, refreshWorkIfStale])

  // Переход между разделами сам по себе числа не запрашивает. Но если они устарели или в прошлый
  // раз не загрузились, таймера не ждём: менеджер что-то делает — самое время спросить.
  // Этот эффект стоит после предыдущего: при открытии панели числа уже запрошены, второй раз не нужно
  useEffect(refreshWorkIfStale, [pathname, refreshWorkIfStale])

  // На телефоне меню — лента, которая листается вбок: открытый раздел держим на виду
  const nav = useRef<HTMLElement>(null)
  useEffect(() => {
    const bar = nav.current
    const current = bar?.querySelector<HTMLElement>('[aria-current="page"]')
    if (bar && current) bar.scrollTo({ left: current.offsetLeft - (bar.clientWidth - current.offsetWidth) / 2 })
  }, [pathname])

  const links: { to: string; label: string; icon: LucideIcon; count?: number; end?: boolean }[] = [
    { to: '/admin', label: t('adm.nav.today'), icon: LayoutDashboard, end: true },
    { to: '/admin/reviews', label: t('adm.nav.reviews'), icon: ClipboardCheck, count: work?.reviews },
    { to: '/admin/pairs', label: t('adm.nav.pairs'), icon: PhoneCall, count: work?.calls },
    { to: '/admin/reports', label: t('adm.nav.reports'), icon: Flag, count: work ? work.reports + work.appeals : undefined },
    { to: '/admin/invites', label: t('adm.nav.invites'), icon: Ticket },
    ...(chief ? [{ to: '/admin/team', label: t('adm.nav.team'), icon: UsersRound }] : []),
    { to: '/admin/reset', label: t('adm.nav.reset'), icon: KeyRound },
  ]

  return (
    <AdminProvider value={{ me, chief, work, refreshWork }}>
      <div className="admin">
        <a className="skip-link" href="#main">
          {t('ui.skip')}
        </a>
        <aside className="admin-side on-dark">
          <Link className="brand" to="/admin">
            <LogoMark />
            <span>
              {t('appName')}
              <small>{t('admin.title')}</small>
            </span>
          </Link>
          <nav className="admin-nav" aria-label={t('adm.nav.label')} ref={nav}>
            {links.map(({ to, label, icon: Icon, count, end }) => (
              <NavLink key={to} to={to} end={end}>
                <Icon aria-hidden="true" />
                <span>{label}</span>
                {count ? (
                  <span className="badge count" aria-label={t('adm.nav.count', { count })}>
                    {count}
                  </span>
                ) : null}
              </NavLink>
            ))}
          </nav>
          <div className="admin-who">
            <p>
              <strong>{t(`admin.role${me.role as 'MANAGER' | 'CHIEF_MANAGER'}`)}</strong>
              {me.managesSex && (
                <small>
                  {t('admin.managesSex')}: {t(`admin.${me.managesSex}`)}
                </small>
              )}
            </p>
            <div className="admin-switches">
              <LanguageSwitch />
              <ThemeSwitch compact />
            </div>
            <Link className="button glass small" to="/admin/password">
              <Settings aria-hidden="true" />
              <span>{t('adm.myPassword.title')}</span>
            </Link>
            <button className="button glass small" type="button" disabled={busy} onClick={() => void run(logout)}>
              <LogOut aria-hidden="true" />
              <span>{t('common.logout')}</span>
            </button>
          </div>
        </aside>
        <main id="main" className="admin-main">
          {/* В шапке панели на телефоне для текста нет места, поэтому ошибка выхода — над разделом */}
          <ErrorText>{logoutError}</ErrorText>
          <Routes>
            <Route index element={<Today />} />
            <Route path="reviews" element={<Reviews />} />
            <Route path="reviews/:id" element={<ById page={Review} />} />
            <Route path="pairs" element={<PairTasks />} />
            <Route path="reports" element={<Reports />} />
            <Route path="invites" element={<Invites />} />
            <Route path="team" element={chief ? <Managers /> : <Navigate to="/admin" replace />} />
            <Route path="reset" element={<PasswordReset />} />
            <Route path="password" element={<MyPassword />} />
            <Route path="*" element={<Navigate to="/admin" replace />} />
          </Routes>
        </main>
      </div>
    </AdminProvider>
  )
}

/** Страница входа и настройки второго шага: тёмный фон с узором, форма в карточке. */
function Gate({ children }: { children: ReactNode }) {
  const { t } = useTranslation()
  return (
    <div className="admin-gate">
      <header className="on-dark">
        <Link className="brand" to="/">
          <LogoMark />
          {t('appName')}
        </Link>
        <LanguageSwitch />
      </header>
      <main id="main">{children}</main>
    </div>
  )
}

function AdminLogin({ expired, onDone }: { expired: boolean; onDone: (me: AdminMe) => void }) {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [phone, setPhone] = useState('')
  const [password, setPassword] = useState('')
  const [code, setCode] = useState('')
  const [error, setError] = useState<string>()
  const [busy, setBusy] = useState(false)

  async function submit(event: FormEvent) {
    event.preventDefault()
    setError(undefined)
    setBusy(true)
    try {
      onDone(await api.post<AdminMe>('/api/admin/v1/auth/login', { phone, password, code }))
    } catch (e) {
      setError(errorText(e))
    } finally {
      setBusy(false)
    }
  }

  return (
    <Gate>
      <form className="card stack admin-gate-card" onSubmit={(event) => void submit(event)}>
        <span className="icon-badge deep">
          <ShieldCheck aria-hidden="true" />
        </span>
        <h1>{t('admin.loginTitle')}</h1>
        <p className="note">{t('adm.loginLead')}</p>
        {expired && (
          // alert, а не status: форма появилась сама посреди работы, и эта записка — единственное
          // объяснение. Вставленную уже с текстом, её надёжно произносят только в этой роли
          <p className="callout" role="alert">
            {t('login.expired')}
          </p>
        )}
        <Field
          label={t('common.phone')}
          type="tel"
          name="phone"
          autoComplete="username"
          value={phone}
          onChange={(e) => setPhone(e.target.value)}
          required
        />
        <PasswordField
          label={t('common.password')}
          name="password"
          value={password}
          onChange={(e) => setPassword(e.target.value)}
          autoComplete="current-password"
          required
        />
        <Field
          label={t('admin.code')}
          hint={t('admin.codeHint')}
          name="code"
          inputMode="numeric"
          autoComplete="one-time-code"
          maxLength={6}
          value={code}
          onChange={(e) => setCode(e.target.value)}
        />
        <ErrorText>{error}</ErrorText>
        <button className="button primary wide" type="submit" disabled={busy}>
          {t('login.submit')}
        </button>
        <Link className="back-link" to="/">
          <ArrowLeft aria-hidden="true" />
          {t('adm.toSite')}
        </Link>
      </form>
    </Gate>
  )
}

function TotpSetup({ onDone }: { onDone: () => void }) {
  const { t } = useTranslation()
  const errorText = useErrorText()
  // Ключ и готовая ссылка для приложения с кодами (Google Authenticator и похожих). Ссылку
  // собирает сервер: раньше её собирали и он, и эта страница — каждый со своей подписью
  const [key, setKey] = useState<{ secret: string; uri: string }>()
  const [code, setCode] = useState('')
  const [error, setError] = useState<string>()
  const [done, setDone] = useState(false)
  // Одно «занято» на оба шага. На каждый запрос ключа сервер выдаёт новый ключ и помнит только
  // последний: после двух нажатий подряд на экране мог остаться первый, и коды из приложения
  // не подошли бы. А второе «Подтвердить» пришло бы на сервер, когда вход уже закрыт
  const [busy, run] = useBusy()

  async function start() {
    setError(undefined)
    try {
      setKey(await api.post<{ secret: string; uri: string }>('/api/admin/v1/auth/totp'))
    } catch (e) {
      setError(errorText(e))
    }
  }

  function confirm(event: FormEvent) {
    event.preventDefault()
    void run(async () => {
      setError(undefined)
      try {
        await api.post('/api/admin/v1/auth/totp/confirm', { code })
        setDone(true)
      } catch (e) {
        setError(errorText(e))
      }
    })
  }

  if (done) {
    return (
      <Gate>
        <div className="card stack admin-gate-card">
          <OkText>{t('admin.setupDone')}</OkText>
          <button className="button primary wide" type="button" onClick={onDone}>
            {t('login.submit')}
          </button>
        </div>
      </Gate>
    )
  }

  return (
    <Gate>
      <form className="card stack admin-gate-card" onSubmit={confirm}>
        <span className="icon-badge deep">
          <Smartphone aria-hidden="true" />
        </span>
        <h1>{t('admin.setupTitle')}</h1>
        <p className="note">{t('admin.setupLead')}</p>
        <h2 className="step-title">{t('adm.setupStep1')}</h2>
        {!key && (
          <button className="button deep" type="button" disabled={busy} onClick={() => void run(start)}>
            {t('admin.setupStart')}
          </button>
        )}
        {key && (
          <>
            <p className="note">{t('adm.setupScan')}</p>
            <Suspense fallback={<Loading />}>
              <QrCode text={key.uri} label={t('adm.setupQr')} />
            </Suspense>
            <p className="note">{t('adm.setupManual')}</p>
            <p className="secret">
              <span className="visually-hidden">{t('admin.setupKey')}: </span>
              <code>{key.secret.match(/.{1,4}/g)?.join(' ')}</code>
              <CopyButton text={key.secret} />
            </p>
            {/* Ссылка открывает приложение с кодами и сама добавляет в него ключ */}
            <a className="button small" href={key.uri}>
              <Smartphone aria-hidden="true" />
              {t('adm.setupOpenApp')}
            </a>
            <h2 className="step-title">{t('adm.setupStep2')}</h2>
            <Field
              label={t('admin.code')}
              name="code"
              inputMode="numeric"
              autoComplete="one-time-code"
              maxLength={6}
              value={code}
              onChange={(e) => setCode(e.target.value)}
              required
            />
            <button className="button primary wide" type="submit" disabled={busy}>
              {t('admin.setupConfirm')}
            </button>
          </>
        )}
        <ErrorText>{error}</ErrorText>
      </form>
    </Gate>
  )
}
