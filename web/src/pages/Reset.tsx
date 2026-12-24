import { useId, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useSearchParams } from 'react-router-dom'
import { api } from '../api'
import { CodeField, ResendButton, useLetter } from '../emailCode'
import { AuthShell } from '../layout/auth'
import { useScreen } from '../layout/site'
import { ErrorText, Field, OkText, PasswordField, useBusy, useErrorText, useLanguage } from '../ui'

/**
 * Забытый пароль. Человек называет почту, на неё приходит письмо с кодом; с кодом он задаёт
 * новый пароль и после этого входит сам — смена пароля вход не открывает.
 *
 * Страница одна и для участников, и для менеджеров. Из панели на неё ведёт ссылка «?from=admin»:
 * тогда пароль нужен длиннее, а обратные ссылки ведут в панель.
 */
export default function Reset() {
  const { t } = useTranslation()
  const language = useLanguage()
  const errorText = useErrorText()
  const [params] = useSearchParams()
  const staff = params.get('from') === 'admin'
  const signIn = staff ? '/admin' : '/login'
  const sentId = useId()
  const [email, setEmail] = useState('')
  const [newPassword, setNewPassword] = useState('')
  const [step, setStep] = useState<'email' | 'code' | 'done'>('email')
  const [error, setError] = useState<string>()
  const [busy, run] = useBusy()
  const letter = useLetter(() => api.post('/api/v1/auth/reset/code', { email, language }))

  useScreen(step)

  function requestCode(event: FormEvent) {
    event.preventDefault()
    void run(async () => {
      setError(undefined)
      const failed = await letter.ask()
      setError(failed)
      if (!failed) setStep('code')
    })
  }

  function submit(event: FormEvent) {
    event.preventDefault()
    void run(async () => {
      setError(undefined)
      try {
        await api.post('/api/v1/auth/reset', { email, code: letter.code, newPassword })
        setStep('done')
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

  if (step === 'done') {
    return (
      <AuthShell title={t('reset.title')} quote={t('auth.artReset')}>
        <OkText>{t('reset.done')}</OkText>
        <Link className="button primary large wide" to={signIn}>
          {t('home.login')}
        </Link>
      </AuthShell>
    )
  }

  if (step === 'code') {
    return (
      <AuthShell title={t('reset.title')} quote={t('auth.artReset')}>
        {/* «Если зарегистрирован»: сервер отвечает одинаково для адреса с аккаунтом и без, и мы не знаем, ушло ли письмо */}
        <p className="ok" role="status" id={sentId}>
          {t(`reset.${letter.notice}`, { email: email.trim() })}
        </p>
        <form onSubmit={submit}>
          <CodeField value={letter.code} onChange={(e) => letter.setCode(e.target.value)} aria-describedby={sentId} autoFocus />
          <PasswordField
            label={t('reset.newPassword')}
            hint={staff ? t('admin.managerPasswordHint') : t('register.passwordHint')}
            name="newPassword"
            autoComplete="new-password"
            minLength={staff ? 10 : 8}
            maxLength={72}
            required
            value={newPassword}
            onChange={(e) => setNewPassword(e.target.value)}
          />
          <ErrorText>{error}</ErrorText>
          <button className="button primary large wide" type="submit" disabled={busy}>
            {t('reset.submit')}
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
        </div>
      </AuthShell>
    )
  }

  return (
    <AuthShell title={t('reset.title')} lead={t('reset.lead')} quote={t('auth.artReset')}>
      <form onSubmit={requestCode}>
        <Field
          label={t('common.email')}
          name="email"
          type="email"
          inputMode="email"
          autoComplete="username"
          autoCapitalize="none"
          spellCheck={false}
          required
          value={email}
          onChange={(e) => setEmail(e.target.value)}
        />
        <ErrorText>{error}</ErrorText>
        <button className="button primary large wide" type="submit" disabled={busy}>
          {t('emailCode.get')}
        </button>
      </form>
      <p className="note">
        <Link to={signIn}>{t('home.login')}</Link>
      </p>
    </AuthShell>
  )
}
