import { useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { LockKeyhole, Palette } from 'lucide-react'
import { api } from '../api'
import { ErrorText, OkText, PageHead, PasswordField, ThemeSwitch, useErrorText } from '../ui'

/**
 * Менеджер меняет свой пароль. Первый пароль ему задаёт главный менеджер (а главному —
 * настройка сервера), поэтому после первого входа его нужно заменить своим.
 * Здесь же выбирается оформление панели: на телефоне в шапке для переключателя нет места.
 */
export default function MyPassword() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [currentPassword, setCurrent] = useState('')
  const [newPassword, setNew] = useState('')
  const [error, setError] = useState<string>()
  const [done, setDone] = useState(false)
  const [busy, setBusy] = useState(false)

  async function submit(event: FormEvent) {
    event.preventDefault()
    setError(undefined)
    setDone(false)
    setBusy(true)
    try {
      await api.post('/api/admin/v1/auth/password', { currentPassword, newPassword })
      setCurrent('')
      setNew('')
      setDone(true)
    } catch (e) {
      setError(errorText(e))
    } finally {
      setBusy(false)
    }
  }

  return (
    <>
      <PageHead title={t('adm.myPassword.title')} />
      <div className="panels">
        <form className="card stack" onSubmit={(event) => void submit(event)}>
          <h2 className="section-title">
            <LockKeyhole aria-hidden="true" />
            {t('reset.submit')}
          </h2>
          <p className="note">{t('adm.myPassword.lead')}</p>
          <PasswordField
            label={t('cabinet.currentPassword')}
            name="currentPassword"
            value={currentPassword}
            onChange={(e) => setCurrent(e.target.value)}
            autoComplete="current-password"
            required
          />
          <PasswordField
            label={t('cabinet.newPassword')}
            hint={t('adm.myPassword.hint')}
            name="newPassword"
            value={newPassword}
            onChange={(e) => setNew(e.target.value)}
            autoComplete="new-password"
            minLength={10}
            maxLength={72}
            required
          />
          <ErrorText>{error}</ErrorText>
          {done && <OkText>{t('cabinet.passwordChanged')}</OkText>}
          <button className="button primary" type="submit" disabled={busy}>
            <LockKeyhole aria-hidden="true" />
            {t('common.save')}
          </button>
        </form>
        <section className="card stack">
          <h2 className="section-title">
            <Palette aria-hidden="true" />
            {t('theme.title')}
          </h2>
          <p className="note">{t('theme.lead')}</p>
          <ThemeSwitch />
        </section>
      </div>
    </>
  )
}
