import { useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { api } from '../api'
import { ErrorText, Field, useErrorText, useOnMount } from '../ui'

/** Показатели сервиса (только числа) и выдача кода для смены забытого пароля. */
export default function Tools() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [metrics, setMetrics] = useState<Record<string, number>>()
  const [phone, setPhone] = useState('')
  const [code, setCode] = useState<string>()
  const [error, setError] = useState<string>()

  useOnMount(() => {
    api
      .get<Record<string, number>>('/api/admin/v1/metrics')
      .then(setMetrics)
      .catch(() => undefined)
  })

  async function issue(event: FormEvent) {
    event.preventDefault()
    setError(undefined)
    setCode(undefined)
    try {
      setCode((await api.post<{ code: string }>('/api/admin/v1/password-resets', { phone })).code)
      setPhone('')
    } catch (e) {
      setError(errorText(e))
    }
  }

  return (
    <section>
      {metrics && (
        <>
          <h3>{t('tools.metrics')}</h3>
          <dl className="facts">
            {Object.entries(metrics).map(([name, value]) => (
              <div key={name}>
                <dt>{t(`tools.metric.${name}`, { defaultValue: name })}</dt>
                <dd>{value}</dd>
              </div>
            ))}
          </dl>
        </>
      )}
      <h3>{t('tools.reset')}</h3>
      <p className="note">{t('tools.resetLead')}</p>
      <form onSubmit={(event) => void issue(event)}>
        <Field label={t('tools.resetPhone')} name="resetPhone" type="tel" required value={phone} onChange={(e) => setPhone(e.target.value)} />
        <button className="button small" type="submit">
          {t('tools.resetIssue')}
        </button>
      </form>
      {code && <p className="ok">{t('tools.resetCode', { code })}</p>}
      <ErrorText>{error}</ErrorText>
    </section>
  )
}
