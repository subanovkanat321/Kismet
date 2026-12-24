import { useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useNavigate } from 'react-router-dom'
import { api, type ConsentText, type Me, type Purpose } from '../api'
import { AuthShell } from '../layout/auth'
import { useSession } from '../session'
import { Check, ErrorText, Field, PasswordField, useErrorText, useLanguage, useOnMount } from '../ui'

export default function Register() {
  const { t } = useTranslation()
  const language = useLanguage()
  const errorText = useErrorText()
  const navigate = useNavigate()
  const { enter } = useSession()

  // Тексты согласий: undefined — ещё не загружены
  const [texts, setTexts] = useState<ConsentText[]>()
  const [textsError, setTextsError] = useState<string>()
  const [inviteCode, setInviteCode] = useState('')
  const [phone, setPhone] = useState('')
  const [password, setPassword] = useState('')
  const [forRelative, setForRelative] = useState(false)
  const [adult, setAdult] = useState(false)
  const [notMarried, setNotMarried] = useState(false)
  const [consents, setConsents] = useState<Purpose[]>([])
  const [error, setError] = useState<string>()
  const [busy, setBusy] = useState(false)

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

  async function submit(event: FormEvent) {
    event.preventDefault()
    setBusy(true)
    setError(undefined)
    try {
      const body = { inviteCode, phone, password, forRelative, adult, notMarried, consents }
      // Регистрация сразу открывает вход, и кто вошёл, сервер говорит в том же ответе
      await enter(await api.post<Me>('/api/v1/auth/register', body))
      navigate('/cabinet')
    } catch (e) {
      setError(errorText(e))
    } finally {
      setBusy(false)
    }
  }

  return (
    <AuthShell title={t('register.title')} lead={t('auth.registerLead')} quote={t('auth.artRegister')}>
      <form onSubmit={submit}>
        <Field
          label={t('register.inviteCode')}
          hint={t('register.inviteHint')}
          name="inviteCode"
          value={inviteCode}
          onChange={(e) => setInviteCode(e.target.value)}
          autoCapitalize="characters"
          autoComplete="off"
          required
        />
        <Field
          label={t('common.phone')}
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
          {t('register.submit')}
        </button>
      </form>
      <p className="note">
        {t('register.haveAccount')} <Link to="/login">{t('home.login')}</Link>
      </p>
    </AuthShell>
  )
}
