import { useId, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'
import { api, ApiError, type Sex } from '../api'
import { AuthShell } from '../layout/auth'
import { useScreen } from '../layout/site'
import { Check, ErrorText, Field, useBusy, useErrorText } from '../ui'

/**
 * Заявка на приглашение. Зарегистрироваться можно только по коду, а взять его раньше было негде:
 * страница регистрации кончалась тупиком. Здесь человек оставляет имя и телефон; заявку видит
 * менеджер, связывается с ним и выдаёт код. Аккаунт при этом не создаётся.
 */
export default function Invite() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const whoHint = useId()
  const [name, setName] = useState('')
  const [phone, setPhone] = useState('')
  const [sex, setSex] = useState<Sex>()
  const [consent, setConsent] = useState(false)
  // Поле-ловушка. Человек его не видит и не заполняет; программа, которая рассылает мусор и
  // заполняет все поля подряд, впишет в него что-нибудь — такую заявку сервер молча не сохранит
  const [trap, setTrap] = useState('')
  const [sent, setSent] = useState(false)
  const [error, setError] = useState<string>()
  const [busy, run] = useBusy()

  useScreen(sent ? 'sent' : 'form')

  function submit(event: FormEvent) {
    event.preventDefault()
    void run(async () => {
      setError(undefined)
      try {
        await api.post('/api/v1/invite-requests', { name, phone, sex, consent, website: trap })
        setSent(true)
      } catch (e) {
        // «Нужно согласие» в общем словаре сказано про регистрацию, а здесь речь о заявке
        setError(e instanceof ApiError && e.code === 'consent.required' ? t('inviteRequest.consentNeeded') : errorText(e))
      }
    })
  }

  if (sent) {
    return (
      <AuthShell title={t('inviteRequest.sentTitle')} quote={t('auth.artInvite')}>
        <p className="ok" role="status">
          {t('inviteRequest.sent', { phone: phone.trim() })}
        </p>
        <ul className="plain-list">
          {[1, 2].map((n) => (
            <li key={n}>{t(`inviteRequest.next.${n}`)}</li>
          ))}
        </ul>
        <div className="stack tight">
          <Link className="button primary large wide" to="/">
            {t('inviteRequest.home')}
          </Link>
          {/* Номер с ошибкой — менеджер не дозвонится. Форма остаётся заполненной: поправить и отправить снова */}
          <button className="button quiet wide" type="button" onClick={() => setSent(false)}>
            {t('inviteRequest.again')}
          </button>
        </div>
      </AuthShell>
    )
  }

  return (
    <AuthShell title={t('inviteRequest.title')} lead={t('inviteRequest.lead')} quote={t('auth.artInvite')}>
      <form onSubmit={submit}>
        <Field
          label={t('inviteRequest.name')}
          hint={t('inviteRequest.nameHint')}
          name="name"
          value={name}
          onChange={(e) => setName(e.target.value)}
          autoComplete="given-name"
          maxLength={40}
          required
        />
        <Field
          label={t('common.phone')}
          hint={t('inviteRequest.phoneHint')}
          name="phone"
          type="tel"
          placeholder="0700 123 456"
          value={phone}
          onChange={(e) => setPhone(e.target.value)}
          autoComplete="tel"
          maxLength={40}
          required
        />
        <fieldset aria-describedby={whoHint}>
          <legend>{t('inviteRequest.who')}</legend>
          <div className="chips">
            {(['FEMALE', 'MALE'] as const).map((value) => (
              <label className="chip" key={value}>
                <input type="radio" name="sex" checked={sex === value} onChange={() => setSex(value)} required />
                <span>{t(`inviteRequest.${value}`)}</span>
              </label>
            ))}
          </div>
          <small id={whoHint}>{t('inviteRequest.whoHint')}</small>
        </fieldset>
        {/* Ловушка: убрана с экрана, из порядка Tab и от программ чтения с экрана. Имя «comment» —
            такие поля мусорные программы заполняют охотно, а браузер сам в него ничего не подставит */}
        <div className="trap" aria-hidden="true">
          <label>
            Comment
            <input name="comment" value={trap} onChange={(e) => setTrap(e.target.value)} tabIndex={-1} autoComplete="off" />
          </label>
        </div>
        <fieldset className="callout accent consent-box">
          <legend className="visually-hidden">{t('register.consent')}</legend>
          <Check label={t('inviteRequest.consent')} checked={consent} onChange={(e) => setConsent(e.target.checked)} required />
        </fieldset>
        <ErrorText>{error}</ErrorText>
        <button className="button primary large wide" type="submit" disabled={busy}>
          {t('inviteRequest.submit')}
        </button>
      </form>
      <p className="note">
        {t('inviteRequest.haveCode')} <Link to="/register">{t('home.register')}</Link>
      </p>
    </AuthShell>
  )
}
