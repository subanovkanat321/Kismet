import { useCallback, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { useNavigate } from 'react-router-dom'
import { Eye, EyeOff, LogOut, Trash2 } from 'lucide-react'
import { api, type ConsentText, type ProfileView, type Purpose } from '../api'
import { useSession } from '../session'
import {
  ErrorText,
  Modal,
  OkText,
  PageHead,
  PasswordField,
  ThemeSwitch,
  useBusy,
  useConfirm,
  useErrorText,
  useLanguage,
  useOnMount,
} from '../ui'

/** Оформление, пауза, согласия, пароль, выход и удаление аккаунта. */
export default function Settings() {
  const { t } = useTranslation()
  return (
    <>
      <PageHead title={t('settings.title')} lead={t('settings.lead')} />
      <div className="stack loose">
        <Appearance />
        <Pause />
        <ConsentList />
        <PasswordForm />
        <Account />
      </div>
    </>
  )
}

/** Выбор оформления: зелёное или розовое. Меняется сразу и хранится на этом устройстве. */
function Appearance() {
  const { t } = useTranslation()
  return (
    <section className="card">
      <h2 className="section-title">{t('theme.title')}</h2>
      <p className="note">{t('theme.lead')}</p>
      <ThemeSwitch />
    </section>
  )
}

/**
 * Пауза: скрыть одобренную анкету, не удаляя её. Та же кнопка стоит в самом низу анкеты, но там
 * о ней мало кто узнаёт, а человеку, который с кем-то уже знакомится, она нужна в первую очередь.
 * Раздел видит только хозяин анкеты: родственник за человека паузу не ставит.
 */
function Pause() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [profile, setProfile] = useState<ProfileView>()
  const [error, setError] = useState<string>()
  const [busy, run] = useBusy()

  useOnMount(() => {
    api.get<ProfileView[]>('/api/v1/profiles').then(
      (profiles) => setProfile(profiles.find((item) => item.access === 'OWNER')),
      // Не загрузилось — раздела просто нет: та же кнопка остаётся в анкете
      () => undefined,
    )
  })

  if (!profile) return null
  const { id, hidden } = profile
  const approved = profile.status === 'APPROVED'

  function toggle() {
    void run(async () => {
      setError(undefined)
      try {
        setProfile(await api.put<ProfileView>(`/api/v1/profiles/${id}/hidden`, { hidden: !hidden }))
      } catch (e) {
        setError(errorText(e))
      }
    })
  }

  return (
    <section className="card" aria-labelledby="pause-title">
      <h2 className="section-title" id="pause-title">
        {t('settings.pauseTitle')}
      </h2>
      <p className="note">{!approved ? t('settings.pauseLater') : hidden ? t('profile.hiddenNote') : t('settings.pauseLead')}</p>
      <ErrorText>{error}</ErrorText>
      {approved && (
        <div>
          <button className="button" type="button" disabled={busy} onClick={toggle}>
            {hidden ? <Eye aria-hidden="true" /> : <EyeOff aria-hidden="true" />}
            {hidden ? t('profile.show') : t('profile.hide')}
          </button>
        </div>
      )}
    </section>
  )
}

const order: Purpose[] = ['PROFILE', 'PHOTO', 'RELIGION', 'HEALTH']

