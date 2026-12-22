import { useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'
import { api } from '../api'
import { ErrorText, Field, useErrorText } from '../ui'

/** Забытый пароль: код человеку называет менеджер после звонка. */
export default function Reset() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [phone, setPhone] = useState('')
  const [code, setCode] = useState('')
  const [newPassword, setNewPassword] = useState('')
  const [done, setDone] = useState(false)
  const [error, setError] = useState<string>()

  async function submit(event: FormEvent) {
    event.preventDefault()
    setError(undefined)
    try {
      await api.post('/api/v1/auth/reset', { phone, code, newPassword })
      setDone(true)
    } catch (e) {
      setError(errorText(e))
    }
  }

  if (done) {
    return (
      <p className="ok">
        {t('reset.done')} <Link to="/login">{t('home.login')}</Link>
      </p>
    )
  }

  return (
    <form onSubmit={(event) => void submit(event)}>
      <h2>{t('reset.title')}</h2>
      <p className="note">{t('reset.lead')}</p>
      <Field label={t('common.phone')} name="phone" type="tel" autoComplete="tel" required value={phone} onChange={(e) => setPhone(e.target.value)} />
      <Field label={t('reset.code')} name="code" autoComplete="one-time-code" required value={code} onChange={(e) => setCode(e.target.value)} />
      <Field
        label={t('reset.newPassword')}
        name="newPassword"
        type="password"
        autoComplete="new-password"
        minLength={8}
        required
        value={newPassword}
        onChange={(e) => setNewPassword(e.target.value)}
      />
      <ErrorText>{error}</ErrorText>
      <button className="button" type="submit">
        {t('reset.submit')}
      </button>
    </form>
  )
}
