import { useCallback, useEffect, useRef, useState, type FormEvent, type ReactNode } from 'react'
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
import { useSession } from '../session'
import { ErrorText, Field, LanguageSwitch, Loading, OkText, PasswordField, ThemeSwitch, useBusy, useErrorText } from '../ui'
import { AdminProvider, type Work } from './context'
import Invites from './Invites'
import Managers from './Managers'
import MyPassword from './MyPassword'
import PairTasks from './PairTasks'
import { CopyButton } from './parts'
import PasswordReset from './PasswordReset'
import { QrCode } from './QrCode'
import Reports from './Reports'
import Review from './Review'
import Reviews from './Reviews'
import Today from './Today'

// Панель менеджера. Позже переедет на отдельный адрес (admin.…); пока живёт по пути /admin.

const nobody: AdminMe = { id: null, role: null, managesSex: null, totpSetupRequired: false }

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
  // устройства) — показываем форму входа, а не ошибки в каждом разделе
  useEffect(() => onUnauthorized(() => setMe(nobody)), [])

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
        me={me}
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

  // Числа в меню — подсказка. Если они не загрузились, сам раздел покажет ошибку.
  const refreshWork = useCallback(() => {
    void (async () => {
      try {
        const [reviews, claims, calls, reports, appeals] = await Promise.all([
          api.get<{ overdue: boolean }[]>('/api/admin/v1/reviews'),
          api.get<unknown[]>('/api/admin/v1/claims'),
          api.get<{ overdue: boolean }[]>('/api/admin/v1/pairs'),
          api.get<{ overdue: boolean }[]>('/api/admin/v1/reports'),
          chief ? api.get<unknown[]>('/api/admin/v1/appeals') : Promise.resolve([]),
        ])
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
        setWork(undefined)
      }
    })()
  }, [chief])

  useEffect(() => {
    refreshWork()
  }, [refreshWork, pathname])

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
            <Route path="reviews/:id" element={<Review />} />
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

function AdminLogin({ onDone }: { onDone: (me: AdminMe) => void }) {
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

function TotpSetup({ me, onDone }: { me: AdminMe; onDone: () => void }) {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [secret, setSecret] = useState<string>()
  const [code, setCode] = useState('')
  const [error, setError] = useState<string>()
  const [done, setDone] = useState(false)

  async function start() {
    setError(undefined)
    try {
      setSecret((await api.post<{ secret: string }>('/api/admin/v1/auth/totp')).secret)
    } catch (e) {
      setError(errorText(e))
    }
  }

  async function confirm(event: FormEvent) {
    event.preventDefault()
    setError(undefined)
    try {
      await api.post('/api/admin/v1/auth/totp/confirm', { code })
      setDone(true)
    } catch (e) {
      setError(errorText(e))
    }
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

  // Ссылка открывает приложение с кодами (Google Authenticator и похожие) и сама добавляет ключ
  const appLink = secret && `otpauth://totp/Kismet:manager-${me.id}?secret=${secret}&issuer=Kismet`

  return (
    <Gate>
      <form className="card stack admin-gate-card" onSubmit={(event) => void confirm(event)}>
        <span className="icon-badge deep">
          <Smartphone aria-hidden="true" />
        </span>
        <h1>{t('admin.setupTitle')}</h1>
        <p className="note">{t('admin.setupLead')}</p>
        <h2 className="step-title">{t('adm.setupStep1')}</h2>
        {!secret && (
          <button className="button deep" type="button" onClick={() => void start()}>
            {t('admin.setupStart')}
          </button>
        )}
        {secret && appLink && (
          <>
            <p className="note">{t('adm.setupScan')}</p>
            <QrCode text={appLink} label={t('adm.setupQr')} />
            <p className="note">{t('adm.setupManual')}</p>
            <p className="secret">
              <span className="visually-hidden">{t('admin.setupKey')}: </span>
              <code>{secret.match(/.{1,4}/g)?.join(' ')}</code>
              <CopyButton text={secret} />
            </p>
            <a className="button small" href={appLink}>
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
            <button className="button primary wide" type="submit">
              {t('admin.setupConfirm')}
            </button>
          </>
        )}
        <ErrorText>{error}</ErrorText>
      </form>
    </Gate>
  )
}
