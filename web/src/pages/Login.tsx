import { useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useNavigate } from 'react-router-dom'
import { api } from '../api'
import { useSession } from '../session'
import { ErrorText, Field, useErrorText } from '../ui'

export default function Login() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const navigate = useNavigate()
  const { refresh } = useSession()
  const [phone, setPhone] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = useState<string>()
  const [busy, setBusy] = useState(false)

  async function submit(event: FormEvent) {
    event.preventDefault()
    setBusy(true)
    setError(undefined)
    try {
      await api.post('/api/v1/auth/login', { phone, password })
      await refresh()
      navigate('/cabinet')
    } catch (e) {
      setError(errorText(e))
    } finally {
      setBusy(false)
    }
  }

  return (
    <form onSubmit={submit}>
      <h2>{t('login.title')}</h2>
      <Field
        label={t('common.phone')}
        type="tel"
        placeholder="0700 123 456"
        value={phone}
        onChange={(e) => setPhone(e.target.value)}
        autoComplete="tel"
        required
      />
      <Field
        label={t('common.password')}
        type="password"
        value={password}
        onChange={(e) => setPassword(e.target.value)}
        autoComplete="current-password"
        required
      />
      <ErrorText>{error}</ErrorText>
      <button className="button primary" type="submit" disabled={busy}>
        {t('login.submit')}
      </button>
      <p className="note">
        {t('login.noAccount')} <Link to="/register">{t('home.register')}</Link>
      </p>
      <p className="note">{t('login.forgot')}</p>
      <p>
        <Link to="/reset">{t('reset.link')}</Link>
      </p>
    </form>
  )
}