function ConsentList() {
  const { t } = useTranslation()
  const language = useLanguage()
  const errorText = useErrorText()
  const confirm = useConfirm()
  const [texts, setTexts] = useState<ConsentText[]>([])
  const [given, setGiven] = useState<Purpose[]>([])
  const [error, setError] = useState<string>()
  const [busy, run] = useBusy()

  const load = useCallback(async () => {
    try {
      const [allTexts, mine] = await Promise.all([
        api.get<ConsentText[]>('/api/v1/consents/texts'),
        api.get<{ purpose: Purpose }[]>('/api/v1/consents'),
      ])
      // Всегда в одном порядке: сначала обязательное согласие, потом отдельные
      setTexts([...allTexts].sort((one, two) => order.indexOf(one.purpose) - order.indexOf(two.purpose)))
      setGiven(mine.map((consent) => consent.purpose))
    } catch (e) {
      setError(errorText(e))
    }
  }, [errorText])

  useOnMount(() => void load())

  async function toggle(purpose: Purpose, give: boolean) {
    if (!give) {
      const agreed = await confirm({
        title: t('settings.withdrawTitle', { name: t(`purpose.${purpose}`) }),
        text: purpose === 'PROFILE' ? t('settings.withdrawProfile') : t('cabinet.withdrawWarning'),
        confirmLabel: t('cabinet.withdraw'),
        danger: true,
      })
      if (!agreed) return
    }
    await run(async () => {
      setError(undefined)
      try {
        if (give) await api.put(`/api/v1/consents/${purpose}`)
        else await api.delete(`/api/v1/consents/${purpose}`)
        await load()
      } catch (e) {
        setError(errorText(e))
      }
    })
  }

  return (
    <section className="card">
      <h2 className="section-title">{t('cabinet.consents')}</h2>
      <p className="note">{t('settings.consentsLead')}</p>
      <ul className="consents">
        {texts.map((text) => {
          const has = given.includes(text.purpose)
          return (
            <li key={text.purpose}>
              <div className="row">
                <strong>{t(`purpose.${text.purpose}`)}</strong>
                <span className={`badge ${has ? 'ok' : ''}`}>{has ? t('cabinet.consentGiven') : t('cabinet.consentNotGiven')}</span>
              </div>
              <small>{language === 'ky' ? text.textKy : text.textRu}</small>
              <button
                className={`button small ${has ? 'quiet danger-text' : ''}`}
                type="button"
                disabled={busy}
                onClick={() => void toggle(text.purpose, !has)}
              >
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
  const [busy, run] = useBusy()

  function submit(event: FormEvent) {
    event.preventDefault()
    void run(async () => {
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
    })
  }

  return (
    <form className="card" onSubmit={submit}>
      <h2 className="section-title">{t('cabinet.changePassword')}</h2>
      <p className="note">{t('settings.passwordLead')}</p>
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
        hint={t('register.passwordHint')}
        name="newPassword"
        value={newPassword}
        onChange={(e) => setNew(e.target.value)}
        autoComplete="new-password"
        minLength={8}
        maxLength={72}
        required
      />
      <ErrorText>{error}</ErrorText>
      {done && <OkText>{t('cabinet.passwordChanged')}</OkText>}
      <div>
        <button className="button primary" type="submit" disabled={busy}>
          {t('common.save')}
        </button>
      </div>
    </form>
  )
}

function Account() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const navigate = useNavigate()
  const { logout, forget } = useSession()
  const [deleting, setDeleting] = useState(false)
  const [password, setPassword] = useState('')
  const [error, setError] = useState<string>()
  const [logoutError, setLogoutError] = useState<string>()
  // Одно «занято» на выход и удаление: оба закрывают вход, вместе им идти незачем
  const [busy, run] = useBusy()

  async function signOut() {
    setLogoutError(undefined)
    try {
      await logout(() => navigate('/'))
    } catch (e) {
      // Выйти не получилось — человек всё ещё вошёл. Молчать нельзя: на чужом телефоне
      // он ушёл бы, думая, что вышел
      setLogoutError(errorText(e))
    }
  }

  function remove(event: FormEvent) {
    event.preventDefault()
    void run(async () => {
      setError(undefined)
      try {
        await api.post('/api/v1/auth/account/delete', { password })
        // Сервер уже удалил аккаунт и закрыл вход: спрашивать его «кто я» незачем
        forget(() => navigate('/', { state: { deleted: true } }))
      } catch (e) {
        setError(errorText(e))
      }
    })
  }

  return (
    <section className="card">
      <h2 className="section-title">{t('settings.account')}</h2>
      <div className="row">
        <p className="note">{t('settings.logoutLead')}</p>
        <button className="button" type="button" disabled={busy} onClick={() => void run(signOut)}>
          <LogOut />
          {t('common.logout')}
        </button>
      </div>
      <ErrorText>{logoutError}</ErrorText>
      <div className="danger-zone">
        <div>
          <h3>{t('settings.deleteTitle')}</h3>
          <p className="note">{t('settings.deleteLead')}</p>
        </div>
        <button className="button quiet danger-text" type="button" onClick={() => setDeleting(true)}>
          <Trash2 />
          {t('settings.deleteButton')}
        </button>
      </div>
      {deleting && (
        <Modal
          title={t('settings.deleteTitle')}
          onClose={() => {
            setDeleting(false)
            setPassword('')
            setError(undefined)
          }}
        >
          <p>{t('settings.deleteLead')}</p>
          <form onSubmit={remove}>
            <PasswordField
              label={t('settings.deletePassword')}
              name="deletePassword"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              autoComplete="current-password"
              required
            />
            <ErrorText>{error}</ErrorText>
            <div className="modal-actions">
              <button className="button" type="button" onClick={() => setDeleting(false)}>
                {t('ui.cancel')}
              </button>
              <button className="button danger" type="submit" disabled={busy}>
                {t('settings.deleteConfirm')}
              </button>
            </div>
          </form>
        </Modal>
      )}
    </section>
  )
}
