import { useState, type FormEvent, type ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useNavigate } from 'react-router-dom'
import { ArrowRight, Bell, Camera, ClipboardList, HeartHandshake, ListChecks, Lock, Settings, UserRoundPlus, Users } from 'lucide-react'
import { api, ApiError, type PhotoItem, type ProfileView, type TestView } from '../api'
import { trackPointer, useMedia } from '../fx/motion'
import { Rings } from '../fx/Rings'
import { nextStep, type Missing, type Progress, type Todo } from '../journey'
import { SceneBackdrop } from '../scene'
import { useSession } from '../session'
import { ErrorText, Field, Loading, useBusy, useDateText, useErrorText, useOnMount } from '../ui'

export default function Cabinet() {
  const { me } = useSession()
  return me?.role === 'REPRESENTATIVE' ? <RelativesCabinet /> : <OwnCabinet />
}

/**
 * Шапка кабинета: приветствие на фоне гор — та же картина, что на главной странице.
 * У участника в ней же шаги пути и ближайшее дело (children).
 */
function Hello({ title, lead, children }: { title: string; lead: ReactNode; children?: ReactNode }) {
  const { t } = useTranslation()
  // Кольца — только на широком экране. На телефоне им нет места, поэтому там их не прячем,
  // а вовсе не создаём: видеокарта и память телефона остаются свободными.
  const roomy = useMedia('(min-width: 48rem)')
  return (
    // Без вложенных блоков шапка низкая (plain): горам оставлено место под текстом
    <section className={children === undefined ? 'hello plain' : 'hello'}>
      <SceneBackdrop wide />
      <header className="hello-head">
        <p className="eyebrow light">{t('cabinet.title')}</p>
        {/* data-title — название страницы для вкладки браузера (см. ScrollManager). Сам заголовок
            для него не годится: в нём имя человека, а вкладку и историю видно и чужим глазам */}
        <h1 data-title={t('cabinet.title')}>{title}</h1>
        <p>{lead}</p>
      </header>
      {children}
      {roomy && <Rings />}
    </section>
  )
}

function OwnCabinet() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const navigate = useNavigate()
  const [progress, setProgress] = useState<Progress | null>()
  const [needConsent, setNeedConsent] = useState(false)
  const [error, setError] = useState<string>()
  const [busy, run] = useBusy()

  useOnMount(() => {
    void (async () => {
      try {
        const profile = (await api.get<ProfileView[]>('/api/v1/profiles'))[0]
        if (!profile) {
          setProgress(null)
          return
        }
        const [missing, test, photos] = await Promise.all([
          api.get<Missing[]>(`/api/v1/profiles/${profile.id}/missing`),
          api.get<TestView>(`/api/v1/profiles/${profile.id}/questions`),
          api.get<PhotoItem[]>(`/api/v1/profiles/${profile.id}/photos`),
        ])
        setProgress({
          profile,
          missing: missing ?? [],
          answered: test?.answered ?? 0,
          total: test?.total ?? 0,
          photos: (photos ?? []).filter((photo) => !photo.selfie).length,
        })
      } catch (e) {
        setError(errorText(e))
      }
    })()
  })

  async function create() {
    setError(undefined)
    try {
      const created = await api.post<ProfileView>('/api/v1/profiles')
      navigate(`/profile/${created.id}`)
    } catch (e) {
      // Согласие на анкету было отозвано: предлагаем дать его снова прямо здесь
      if (e instanceof ApiError && e.code === 'consent.profile_required') setNeedConsent(true)
      else setError(errorText(e))
    }
  }

  async function giveConsent() {
    try {
      await api.put('/api/v1/consents/PROFILE')
      setNeedConsent(false)
      await create()
    } catch (e) {
      setError(errorText(e))
    }
  }

  const name = progress?.profile.fields.name

  return (
    <>
      <Hello title={name ? `${t('cab.hello')}, ${name}!` : `${t('cab.hello')}!`} lead={t('cabinet.participant')}>
        {progress === undefined && !error && <Loading />}
        {progress !== undefined && <Journey progress={progress} busy={busy} onCreate={() => void run(create)} />}
      </Hello>
      <ErrorText>{error}</ErrorText>
      {progress !== undefined && (
        <div className="stack loose">
          {needConsent && <ProfileConsentPrompt busy={busy} onGive={() => void run(giveConsent)} />}
          {progress && <ProfileCard progress={progress} />}
          <section>
            <h2 className="section-title">{t('cab.sectionsTitle')}</h2>
            {/* trackPointer сообщает плитке, где над ней указатель: по этой точке CSS рисует свет или наклон */}
            <div className="tiles" onPointerMove={trackPointer}>
              <Tile to="/candidates" icon={<Users />} title={t('nav.candidates')} text={t('cab.tiles.candidates')} />
              <Tile to="/pairs" icon={<HeartHandshake />} title={t('nav.pairs')} text={t('cab.tiles.pairs')} />
              <Tile to="/inbox" icon={<Bell />} title={t('nav.inbox')} text={t('cab.tiles.inbox')} />
              <Tile to="/settings" icon={<Settings />} title={t('layout.settings')} text={t('cab.tiles.settings')} />
            </div>
          </section>
        </div>
      )}
    </>
  )
}

