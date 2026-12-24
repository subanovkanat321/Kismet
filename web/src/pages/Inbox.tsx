import { useCallback, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { Bell, ClipboardCheck, Flag, HeartHandshake, KeyRound, Scale, ShieldAlert, type LucideIcon } from 'lucide-react'
import { api, type Penalty } from '../api'
import { messages } from '../i18n'
import { useApp } from '../layout/app'
import { Empty, ErrorText, Loading, PageHead, useBusy, useDateText, useErrorText, useLanguage, useOnMount } from '../ui'

interface Inbox {
  unread: number
  items: { id: number; code: string; subject: number | null; createdAt: string; read: boolean }[]
}

// Значок сообщения — по первой части его кода («pair.created» → пара)
const icons: Record<string, [LucideIcon, string]> = {
  profile: [ClipboardCheck, 'deep'],
  pair: [HeartHandshake, ''],
  report: [Flag, 'accent'],
  penalty: [ShieldAlert, ''],
  appeal: [Scale, 'deep'],
  password: [KeyRound, 'accent'],
}
const penaltyTone = { WARNING: 'warn', RESTRICTION: 'warn', BAN: 'danger' } as const

/** Сообщения сервиса и меры. В сообщении с сервера только код — текст берём из словаря. */
export default function InboxPage() {
  const { t } = useTranslation()
  const language = useLanguage()
  const errorText = useErrorText()
  const dateText = useDateText()
  const app = useApp()
  const [inbox, setInbox] = useState<Inbox>()
  // Что было непрочитанным, когда человек открыл страницу. Сервер сразу помечает сообщения
  // прочитанными, но отметка «новое» должна остаться на экране, пока человек здесь.
  const [fresh, setFresh] = useState<ReadonlySet<number>>(new Set())
  const [penalties, setPenalties] = useState<Penalty[]>([])
  const [appealing, setAppealing] = useState<number>()
  const [text, setText] = useState('')
  const [error, setError] = useState<string>()
  const [busy, run] = useBusy()
  // Ключи с точками («pair.created») читаем прямо из словаря: t() принял бы точку за вложенность
  const codes: Record<string, string> = messages(language).inbox.codes

  const load = useCallback(async () => {
    try {
      const [messages, measures] = await Promise.all([
        api.get<Inbox>('/api/v1/notifications'),
        api.get<Penalty[]>('/api/v1/penalties'),
      ])
      setInbox(messages)
      setFresh((seen) => new Set([...seen, ...messages.items.filter((item) => !item.read).map((item) => item.id)]))
      setPenalties(measures ?? [])
      if (messages.unread > 0) await api.post('/api/v1/notifications/read')
      // Список на экране, непрочитанного больше нет: число у слова «Сообщения» в меню убираем
      // сами, сервер не спрашиваем. И тогда, когда новых в списке не было: сообщения могли
      // прочитать с другого устройства, а меню ещё показывало бы прежнее число
      app?.clearUnread()
    } catch (e) {
      setError(errorText(e))
    }
  }, [errorText, app])

  useOnMount(() => void load())

  function appeal(event: FormEvent, id: number) {
    event.preventDefault()
    void run(async () => {
      setError(undefined)
      try {
        await api.post(`/api/v1/penalties/${id}/appeal`, { text })
        setAppealing(undefined)
        setText('')
        await load()
      } catch (e) {
        setError(errorText(e))
      }
    })
  }

  return (
    <>
      <PageHead title={t('inbox.title')} />
      {!inbox && (error ? <ErrorText>{error}</ErrorText> : <Loading />)}
      {inbox && (
        <div className="stack loose">
          {inbox.items.length === 0 ? (
            <Empty icon={<Bell />}>{t('inbox.empty')}</Empty>
          ) : (
            <ul className="rows card">
              {inbox.items.map((item) => {
                const [Icon, tone] = icons[item.code.split('.')[0]] ?? [Bell, 'accent']
                const unread = fresh.has(item.id)
                return (
                  <li key={item.id} className={unread ? 'unread' : undefined}>
                    <span className={`icon-badge ${tone}`}>
                      <Icon />
                    </span>
                    <span>
                      {codes[item.code] ?? t('inbox.unknown')}
                      {unread && <span className="badge count">{t('app.unread')}</span>}
                    </span>
                    <small>{dateText(item.createdAt, true)}</small>
                  </li>
                )
              })}
            </ul>
          )}

          {penalties.length > 0 && (
            <section className="stack">
              <h2 className="section-title">
                <ShieldAlert aria-hidden="true" />
                {t('inbox.penalties')}
              </h2>
              {penalties.map((penalty) => (
                <article className="card flat" key={penalty.id}>
                  <div className="row">
                    <span className={`badge ${penaltyTone[penalty.kind]}`}>{t(`inbox.kind.${penalty.kind}`)}</span>
                    {penalty.until && <small className="note">{t('inbox.until', { date: dateText(penalty.until, true) })}</small>}
                  </div>
                  <p>{t(`report.reasons.${penalty.reason}`, { defaultValue: penalty.reason })}</p>
                  {penalty.appealStatus ? (
                    <p className="callout">
                      <Scale aria-hidden="true" />
                      <span>{t(`inbox.appealStatus.${penalty.appealStatus}`)}</span>
                    </p>
                  ) : appealing === penalty.id ? (
                    <form onSubmit={(event) => appeal(event, penalty.id)}>
                      <label className="field">
                        <span>{t('inbox.appealText')}</span>
                        <textarea name="appeal" required maxLength={1000} value={text} onChange={(event) => setText(event.target.value)} />
                      </label>
                      <div className="actions">
                        <button className="button primary" type="submit" disabled={busy}>
                          {t('inbox.appealSend')}
                        </button>
                        <button className="button quiet" type="button" onClick={() => setAppealing(undefined)}>
                          {t('ui.cancel')}
                        </button>
                      </div>
                    </form>
                  ) : (
                    new Date(penalty.appealUntil) > new Date() && (
                      <div className="row">
                        <small className="note">{t('inbox.appealUntil', { date: dateText(penalty.appealUntil) })}</small>
                        <button className="button small" type="button" onClick={() => setAppealing(penalty.id)}>
                          <Scale />
                          {t('inbox.appeal')}
                        </button>
                      </div>
                    )
                  )}
                </article>
              ))}
            </section>
          )}
          <ErrorText>{error}</ErrorText>
        </div>
      )}
    </>
  )
}
