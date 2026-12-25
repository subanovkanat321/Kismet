import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { useNavigate } from 'react-router-dom'
import { Eye, EyeOff, LogOut, Pencil, Trash2 } from 'lucide-react'
import { api, ApiError, type ConsentText, type ProfileView, type Purpose } from '../api'
import { useSession } from '../session'
import { phoneText } from '../text'
import {
  Check,
  ErrorText,
  Field,
  Modal,
  OkText,
  PageHead,
  PasswordField,
  ThemeSwitch,
  useBusy,
  useConfirm,
  useErrorText,
  useFocusNext,
  useLanguage,
  useOnMount,
} from '../ui'

/** Оформление, пауза, письма, телефон, согласия, пароль, выход и удаление аккаунта. */
export default function Settings() {
  const { t } = useTranslation()
  return (
    <>
      <PageHead title={t('settings.title')} lead={t('settings.lead')} />
      <div className="stack loose">
        <Appearance />
        <Pause />
        <Letters />
        <OwnPhone />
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

/**
 * Письмо «В кабинете есть новости»: включено, пока человек сам его не выключит. Что в письме и
 * когда оно уходит, решает сервер (NewsMail); здесь только выключатель.
 * Галочка показывает то, что записано на сервере, а не то, что нажато: если запрос не прошёл,
 * она остаётся прежней, и рядом стоит ошибка.
 * Настройка не загрузилась — раздел остаётся на месте с ошибкой и кнопкой «Повторить»: о письмах
 * человеку рассказало само письмо, и раздел, которого на странице нет, он искал бы зря. Галочки
 * при этом нет — поставленная наугад, она обманула бы.
 */
function Letters() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [enabled, setEnabled] = useState<boolean>()
  const [error, setError] = useState<string>()
  const [busy, run] = useBusy()
  const focusNext = useFocusNext()

  /** @param retry загрузка по кнопке «Повторить»: кнопка со страницы исчезнет, фокус переходит на галочку */
  async function load(retry = false) {
    setError(undefined)
    try {
      const setting = await api.get<{ enabled: boolean }>('/api/v1/notifications/mail')
      if (retry) focusNext('letters-on')
      setEnabled(setting.enabled)
    } catch (e) {
      setError(errorText(e))
    }
  }

  useOnMount(() => void load())

  // Ответа ещё нет: раздел появится вместе с ним — с галочкой или с ошибкой. Пока идёт «Повторить»
  // (busy), раздел остаётся на месте: иначе кнопка исчезла бы из-под фокуса
  if (enabled === undefined && !error && !busy) return null

  function change(next: boolean) {
    void run(async () => {
      setError(undefined)
      try {
        const saved = await api.put<{ enabled: boolean }>('/api/v1/notifications/mail', { enabled: next })
        setEnabled(saved.enabled)
      } catch (e) {
        setError(errorText(e))
      }
    })
  }

  return (
    <section className="card" aria-labelledby="letters-title">
      <h2 className="section-title" id="letters-title">
        {t('settings.lettersTitle')}
      </h2>
      <p className="note">{t('settings.lettersLead')}</p>
      {enabled === undefined ? (
        <>
          <ErrorText>{error}</ErrorText>
          <div>
            <button className="button" type="button" disabled={busy} onClick={() => void run(() => load(true))}>
              {t('ui.retry')}
            </button>
          </div>
        </>
      ) : (
        <>
          <Check id="letters-on" label={t('settings.lettersOn')} checked={enabled} disabled={busy} onChange={(e) => change(e.target.checked)} />
          <ErrorText>{error}</ErrorText>
        </>
      )}
    </section>
  )
}

interface PhoneView {
  phone: string | null
  confirmed: boolean
  /** Сколько раз номер ещё можно исправить. У подтверждённого номера — ноль. */
  changesLeft: number
}

/**
 * Свой телефон. Номер человек вписал при регистрации сам; менеджер подтверждает его звонком,
 * когда проверяет анкету. До этого опечатку можно исправить здесь — не больше пяти раз, о чём
 * форма говорит заранее; после — номер не меняется: по нему человека уже проверили.
 * У родственника (өкүл) своей анкеты нет, и звонка ему не будет: ему обещание о звонке не пишем.
 * Номер не загрузился — раздел остаётся на месте с ошибкой и кнопкой «Повторить»: сюда человека
 * отправляет менеджер («проверьте номер в настройках»), и пропавший раздел он искал бы зря.
 */
function OwnPhone() {
  const { t } = useTranslation()
  const { me } = useSession()
  const errorText = useErrorText()
  const [view, setView] = useState<PhoneView>()
  const [loadError, setLoadError] = useState<string>()
  const [open, setOpen] = useState(false)
  const [phone, setPhone] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = useState<string>()
  const [done, setDone] = useState(false)
  // Пока форма была открыта, менеджер подтвердил прежний номер
  const [meanwhile, setMeanwhile] = useState(false)
  const [busy, run] = useBusy()
  const focusNext = useFocusNext()
  const opener = useRef<HTMLButtonElement>(null)
  const wasOpen = useRef(false)

  /** @param retry загрузка по кнопке «Повторить»: кнопка со страницы исчезнет, фокус переходит на сам номер */
  async function load(retry = false) {
    setLoadError(undefined)
    try {
      const loaded = await api.get<PhoneView>('/api/v1/auth/phone')
      if (retry) focusNext('phone-own')
      setView(loaded)
    } catch (e) {
      setLoadError(errorText(e))
    }
  }

  useOnMount(() => void load())

  // Форма закрылась (номер сохранён или человек передумал): фокус возвращаем на кнопку, которая
  // её открывала. Иначе он остался бы «нигде», и путь с клавиатуры начался бы с начала страницы.
  // Кнопки может уже не быть (номер подтверждён, попытки кончились) — тогда фокус ставит focusNext
  useEffect(() => {
    if (wasOpen.current && !open) opener.current?.focus({ preventScroll: true })
    wasOpen.current = open
  }, [open])

  if (!view) {
    // Ответа ещё нет: раздел появится вместе с ним. Пока идёт «Повторить» (busy), раздел остаётся
    // на месте: иначе кнопка исчезла бы из-под фокуса
    if (!loadError && !busy) return null
    return (
      <section className="card" aria-labelledby="phone-title">
        <h2 className="section-title" id="phone-title">
          {t('settings.phoneTitle')}
        </h2>
        <ErrorText>{loadError}</ErrorText>
        <div>
          <button className="button" type="button" disabled={busy} onClick={() => void run(() => load(true))}>
            {t('ui.retry')}
          </button>
        </div>
      </section>
    )
  }
  // Телефона у аккаунта нет — показывать нечего
  if (!view.phone) return null

  function close() {
    setOpen(false)
    setPhone('')
    setPassword('')
    setError(undefined)
  }

  function submit(event: FormEvent) {
    event.preventDefault()
    void run(async () => {
      setError(undefined)
      try {
        setView(await api.put<PhoneView>('/api/v1/auth/phone', { phone, password }))
        close()
        setDone(true)
        // Если это было последнее исправление, кнопки «Исправить номер» больше нет: фокус — на строке
        // «попытки закончились». Строки нет (исправления остались) — фокус вернётся на кнопку
        focusNext('phone-own-spent')
      } catch (e) {
        const code = e instanceof ApiError ? e.code : undefined
        if (code === 'phone.confirmed') {
          // Пока форма была открыта, менеджер дозвонился и подтвердил прежний номер: менять его
          // уже нельзя. Форма исчезает, и человеку нужно сказать почему
          setView((before) => before && { ...before, confirmed: true, changesLeft: 0 })
          close()
          setMeanwhile(true)
          focusNext('phone-own-meanwhile')
          return
        }
        if (code === 'phone.changes_spent') {
          // Попыток не осталось (их потратили в другой вкладке). Об этом скажет сам раздел
          setView((before) => before && { ...before, changesLeft: 0 })
          close()
          focusNext('phone-own-spent')
          return
        }
        setError(errorText(e))
        if (code === 'phone.taken') {
          // Отказ «номер занят» тоже тратит попытку. Последняя — форма исчезает, отказ остаётся на месте
          const left = Math.max(0, (view?.changesLeft ?? 1) - 1)
          setView((before) => before && { ...before, changesLeft: left })
          if (left === 0) {
            setOpen(false)
            setPhone('')
            setPassword('')
            focusNext('phone-own-spent')
          }
        }
      }
    })
  }

  const spent = !view.confirmed && view.changesLeft <= 0
  const note = view.confirmed ? 'settings.phoneConfirmed' : me?.role === 'REPRESENTATIVE' ? 'settings.phoneRelative' : 'settings.phonePending'

  return (
    <section className="card" aria-labelledby="phone-title">
      <h2 className="section-title" id="phone-title">
        {t('settings.phoneTitle')}
      </h2>
      <p className="phone-own" id="phone-own" tabIndex={-1}>
        {phoneText(view.phone)}
      </p>
      <p className="note">
        {t(note)}
        {!view.confirmed && !spent && ` ${t('settings.phoneFix')}`}
      </p>
      {meanwhile && (
        <p className="error" id="phone-own-meanwhile" tabIndex={-1}>
          {t('settings.phoneConfirmedMeanwhile')}
        </p>
      )}
      {done && <OkText>{t('settings.phoneSaved')}</OkText>}
      {spent && (
        <>
          <ErrorText>{error}</ErrorText>
          <p className="note" id="phone-own-spent" tabIndex={-1}>
            {t('settings.phoneFixesSpent')}
          </p>
        </>
      )}
      {!view.confirmed && !spent && !open && (
        <div>
          <button
            className="button"
            type="button"
            ref={opener}
            onClick={() => {
              setDone(false)
              setOpen(true)
            }}
          >
            <Pencil aria-hidden="true" />
            {t('settings.phoneChange')}
          </button>
        </div>
      )}
      {!view.confirmed && !spent && open && (
        <form className="stack" onSubmit={submit}>
          <p className="note">{t('settings.phoneFixesLeft', { count: view.changesLeft })}</p>
          <Field
            label={t('settings.phoneNew')}
            hint={t('settings.phoneNewHint')}
            name="phone"
            type="tel"
            value={phone}
            onChange={(e) => setPhone(e.target.value)}
            autoComplete="tel"
            placeholder="+996 700 123 456"
            autoFocus
            required
          />
          <PasswordField
            label={t('cabinet.currentPassword')}
            name="password"
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            autoComplete="current-password"
            required
          />
          <ErrorText>{error}</ErrorText>
          <div className="actions">
            <button className="button primary" type="submit" disabled={busy}>
              {t('settings.phoneSave')}
            </button>
            <button className="button" type="button" disabled={busy} onClick={close}>
              {t('ui.cancel')}
            </button>
          </div>
        </form>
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