function Journey({ progress, busy, onCreate }: { progress: Progress | null; busy: boolean; onCreate: () => void }) {
  const { t } = useTranslation()
  const { todo, step, fields } = nextStep(progress)
  const id = progress?.profile.id
  const steps = ['profile', 'test', 'photos', 'review', 'matching'] as const
  const links: Partial<Record<Todo, string>> = {
    profile: `/profile/${id}`,
    test: `/profile/${id}/test`,
    photos: `/profile/${id}/photos`,
    submit: `/profile/${id}`,
    returned: `/profile/${id}`,
    hidden: `/profile/${id}`,
    approved: '/candidates',
  }
  const text = t(`cab.todo.${todo}.text`, { count: fields, answered: progress?.answered, total: progress?.total })

  return (
    <div className="journey" role="group" aria-labelledby="journey-title">
      <h2 id="journey-title" className="visually-hidden">
        {t('cab.journeyTitle')}
      </h2>
      <ol className="steps">
        {steps.map((key, index) => (
          <li
            key={key}
            className={index < step ? 'done' : index === step ? 'current' : undefined}
            aria-current={index === step ? 'step' : undefined}
          >
            {t(`cab.step.${key}`)}
          </li>
        ))}
      </ol>
      <div className="todo">
        <div>
          <p className="eyebrow">{t('cab.next')}</p>
          <h3>{t(`cab.todo.${todo}.title`)}</h3>
          <p>{text}</p>
          {todo === 'returned' && progress?.profile.returnReason && <p className="error">{progress.profile.returnReason}</p>}
        </div>
        {todo === 'create' ? (
          <button className="button primary" type="button" disabled={busy} onClick={onCreate}>
            {t('cab.todo.create.action')}
            <ArrowRight />
          </button>
        ) : (
          links[todo] && (
            <Link className="button primary" to={links[todo]}>
              {t(`cab.todo.${todo}.action` as 'cab.todo.profile.action')}
              <ArrowRight />
            </Link>
          )
        )}
      </div>
    </div>
  )
}

/** Без согласия «Анкета и подбор» новую анкету не создать (человек мог его отозвать). */
function ProfileConsentPrompt({ busy, onGive }: { busy: boolean; onGive: () => void }) {
  const { t } = useTranslation()
  return (
    <div className="consent-prompt">
      <Lock aria-hidden="true" />
      <div>
        <strong>{t('purpose.PROFILE')}</strong>
        <p className="note">
          {t('cab.profileConsent')} <Link to="/settings">{t('layout.settings')}</Link>
        </p>
      </div>
      <button className="button small" type="button" disabled={busy} onClick={onGive}>
        {t('profile.giveConsent')}
      </button>
    </div>
  )
}

const statusTone = { DRAFT: '', SUBMITTED: 'warn', APPROVED: 'ok', RETURNED: 'danger' } as const

function ProfileCard({ progress }: { progress: Progress }) {
  const { t } = useTranslation()
  const { profile, answered, total, photos } = progress
  return (
    <section className="card">
      <div className="row">
        <h2 className="section-title">{t('profile.number', { id: profile.id })}</h2>
        <span className={`badge ${statusTone[profile.status]}`}>{t(`profile.status.${profile.status}`)}</span>
      </div>
      <div className="quick">
        <Link to={`/profile/${profile.id}`}>
          <ClipboardList />
          <span>{t('profile.open')}</span>
        </Link>
        <Link to={`/profile/${profile.id}/test`}>
          <ListChecks />
          <span>{t('cab.testProgress', { answered, total })}</span>
          <progress max={total || 1} value={answered} aria-hidden="true" />
        </Link>
        <Link to={`/profile/${profile.id}/photos`}>
          <Camera />
          <span>{t('cab.photosCount', { count: photos })}</span>
        </Link>
      </div>
    </section>
  )
}

