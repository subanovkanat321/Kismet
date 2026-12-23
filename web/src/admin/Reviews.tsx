import { useCallback, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'
import { ClipboardCheck, Link2, UserRoundCheck } from 'lucide-react'
import { api, type Sex } from '../api'
import { phoneText } from '../text'
import { Empty, ErrorText, Loading, PageHead, useDateText, useErrorText, useOnMount, useProfileTexts } from '../ui'
import { CopyButton, Due } from './parts'

interface QueueItem {
  id: number
  sex: Sex
  dueAt: string
  overdue: boolean
}

interface Awaiting {
  id: number
  sex: Sex | null
  at: string
}

/** Очередь анкет на проверку и анкеты от родственников, которые человек ещё не принял. */
export default function Reviews() {
  const { t } = useTranslation()
  const texts = useProfileTexts()
  const errorText = useErrorText()
  const dateText = useDateText()
  const [queue, setQueue] = useState<QueueItem[]>()
  const [claims, setClaims] = useState<Awaiting[]>([])
  const [link, setLink] = useState<{ id: number; path: string; phone: string; phoneKnown: boolean }>()
  const [error, setError] = useState<string>()

  const load = useCallback(async () => {
    try {
      const [reviews, awaiting] = await Promise.all([
        api.get<QueueItem[]>('/api/admin/v1/reviews'),
        api.get<Awaiting[]>('/api/admin/v1/claims'),
      ])
      setQueue(reviews)
      setClaims(awaiting)
    } catch (e) {
      setError(errorText(e))
    }
  }, [errorText])

  useOnMount(() => void load())

  async function claimLink(id: number) {
    setError(undefined)
    try {
      setLink({
        id,
        ...(await api.post<{ path: string; phone: string; phoneKnown: boolean }>(`/api/admin/v1/profiles/${id}/claim-link`)),
      })
    } catch (e) {
      setError(errorText(e))
    }
  }

  return (
    <>
      <PageHead title={t('review.title')} lead={t('adm.reviews.lead')} />
      <div className="stack loose">
        <ErrorText>{error}</ErrorText>
        {!queue && !error && <Loading />}
        {queue?.length === 0 && <Empty icon={<ClipboardCheck />}>{t('review.empty')}</Empty>}
        {queue && queue.length > 0 && (
          <ul className="tasks">
            {queue.map((item) => (
              <li key={item.id} className={item.overdue ? 'overdue' : undefined}>
                <span className="icon-badge deep">
                  <ClipboardCheck aria-hidden="true" />
                </span>
                <div>
                  <strong>
                    {t('profile.number', { id: item.id })} · {texts.options.sex[item.sex]}
                  </strong>
                  <Due at={item.dueAt} overdue={item.overdue} />
                </div>
                <Link className="button small deep" to={`/admin/reviews/${item.id}`}>
                  {t('review.open')}
                </Link>
              </li>
            ))}
          </ul>
        )}

        <section className="stack" aria-labelledby="claims-title">
          <h2 className="section-title" id="claims-title">
            <UserRoundCheck aria-hidden="true" />
            {t('review.claims')}
          </h2>
          <p className="note">{t('adm.reviews.claimsLead')}</p>
          {claims.length === 0 && <p className="note">{t('review.claimsEmpty')}</p>}
          {claims.length > 0 && (
            <ul className="tasks">
              {claims.map((item) => (
                <li key={item.id}>
                  <span className="icon-badge accent">
                    <UserRoundCheck aria-hidden="true" />
                  </span>
                  <div>
                    <strong>{t('profile.number', { id: item.id })}</strong>
                    <span className="badge">{t('review.claimUntil', { date: dateText(item.at) })}</span>
                  </div>
                  <button className="button small" type="button" onClick={() => void claimLink(item.id)}>
                    <Link2 aria-hidden="true" />
                    {t('review.claimLink')}
                  </button>
                  {link?.id === item.id && link.phoneKnown && <p className="task-more callout warn">{t('review.claimKnown')}</p>}
                  {link?.id === item.id && (
                    <p className="task-more callout accent">
                      <span>
                        {t('review.claimSend', { phone: phoneText(link.phone) })} <code>{window.location.origin + link.path}</code>
                      </span>
                      <CopyButton text={window.location.origin + link.path} />
                    </p>
                  )}
                </li>
              ))}
            </ul>
          )}
        </section>
      </div>
    </>
  )
}
