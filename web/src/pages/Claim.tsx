import { useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { api, ApiError, type ConsentText } from '../api'
import { AuthShell } from '../layout/auth'
import { useSession } from '../session'
import {
  Check,
  ErrorText,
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

/** Страница по ссылке от менеджера: человек принимает анкету, начатую родственником, или удаляет её. */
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
  const [password, setPassword] = useState('')
  const [adult, setAdult] = useState(false)
  const [notMarried, setNotMarried] = useState(false)
  const [agreed, setAgreed] = useState(false)
  const [error, setError] = useState<string>()
  const [busy, run] = useBusy()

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

  function accept(event: FormEvent) {
    event.preventDefault()
    void run(async () => {
      setError(undefined)
      try {
        await api.post(`/api/v1/claims/${token}/accept`, { password, adult, notMarried, consents: ['PROFILE'] })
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
      {state === 'ready' && (
        <>
          <p className="note">{t('profile.claim.until', { date: info ? dateText(info.expiresAt) : '' })}</p>
          <form onSubmit={accept}>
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
            <button className="button quiet danger-text wide" type="button" disabled={busy} onClick={() => void decline()}>
              {t('profile.claim.decline')}
            </button>
          </form>
        </>
      )}
    </AuthShell>
  )
}
