import { useCallback, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, Navigate, useNavigate } from 'react-router-dom'
import { api, type ConsentText, type ProfileView, type Purpose } from '../api'
import { useSession } from '../session'
import { ErrorText, Field, useDateText, useErrorText, useOnMount } from '../ui'

export default function Cabinet() {
  const { t } = useTranslation()
  const { me, logout } = useSession()
  if (!me) return <p>{t('common.loading')}</p>
  if (me.role !== 'PARTICIPANT' && me.role !== 'REPRESENTATIVE') return <Navigate to="/login" replace />

  return (
    <>
      <h2>{t('cabinet.title')}</h2>
      <p>{me.role === 'REPRESENTATIVE' ? t('cabinet.representative') : t('cabinet.participant')}</p>
      {me.role === 'PARTICIPANT' && <Sections />}
      <ProfileList representative={me.role === 'REPRESENTATIVE'} />
      <ConsentList />
      <PasswordForm />
      <button className="button" type="button" onClick={() => void logout()}>
        {t('common.logout')}
      </button>
    </>
  )
}

/** Переходы участника: кандидаты, пары, сообщения (с числом непрочитанных). */
function Sections() {
  const { t } = useTranslation()
  const [unread, setUnread] = useState(0)

  useOnMount(() => {
    api
      .get<{ unread: number }>('/api/v1/notifications')
      .then((inbox) => setUnread(inbox.unread))
      .catch(() => undefined)
  })

  return (
    <nav className="sections">
      <Link to="/candidates">{t('nav.candidates')}</Link>
      <Link to="/pairs">{t('nav.pairs')}</Link>
      <Link to="/inbox">{unread > 0 ? <strong>{t('nav.inboxUnread', { count: unread })}</strong> : t('nav.inbox')}</Link>
    </nav>
  )
}

/** Своя анкета участника или анкеты родных у представителя. */
function ProfileList({ representative }: { representative: boolean }) {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const dateText = useDateText()
  const navigate = useNavigate()
  const [profiles, setProfiles] = useState<ProfileView[]>()
  const [phone, setPhone] = useState('')
  const [error, setError] = useState<string>()

  useOnMount(() => {
    api
      .get<ProfileView[]>('/api/v1/profiles')
      .then(setProfiles)
      .catch((e: unknown) => setError(errorText(e)))
  })

  async function create(event?: FormEvent) {
    event?.preventDefault()
    setError(undefined)
    try {
      const created = await api.post<ProfileView>('/api/v1/profiles', representative ? { ownerPhone: phone } : undefined)
      navigate(`/profile/${created.id}`)
    } catch (e) {
      setError(errorText(e))
    }
  }

  if (!profiles) return <ErrorText>{error}</ErrorText>

  return (
    <section>
      <h3>{representative ? t('profile.relatives.title') : t('profile.title')}</h3>
      <ul className="list">
        {profiles.map((profile) => (
          <li key={profile.id}>
            <strong>
              {t('profile.number', { id: profile.id })}
              {profile.fields.name ? ` · ${profile.fields.name}` : ''}
            </strong>
            <span>{t(`profile.status.${profile.status}`)}</span>
            {!profile.claimed && profile.claimExpiresAt && (
              <small>{t('profile.relatives.waiting', { date: dateText(profile.claimExpiresAt) })}</small>
            )}
            <span className="actions">
              <Link to={`/profile/${profile.id}`}>{t('profile.open')}</Link>
              <Link to={`/profile/${profile.id}/test`}>{t('profile.test')}</Link>
            </span>
          </li>
        ))}
      </ul>
      {!representative && profiles.length === 0 && (
        <button className="button" type="button" onClick={() => void create()}>
          {t('profile.create')}
        </button>
      )}
      {representative && (
        <form onSubmit={create}>
          <Field
            label={t('profile.relatives.phone')}
            hint={t('profile.relatives.phoneHint')}
            type="tel"
            value={phone}
            onChange={(e) => setPhone(e.target.value)}
            placeholder="+996 700 123 456"
            required
          />
          <button className="button" type="submit">
            {t('profile.relatives.add')}
          </button>
        </form>
      )}
      <ErrorText>{error}</ErrorText>
    </section>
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
