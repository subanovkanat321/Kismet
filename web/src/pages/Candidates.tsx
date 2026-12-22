import { useCallback, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'
import { api, type CandidatesView, type ProfileView } from '../api'
import { CandidateFacts, MatchBlock, ReportForm, useQuestionTexts } from '../match'
import { ErrorText, useDateText, useErrorText, useOnMount } from '../ui'

interface Pending {
  pending: { profileNumber: number; expiresAt: string }[]
  limit: number
}

/** Пять кандидатов: без имени и фото. Ответ «не подходит» второй стороне не виден. */
export default function Candidates() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [view, setView] = useState<CandidatesView>()
  const [error, setError] = useState<string>()

  const load = useCallback(async () => {
    try {
      setView(await api.get<CandidatesView>('/api/v1/candidates'))
    } catch (e) {
      setError(errorText(e))
    }
  }, [errorText])

  useOnMount(() => void load())

  if (!view) return error ? <ErrorText>{error}</ErrorText> : <p>{t('common.loading')}</p>

  return (
    <>
      <h2>{t('match.title')}</h2>
      {view.state === 'NOT_APPROVED' && <p className="note">{t('match.notApproved')}</p>}
      {view.state === 'HIDDEN' && <p className="note">{t('match.hidden')}</p>}
      {view.state === 'WAITING' && <p className="note">{t('match.waiting', view.gate)}</p>}
      {view.state === 'READY' && <Ready view={view} reload={load} />}
      <p>
        <Link to="/cabinet">{t('nav.cabinet')}</Link>
      </p>
    </>
  )
}

function Ready({ view, reload }: { view: CandidatesView; reload: () => Promise<void> }) {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const dateText = useDateText()
  const [myProfile, setMyProfile] = useState<number>()
  const [pending, setPending] = useState<Pending>()
  const [reporting, setReporting] = useState<number>()
  const [message, setMessage] = useState<string>()
  const [error, setError] = useState<string>()

  const loadPending = useCallback(() => {
    api
      .get<Pending>('/api/v1/interests')
      .then(setPending)
      .catch(() => undefined)
  }, [])

  useOnMount(() => {
    loadPending()
    api
      .get<ProfileView[]>('/api/v1/profiles')
      .then((profiles) => setMyProfile(profiles[0]?.id))
      .catch(() => undefined)
  })

  async function answer(number: number, interested: boolean) {
    setError(undefined)
    setMessage(undefined)
    try {
      const result = await api.post<{ mutual: boolean } | undefined>(
        `/api/v1/candidates/${number}/${interested ? 'interest' : 'decline'}`,
      )
      if (interested) setMessage(result?.mutual ? t('match.mutual') : t('match.interestSent'))
      await reload()
      loadPending()
    } catch (e) {
      setError(errorText(e))
    }
  }

  return (
    <>
      <p className="note">{t('match.lead')}</p>
      <p className="note">{t('match.percentNote')}</p>
      {message && (
        <p className="ok">
          {message} <Link to="/pairs">{t('nav.pairs')}</Link>
        </p>
      )}
      <ErrorText>{error}</ErrorText>
      {view.candidates.length === 0 && <p>{t('match.empty')}</p>}
      {view.candidates.map(({ profile, match }) => (
        <article className="card" key={profile.number}>
          <h3>{t('match.number', { id: profile.number })}</h3>
          <CandidateFacts profile={profile} />
          {/* key: тексты вопросов загружаются, когда станет известен номер своей анкеты */}
          <MatchTopics key={myProfile ?? 0} match={match} myProfile={myProfile} />
          {reporting === profile.number ? (
            <ReportForm
              profileNumber={profile.number}
              onCancel={() => setReporting(undefined)}
              onDone={() => {
                setReporting(undefined)
                setMessage(t('report.sent'))
                void reload()
              }}
            />
          ) : (
            <>
              <span className="actions">
                <button className="button" type="button" onClick={() => void answer(profile.number, true)}>
                  {t('match.interest')}
                </button>
                <button className="button small" type="button" onClick={() => void answer(profile.number, false)}>
                  {t('match.decline')}
                </button>
                <button className="button small" type="button" onClick={() => setReporting(profile.number)}>
                  {t('pairs.report')}
                </button>
              </span>
              <small>{t('match.declineNote')}</small>
            </>
          )}
        </article>
      ))}
      {pending && pending.pending.length > 0 && (
        <section>
          <h3>{t('match.pendingTitle')}</h3>
          <p className="note">{t('match.pendingLead', { limit: pending.limit })}</p>
          <ul className="list">
            {pending.pending.map((item) => (
              <li key={item.profileNumber}>{t('match.pendingItem', { id: item.profileNumber, date: dateText(item.expiresAt) })}</li>
            ))}
          </ul>
        </section>
      )}
    </>
  )
}

export function MatchTopics({ match, myProfile }: { match: CandidatesView['candidates'][number]['match']; myProfile?: number }) {
  const questionText = useQuestionTexts(myProfile)
  return <MatchBlock match={match} questionText={questionText} />
}