function Tile({ to, icon, title, text }: { to: string; icon: ReactNode; title: string; text: string }) {
  return (
    <Link className="tile" to={to} data-glow>
      <span className="icon-badge">{icon}</span>
      <strong>{title}</strong>
      <span>{text}</span>
      <ArrowRight className="tile-go" aria-hidden="true" />
    </Link>
  )
}

/** Кабинет представителя: анкеты родных, которые он начал. */
function RelativesCabinet() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const dateText = useDateText()
  const navigate = useNavigate()
  const [profiles, setProfiles] = useState<ProfileView[]>()
  const [phone, setPhone] = useState('')
  const [needConsent, setNeedConsent] = useState(false)
  const [error, setError] = useState<string>()
  // Здесь защита от второго нажатия особенно важна: одинаковые анкеты родственника сервер
  // не отсекает, и двойное нажатие создало бы две
  const [busy, run] = useBusy()

  useOnMount(() => {
    api
      .get<ProfileView[]>('/api/v1/profiles')
      .then(setProfiles)
      .catch((e: unknown) => setError(errorText(e)))
  })

  function submit(event: FormEvent) {
    // Отменяем отправку формы самим браузером всегда — и когда запрос уже в пути
    event.preventDefault()
    void run(create)
  }

  async function create() {
    setError(undefined)
    try {
      const created = await api.post<ProfileView>('/api/v1/profiles', { ownerPhone: phone })
      navigate(`/profile/${created.id}`)
    } catch (e) {
      if (e instanceof ApiError && e.code === 'consent.profile_required') setNeedConsent(true)
      else setError(errorText(e))
    }
  }

  async function giveConsent() {
    try {
      await api.put('/api/v1/consents/PROFILE')
      setNeedConsent(false)
      await create()
    } catch (e) {
      setError(errorText(e))
    }
  }

  return (
    <>
      <Hello
        title={t('profile.relatives.title')}
        lead={
          <>
            {t('cabinet.representative')} {t('cab.relativesLead')}
          </>
        }
      />
      {!profiles && !error && <Loading />}
      {profiles && (
        <div className="stack loose">
          {profiles.length === 0 && <p className="note">{t('cab.noRelatives')}</p>}
          {profiles.length > 0 && (
            <ul className="list">
              {profiles.map((profile) => (
                <li key={profile.id}>
                  <div className="row" style={{ width: '100%' }}>
                    <strong>
                      {t('profile.number', { id: profile.id })}
                      {profile.fields.name ? ` · ${profile.fields.name}` : ''}
                    </strong>
                    <span className={`badge ${statusTone[profile.status]}`}>{t(`profile.status.${profile.status}`)}</span>
                  </div>
                  {!profile.claimed && profile.claimExpiresAt && (
                    <small>{t('profile.relatives.waiting', { date: dateText(profile.claimExpiresAt) })}</small>
                  )}
                  <span className="actions">
                    <Link className="button small" to={`/profile/${profile.id}`}>
                      {t('profile.open')}
                    </Link>
                    <Link className="button small" to={`/profile/${profile.id}/test`}>
                      {t('profile.test')}
                    </Link>
                  </span>
                </li>
              ))}
            </ul>
          )}
          <form className="card" onSubmit={submit}>
            <h2 className="section-title">
              <UserRoundPlus aria-hidden="true" />
              {t('profile.relatives.add')}
            </h2>
            <Field
              label={t('profile.relatives.phone')}
              hint={t('profile.relatives.phoneHint')}
              name="ownerPhone"
              type="tel"
              value={phone}
              onChange={(e) => setPhone(e.target.value)}
              placeholder="+996 700 123 456"
              required
            />
            {needConsent && <ProfileConsentPrompt busy={busy} onGive={() => void run(giveConsent)} />}
            <ErrorText>{error}</ErrorText>
            <button className="button primary" type="submit" disabled={busy}>
              {t('profile.relatives.add')}
            </button>
          </form>
        </div>
      )}
      {!profiles && <ErrorText>{error}</ErrorText>}
    </>
  )
}
