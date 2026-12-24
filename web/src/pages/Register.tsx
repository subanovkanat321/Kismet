import { useId, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useLocation, useNavigate } from 'react-router-dom'
import { api, type ConsentText, type Me, type Purpose } from '../api'
import { CodeField, ResendButton, useLetter } from '../emailCode'
import { AuthShell } from '../layout/auth'
import { useScreen } from '../layout/site'
import { useSession } from '../session'
import { Check, ErrorText, Field, PasswordField, useBusy, useErrorText, useLanguage, useOnMount } from '../ui'

/**
 * Регистрация в два шага на одной странице. Сначала форма: с ней человек просит письмо с кодом.
 * Потом код из письма: вместе с ним на сервер уходит та же форма — и только тогда создаётся аккаунт.
 * Пока код не введён, на сервере нет ни аккаунта, ни потраченного приглашения: ошибся в адресе —
 * возвращаешься к форме («Изменить данные») и просишь письмо на верный.
 */
export default function Register() {
  const { t } = useTranslation()
  const language = useLanguage()
  const errorText = useErrorText()
  const navigate = useNavigate()
  const { enter } = useSession()
  const sentId = useId()

  // Тексты согласий: undefined — ещё не загружены
  const [texts, setTexts] = useState<ConsentText[]>()
  const [textsError, setTextsError] = useState<string>()
  // Менеджер присылает ссылку вида /register#invite=КОД: код уже вписан, набирать его не нужно.
  // Код стоит после «#» — эту часть адреса браузер серверу не отправляет, в журналы она не попадает
  const { hash } = useLocation()
  const [fromLink] = useState(() => (new URLSearchParams(hash.slice(1)).get('invite') ?? '').trim().slice(0, 40))
  const [inviteCode, setInviteCode] = useState(fromLink)
  const [email, setEmail] = useState('')
  const [phone, setPhone] = useState('')
  const [password, setPassword] = useState('')
  const [forRelative, setForRelative] = useState(false)
  const [adult, setAdult] = useState(false)
  const [notMarried, setNotMarried] = useState(false)
  const [consents, setConsents] = useState<Purpose[]>([])
  const [step, setStep] = useState<'form' | 'code'>('form')
  const [error, setError] = useState<string>()
  // Одно «занято» на все кнопки: пока уходит письмо, нельзя ни подтвердить код, ни попросить ещё одно
  const [busy, run] = useBusy()

  // Форма уходит на сервер оба раза целиком: сервер проверяет её и перед письмом, и перед
  // созданием аккаунта. Язык письма — тот, на котором человек сейчас читает сайт
  const form = { inviteCode, email, phone, password, forRelative, adult, notMarried, consents, language }
  const letter = useLetter(() => api.post('/api/v1/auth/register/code', form), t('register.lettersSpent'))

  useScreen(step)

  // Без текста согласия галочку поставить не на чем, а без неё сервер не зарегистрирует.
  // Поэтому сбой загрузки не прячем: показываем ошибку и «Повторить» — то, что человек уже
  // ввёл в форму, остаётся на месте.
  function loadTexts() {
    setTextsError(undefined)
    api.get<ConsentText[]>('/api/v1/consents/texts').then(setTexts, (e: unknown) => setTextsError(errorText(e)))
  }

  useOnMount(loadTexts)

  // При регистрации спрашиваем только обязательное согласие. Остальные (религия, здоровье,
  // фото) человек даёт позже, там, где впервые вводит такие данные.
  const profileText = texts?.find((text) => text.purpose === 'PROFILE')

  function requestCode(event: FormEvent) {
    event.preventDefault()
    void run(async () => {
      setError(undefined)
      // Сервер сначала проверяет форму и только потом отправляет письмо: ошибка в форме видна здесь же.
      // Если человек вернулся поправить телефон или пароль, а письмо на этот адрес ушло меньше
      // минуты назад, нового не будет — и это не ошибка: код из того письма действует (см. useLetter)
      const failed = await letter.ask()
      setError(failed)
      if (!failed) setStep('code')
    })
  }

  function confirm(event: FormEvent) {
    event.preventDefault()
    void run(async () => {
      setError(undefined)
      try {
        // Регистрация сразу открывает вход, и кто вошёл, сервер говорит в том же ответе
        await enter(await api.post<Me>('/api/v1/auth/register', { ...form, emailCode: letter.code }))
        navigate('/cabinet')
      } catch (e) {
        setError(errorText(e))
      }
    })
  }

  function resend() {
    void run(async () => {
      setError(undefined)
      setError(await letter.again())
    })
  }

  if (step === 'code') {
    return (
      <AuthShell title={t('register.codeTitle')} quote={t('auth.artRegister')}>
        <p className="ok" role="status" id={sentId}>
          {t(`emailCode.${letter.notice}`, { email: email.trim() })}
        </p>
        <form onSubmit={confirm}>
          <CodeField value={letter.code} onChange={(e) => letter.setCode(e.target.value)} aria-describedby={sentId} autoFocus />
          <ErrorText>{error}</ErrorText>
          <button className="button primary large wide" type="submit" disabled={busy}>
            {t('register.submit')}
          </button>
        </form>
        <div className="stack tight">
          <p className="note">{t('emailCode.spam')}</p>
          <ResendButton left={letter.left} disabled={busy} onClick={resend} />
          <button
            className="button quiet wide"
            type="button"
            disabled={busy}
            onClick={() => {
              setError(undefined)
              setStep('form')
            }}
          >
            {t('register.change')}
          </button>
        </div>
      </AuthShell>
    )
  }

  return (
    <AuthShell title={t('register.title')} lead={t('auth.registerLead')} quote={t('auth.artRegister')}>
      <form onSubmit={requestCode}>
        <Field
          label={t('register.inviteCode')}
          hint={fromLink && inviteCode === fromLink ? t('register.inviteFilled') : t('register.inviteHint')}
          name="inviteCode"
          value={inviteCode}
          onChange={(e) => setInviteCode(e.target.value)}
          autoCapitalize="characters"
          autoComplete="off"
          required
        />
        <Field
          label={t('common.email')}
          hint={t('register.emailHint')}
          name="email"
          type="email"
          inputMode="email"
          placeholder="name@example.com"
          value={email}
          onChange={(e) => setEmail(e.target.value)}
          autoComplete="email"
          autoCapitalize="none"
          spellCheck={false}
          maxLength={254}
          required
        />
        <Field
          label={t('common.phone')}
          hint={forRelative ? t('register.phoneHintRelative') : t('register.phoneHint')}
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
          hint={t('register.passwordHint')}
          name="password"
          value={password}
          onChange={(e) => setPassword(e.target.value)}
          autoComplete="new-password"
          minLength={8}
          maxLength={72}
          required
        />
        <fieldset>
          <legend>{t('register.forWhom')}</legend>
          <div className="chips">
            <label className="chip">
              <input type="radio" name="forWhom" checked={!forRelative} onChange={() => setForRelative(false)} />
              <span>{t('register.forSelf')}</span>
            </label>
            <label className="chip">
              <input type="radio" name="forWhom" checked={forRelative} onChange={() => setForRelative(true)} />
              <span>{t('register.forRelative')}</span>
            </label>
          </div>
        </fieldset>
        <div className="stack tight">
          <Check
            label={forRelative ? t('register.adultRelative') : t('register.adult')}
            checked={adult}
            onChange={(e) => setAdult(e.target.checked)}
            required
          />
          <Check
            label={forRelative ? t('register.notMarriedRelative') : t('register.notMarried')}
            checked={notMarried}
            onChange={(e) => setNotMarried(e.target.checked)}
            required
          />
        </div>
        {profileText && (
          <fieldset className="callout accent consent-box">
            <legend className="visually-hidden">{t('register.consent')}</legend>
            <Check
              label={language === 'ky' ? profileText.textKy : profileText.textRu}
              checked={consents.includes('PROFILE')}
              onChange={(e) => setConsents(e.target.checked ? ['PROFILE'] : [])}
              required
            />
          </fieldset>
        )}
        {textsError && (
          <>
            <ErrorText>{textsError}</ErrorText>
            <button className="button wide" type="button" onClick={loadTexts}>
              {t('ui.retry')}
            </button>
          </>
        )}
        <ErrorText>{error}</ErrorText>
        {/* Пока текста согласия нет, отправлять форму бесполезно: сервер откажет */}
        <button className="button primary large wide" type="submit" disabled={busy || !texts}>
          {t('emailCode.get')}
        </button>
      </form>
      <p className="note">
        {t('register.noCode')} <Link to="/invite">{t('register.askCode')}</Link>
      </p>
      <p className="note">
        {t('register.haveAccount')} <Link to="/login">{t('home.login')}</Link>
      </p>
    </AuthShell>
  )
}
