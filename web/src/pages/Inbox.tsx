import { useCallback, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'
import { api, type Penalty } from '../api'
import { ky } from '../i18n/ky'
import { ru } from '../i18n/ru'
import { ErrorText, useDateText, useErrorText, useOnMount } from '../ui'

interface Inbox {
  unread: number
  items: { id: number; code: string; subject: number | null; createdAt: string; read: boolean }[]
}

/** Сообщения сервиса и меры. В сообщении с сервера только код — текст берём из словаря. */
export default function InboxPage() {
  const { t, i18n } = useTranslation()
  const errorText = useErrorText()
  const dateText = useDateText()
  const [inbox, setInbox] = useState<Inbox>()
  const [penalties, setPenalties] = useState<Penalty[]>([])
  const [appealing, setAppealing] = useState<number>()
  const [text, setText] = useState('')
  const [error, setError] = useState<string>()
  // Ключи с точками («pair.created») читаем прямо из словаря: t() принял бы точку за вложенность
  const codes: Record<string, string> = (i18n.language === 'ky' ? ky : ru).inbox.codes

  const load = useCallback(async () => {
    try {
      const [messages, measures] = await Promise.all([
        api.get<Inbox>('/api/v1/notifications'),
        api.get<Penalty[]>('/api/v1/penalties'),
      ])
      setInbox(messages)
      setPenalties(measures)
      if (messages.unread > 0) await api.post('/api/v1/notifications/read')
    } catch (e) {
      setError(errorText(e))
    }
  }, [errorText])

  useOnMount(() => void load())

  async function appeal(event: FormEvent, id: number) {
    event.preventDefault()
    setError(undefined)
    try {
      await api.post(`/api/v1/penalties/${id}/appeal`, { text })
      setAppealing(undefined)
      setText('')
      await load()
    } catch (e) {
      setError(errorText(e))
    }
  }

  if (!inbox) return error ? <ErrorText>{error}</ErrorText> : <p>{t('common.loading')}</p>

  return (
    <>
      <h2>{t('inbox.title')}</h2>
      {inbox.items.length === 0 && <p className="note">{t('inbox.empty')}</p>}
      <ul className="list">
        {inbox.items.map((item) => (
          <li key={item.id}>
            {item.read ? codes[item.code] ?? t('inbox.unknown') : <strong>{codes[item.code] ?? t('inbox.unknown')}</strong>}
            <small>{dateText(item.createdAt, true)}</small>
          </li>
        ))}
      </ul>
      {penalties.length > 0 && (
        <section>
          <h3>{t('inbox.penalties')}</h3>
          <ul className="list">
            {penalties.map((penalty) => (
              <li key={penalty.id}>
                <strong>{t(`inbox.kind.${penalty.kind}`)}</strong>
                <span>
                  {t(`report.reasons.${penalty.reason}`, { defaultValue: penalty.reason })}
                  {penalty.until ? ` · ${t('inbox.until', { date: dateText(penalty.until, true) })}` : ''}
                </span>
                {penalty.appealStatus ? (
                  <small>{t(`inbox.appealStatus.${penalty.appealStatus}`)}</small>
                ) : appealing === penalty.id ? (
                  <form onSubmit={(event) => void appeal(event, penalty.id)}>
                    <label className="field">
                      <span>{t('inbox.appealText')}</span>
                      <textarea name="appeal" required maxLength={1000} value={text} onChange={(event) => setText(event.target.value)} />
                    </label>
                    <button className="button small" type="submit">
                      {t('inbox.appealSend')}
                    </button>
                  </form>
                ) : (
                  new Date(penalty.appealUntil) > new Date() && (
                    <>
                      <small>{t('inbox.appealUntil', { date: dateText(penalty.appealUntil) })}</small>
                      <button className="button small" type="button" onClick={() => setAppealing(penalty.id)}>
                        {t('inbox.appeal')}
                      </button>
                    </>
                  )
                )}
              </li>
            ))}
          </ul>
        </section>
      )}
      <ErrorText>{error}</ErrorText>
      <p>
        <Link to="/cabinet">{t('nav.cabinet')}</Link>
      </p>
    </>
  )
}
