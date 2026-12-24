import { useId, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { api, ApiError, type ConsentText } from '../api'
import { CodeField, ResendButton, useLetter } from '../emailCode'
import { AuthShell } from '../layout/auth'
import { useScreen } from '../layout/site'
import { useSession } from '../session'
import {
  Check,
  ErrorText,
  Field,
  Loading,
  OkText,
  PasswordField,
  useBusy,
  useConfirm,
  useDateText,
  useErrorText,
  useLanguage,
  useOnMount,
} from '../ui'

/**
 * Страница по ссылке от менеджера: человек принимает анкету, начатую родственником, или удаляет её.
 *
 * Принимая, он получает свой аккаунт. Сначала называет почту — она станет логином — и получает
 * на неё письмо с кодом. Потом вводит код, придумывает пароль и соглашается. Телефон спрашивать
 * не нужно: его уже указал родственник.
 */
export default function Claim() {
  const { token } = useParams()
  const { t } = useTranslation()
  const language = useLanguage()
  const errorText = useErrorText()
  const dateText = useDateText()
  const navigate = useNavigate()
  const confirm = useConfirm()
  const { refresh } = useSession()
  const [info, setInfo] = useState<{ profileNumber: number; expiresAt: string }>()
  const [consent, setConsent] = useState<ConsentText>()
  // failed — страницу не удалось загрузить (нет связи, сбой сервера): о самой ссылке мы ничего не узнали
  const [state, setState] = useState<'loading' | 'ready' | 'invalid' | 'failed' | 'declined'>('loading')
  const sentId = useId()
  const [step, setStep] = useState<'email' | 'code'>('email')
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [adult, setAdult] = useState(false)
  const [notMarried, setNotMarried] = useState(false)
  const [agreed, setAgreed] = useState(false)
  const [error, setError] = useState<string>()
  const [busy, run] = useBusy()
  const letter = useLetter(() => api.post(`/api/v1/claims/${token}/code`, { email, language }), t('profile.claim.lettersSpent'))

  useScreen(step)

  async function load() {
    setError(undefined)
    setState('loading')
    try {
      const [claim, texts] = await Promise.all([
        api.get<{ profileNumber: number; expiresAt: string }>(`/api/v1/claims/${token}`),
        api.get<ConsentText[]>('/api/v1/consents/texts'),
      ])
      setInfo(claim)
      setConsent(texts.find((text) => text.purpose === 'PROFILE'))
      setState('ready')
    } catch (e) {
      // «Ссылка не работает» говорим, только когда так ответил сервер. Ссылка одноразовая:
      // из-за сбоя связи человек не должен решить, что она пропала
      if (e instanceof ApiError && (e.code === 'claim.invalid' || e.status === 404)) {
        setState('invalid')
      } else {
        setError(errorText(e))
        setState('failed')
      }
    }
  }

  useOnMount(() => void load())

  function requestCode(event: FormEvent) {
    event.preventDefault()
    void run(async () => {
      setError(undefined)
      const failed = await letter.ask()
      setError(failed)
      if (!failed) setStep('code')
    })
  }

  function resend() {
    void run(async () => {
      setError(undefined)
      setError(await letter.again())
    })
  }

  function accept(event: FormEvent) {
    event.preventDefault()
    void run(async () => {
      setError(undefined)
      try {
        await api.post(`/api/v1/claims/${token}/accept`, {
          email,
          emailCode: letter.code,
          password,
          adult,
          notMarried,
          consents: ['PROFILE'],
        })
        await refresh()
        navigate(`/profile/${info?.profileNumber}`)
      } catch (e) {
        setError(errorText(e))
      }
    })
  }

  async function decline() {
    if (!(await confirm({ title: t('profile.claim.declineConfirm'), confirmLabel: t('profile.claim.decline'), danger: true }))) return
    await run(async () => {
      try {
        await api.post(`/api/v1/claims/${token}/decline`)
        setState('declined')
      } catch (e) {
        setError(errorText(e))
      }
    })
  }

  if (state === 'loading') return <Loading />

  return (
    <AuthShell
      title={t('profile.claim.title')}
      lead={state === 'ready' ? t('profile.claim.lead', { id: info?.profileNumber }) : undefined}
      quote={t('auth.artClaim')}
    >
      {state === 'invalid' && (
        <>
          <p className="error">{t('profile.claim.invalid')}</p>
          <Link className="button wide" to="/">
            {t('ui.toHome')}
          </Link>
        </>
      )}
      {state === 'failed' && (
        <>
          <ErrorText>{error}</ErrorText>
          <button className="button wide" type="button" onClick={() => void load()}>
            {t('ui.retry')}
          </button>
        </>
      )}
      {state === 'declined' && <OkText>{t('profile.claim.declined')}</OkText>}
      {state === 'ready' && step === 'email' && (
        <>
          <p className="note">{t('profile.claim.until', { date: info ? dateText(info.expiresAt) : '' })}</p>
          <form onSubmit={requestCode}>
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
            <ErrorText>{error}</ErrorText>
            <button className="button primary large wide" type="submit" disabled={busy}>
              {t('emailCode.get')}
            </button>
            <button className="button quiet danger-text wide" type="button" disabled={busy} onClick={() => void decline()}>
              {t('profile.claim.decline')}
            </button>
          </form>
        </>
      )}
      {state === 'ready' && step === 'code' && (
        <>
          <p className="ok" role="status" id={sentId}>
            {t(`emailCode.${letter.notice}`, { email: email.trim() })}
          </p>
          <form onSubmit={accept}>
            <CodeField value={letter.code} onChange={(e) => letter.setCode(e.target.value)} aria-describedby={sentId} autoFocus />
            <PasswordField
              label={t('profile.claim.password')}
              hint={t('register.passwordHint')}
              name="password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              autoComplete="new-password"
              minLength={8}
              maxLength={72}
              required
            />
            <div className="stack tight">
              <Check label={t('register.adult')} checked={adult} onChange={(e) => setAdult(e.target.checked)} required />
              <Check label={t('register.notMarried')} checked={notMarried} onChange={(e) => setNotMarried(e.target.checked)} required />
            </div>
            <div className="callout accent consent-box">
              <Check
                label={consent ? (language === 'ky' ? consent.textKy : consent.textRu) : t('purpose.PROFILE')}
                checked={agreed}
                onChange={(e) => setAgreed(e.target.checked)}
                required
              />
            </div>
            <ErrorText>{error}</ErrorText>
            <button className="button primary large wide" type="submit" disabled={busy}>
              {t('profile.claim.accept')}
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
                setStep('email')
              }}
            >
              {t('emailCode.changeEmail')}
            </button>
            <button className="button quiet danger-text wide" type="button" disabled={busy} onClick={() => void decline()}>
              {t('profile.claim.decline')}
            </button>
          </div>
        </>
      )}
    </AuthShell>
  )
}
