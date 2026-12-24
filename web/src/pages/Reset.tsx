import { useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'
import { api } from '../api'
import { AuthShell } from '../layout/auth'
import { ErrorText, Field, OkText, PasswordField, useBusy, useErrorText } from '../ui'

/** Забытый пароль: код человеку называет менеджер после звонка. */
export default function Reset() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [phone, setPhone] = useState('')
  const [code, setCode] = useState('')
  const [newPassword, setNewPassword] = useState('')
  const [done, setDone] = useState(false)
  const [error, setError] = useState<string>()
  const [busy, run] = useBusy()

  function submit(event: FormEvent) {
    event.preventDefault()
    void run(async () => {
      setError(undefined)
      try {
        await api.post('/api/v1/auth/reset', { phone, code, newPassword })
        setDone(true)
      } catch (e) {
        setError(errorText(e))
      }
    })
  }

  return (
    <AuthShell title={t('reset.title')} lead={done ? undefined : t('reset.lead')} quote={t('auth.artReset')}>
      {done ? (
        <>
          <OkText>{t('reset.done')}</OkText>
          <Link className="button primary large wide" to="/login">
            {t('home.login')}
          </Link>
        </>
      ) : (
        <>
          <form onSubmit={submit}>
            <Field
              label={t('common.phone')}
              name="phone"
              type="tel"
              autoComplete="tel"
              required
              value={phone}
              onChange={(e) => setPhone(e.target.value)}
            />
            <Field
              label={t('reset.code')}
              name="code"
              autoComplete="one-time-code"
              autoCapitalize="characters"
              required
              value={code}
              onChange={(e) => setCode(e.target.value)}
            />
            <PasswordField
              label={t('reset.newPassword')}
              hint={t('register.passwordHint')}
              name="newPassword"
              autoComplete="new-password"
              minLength={8}
              maxLength={72}
              required
              value={newPassword}
              onChange={(e) => setNewPassword(e.target.value)}
            />
            <ErrorText>{error}</ErrorText>
            <button className="button primary large wide" type="submit" disabled={busy}>
              {t('reset.submit')}
            </button>
          </form>
          <p className="note">
            <Link to="/login">{t('home.login')}</Link>
          </p>
        </>
      )}
    </AuthShell>
  )
}
