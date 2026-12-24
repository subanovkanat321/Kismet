import { useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useLocation, useNavigate } from 'react-router-dom'
import { api, type Me } from '../api'
import { AuthShell } from '../layout/auth'
import { useSession } from '../session'
import { ErrorText, Field, PasswordField, useErrorText } from '../ui'

/**
 * Куда вести после входа. Кабинет запоминает адрес, с которого увёл человека на вход
 * (layout/app.tsx), — туда и возвращаем. Адрес берём только из перехода внутри сайта и только
 * как путь по нашему сайту: в строку запроса его мог бы подставить чужой сайт.
 */
function returnPath(state: unknown): string {
  const from = (state as { from?: unknown } | null)?.from
  return typeof from === 'string' && from.startsWith('/') && !from.startsWith('//') ? from : '/cabinet'
}

export default function Login() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const navigate = useNavigate()
  const location = useLocation()
  const { enter, expired } = useSession()
  const [phone, setPhone] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = useState<string>()
  const [busy, setBusy] = useState(false)

  async function submit(event: FormEvent) {
    event.preventDefault()
    setBusy(true)
    setError(undefined)
    try {
      // Кто вошёл, сервер говорит в ответе на вход: отдельный запрос «кто я» не нужен
      await enter(await api.post<Me>('/api/v1/auth/login', { phone, password }))
      navigate(returnPath(location.state))
    } catch (e) {
      setError(errorText(e))
    } finally {
      setBusy(false)
    }
  }

  return (
    <AuthShell title={t('login.title')} lead={t('auth.loginLead')} quote={t('auth.artLogin')}>
      {/* Человека привёл сюда сам сайт посреди работы — говорим почему (см. expired в session.tsx) */}
      {expired && (
        // alert, а не status: записку, вставленную уже с текстом, программы чтения с экрана
        // надёжно произносят только в этой роли
        <p className="callout" role="alert">
          {t('login.expired')}
        </p>
      )}
      <form onSubmit={submit}>
        <Field
          label={t('common.phone')}
          name="phone"
          type="tel"
          placeholder="0700 123 456"
          value={phone}
          onChange={(e) => setPhone(e.target.value)}
          autoComplete="tel"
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
        <ErrorText>{error}</ErrorText>
        <button className="button primary large wide" type="submit" disabled={busy}>
          {t('login.submit')}
        </button>
      </form>
      <div className="stack tight">
        <p>
          <Link to="/reset">{t('reset.link')}</Link>
        </p>
        <p className="note">{t('login.forgot')}</p>
      </div>
      <p className="divider">{t('login.noAccount')}</p>
      <Link className="button wide" to="/register">
        {t('home.register')}
      </Link>
    </AuthShell>
  )
}
