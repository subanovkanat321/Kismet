import { useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { KeyRound, TriangleAlert } from 'lucide-react'
import { api } from '../api'
import { ErrorText, Field, PageHead, useErrorText } from '../ui'
import { CopyButton } from './parts'

/** Выдача кода для смены забытого пароля. Код менеджер называет человеку по телефону. */
export default function PasswordReset() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [phone, setPhone] = useState('')
  const [code, setCode] = useState<string>()
  const [error, setError] = useState<string>()
  const [busy, setBusy] = useState(false)

  async function issue(event: FormEvent) {
    event.preventDefault()
    setError(undefined)
    setCode(undefined)
    setBusy(true)
    try {
      setCode((await api.post<{ code: string }>('/api/admin/v1/password-resets', { phone })).code)
      setPhone('')
    } catch (e) {
      setError(errorText(e))
    } finally {
      setBusy(false)
    }
  }

  return (
    <>
      <PageHead title={t('tools.reset')} />
      <div className="panels">
        <form className="card stack" onSubmit={(event) => void issue(event)}>
          <p className="callout warn">
            <TriangleAlert aria-hidden="true" />
            <span>{t('adm.reset.lead')}</span>
          </p>
          <Field label={t('tools.resetPhone')} name="resetPhone" type="tel" autoComplete="off" required value={phone} onChange={(e) => setPhone(e.target.value)} />
          <ErrorText>{error}</ErrorText>
          <button className="button primary" type="submit" disabled={busy}>
            <KeyRound aria-hidden="true" />
            {t('tools.resetIssue')}
          </button>
        </form>
        {code && (
          <section className="card stack" role="status" aria-labelledby="reset-code-title">
            <h2 className="section-title" id="reset-code-title">
              {t('adm.reset.codeTitle')}
            </h2>
            <p className="secret">
              <code>{code}</code>
              <CopyButton text={code} />
            </p>
            <p className="note">{t('tools.resetCode', { code })}</p>
          </section>
        )}
      </div>
    </>
  )
}
