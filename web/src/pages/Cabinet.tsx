import { useCallback, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { Navigate } from 'react-router-dom'
import { api, type ConsentText, type Purpose } from '../api'
import { useSession } from '../session'
import { ErrorText, Field, useErrorText, useOnMount } from '../ui'

export default function Cabinet() {
  const { t } = useTranslation()
  const { me, logout } = useSession()
  if (!me) return <p>{t('common.loading')}</p>
  if (me.role !== 'PARTICIPANT' && me.role !== 'REPRESENTATIVE') return <Navigate to="/login" replace />

  return (
    <>
      <h2>{t('cabinet.title')}</h2>
      <p>{me.role === 'REPRESENTATIVE' ? t('cabinet.representative') : t('cabinet.participant')}</p>
      <p className="note">{t('cabinet.next')}</p>
      <ConsentList />
      <PasswordForm />
      <button className="button" type="button" onClick={() => void logout()}>
        {t('common.logout')}
      </button>
    </>
  )
}

function ConsentList() {
  const { t, i18n } = useTranslation()
  const errorText = useErrorText()
  const [texts, setTexts] = useState<ConsentText[]>([])
  const [given, setGiven] = useState<Purpose[]>([])
  const [error, setError] = useState<string>()

  const load = useCallback(async () => {
    try {
      const [allTexts, mine] = await Promise.all([
        api.get<ConsentText[]>('/api/v1/consents/texts'),
        api.get<{ purpose: Purpose }[]>('/api/v1/consents'),
      ])
      setTexts(allTexts)
      setGiven(mine.map((consent) => consent.purpose))
    } catch (e) {
      setError(errorText(e))
    }
  }, [errorText])

  useOnMount(() => void load())

  async function toggle(purpose: Purpose, give: boolean) {
    if (!give && !window.confirm(t('cabinet.withdrawWarning'))) return
    setError(undefined)
    try {
      if (give) await api.put(`/api/v1/consents/${purpose}`)
      else await api.delete(`/api/v1/consents/${purpose}`)
      await load()
    } catch (e) {
      setError(errorText(e))
    }
  }

  return (
    <section>
      <h3>{t('cabinet.consents')}</h3>
      <ul className="list">
        {texts.map((text) => {
          const has = given.includes(text.purpose)
          return (
            <li key={text.purpose}>
              <strong>{t(`purpose.${text.purpose}`)}</strong> · {has ? t('cabinet.consentGiven') : t('cabinet.consentNotGiven')}
              <small>{i18n.language === 'ky' ? text.textKy : text.textRu}</small>
              <button className="button small" type="button" onClick={() => void toggle(text.purpose, !has)}>
                {has ? t('cabinet.withdraw') : t('cabinet.give')}
              </button>
            </li>
          )
        })}
      </ul>
      <ErrorText>{error}</ErrorText>
    </section>
  )
}

function PasswordForm() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [currentPassword, setCurrent] = useState('')
  const [newPassword, setNew] = useState('')
  const [error, setError] = useState<string>()
  const [done, setDone] = useState(false)

  async function submit(event: FormEvent) {
    event.preventDefault()
    setError(undefined)
    setDone(false)
    try {
      await api.post('/api/v1/auth/password', { currentPassword, newPassword })
      setCurrent('')
      setNew('')
      setDone(true)
    } catch (e) {
      setError(errorText(e))
    }
  }

  return (
    <form onSubmit={submit}>
      <h3>{t('cabinet.changePassword')}</h3>
      <Field
        label={t('cabinet.currentPassword')}
        type="password"
        value={currentPassword}
        onChange={(e) => setCurrent(e.target.value)}
        autoComplete="current-password"
        required
      />
      <Field
        label={t('cabinet.newPassword')}
        hint={t('register.passwordHint')}
        type="password"
        value={newPassword}
        onChange={(e) => setNew(e.target.value)}
        autoComplete="new-password"
        minLength={8}
        required
      />
      <ErrorText>{error}</ErrorText>
      {done && <p className="ok">{t('cabinet.passwordChanged')}</p>}
      <button className="button" type="submit">
        {t('common.save')}
      </button>
    </form>
  )
}
