import { useCallback, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'
import { api, type PairView, type ProfileView } from '../api'
import { CandidateFacts, ReportForm } from '../match'
import { ErrorText, useErrorText, useOnMount } from '../ui'
import { MatchTopics } from './Candidates'

/** Пары человека. Что показать, решает сервер по стадии пары: здесь нет ни одной проверки «можно ли». */
export default function Pairs() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [pairs, setPairs] = useState<PairView[]>()
  const [myProfile, setMyProfile] = useState<number>()
  const [reporting, setReporting] = useState<number>()
  const [message, setMessage] = useState<string>()
  const [error, setError] = useState<string>()

  const load = useCallback(async () => {
    try {
      setPairs(await api.get<PairView[]>('/api/v1/pairs'))
    } catch (e) {
      setError(errorText(e))
    }
  }, [errorText])

  useOnMount(() => {
    void load()
    api
      .get<ProfileView[]>('/api/v1/profiles')
      .then((profiles) => setMyProfile(profiles[0]?.id))
      .catch(() => undefined)
  })

  async function act(url: string, body?: unknown, confirmText?: string, done?: string) {
    if (confirmText && !window.confirm(confirmText)) return
    setError(undefined)
    setMessage(undefined)
    try {
      await api.post(url, body)
      setMessage(done)
      await load()
    } catch (e) {
      setError(errorText(e))
    }
  }

  if (!pairs) return error ? <ErrorText>{error}</ErrorText> : <p>{t('common.loading')}</p>

  return (
    <>
      <h2>{t('pairs.title')}</h2>
      {message && <p className="ok">{message}</p>}
      <ErrorText>{error}</ErrorText>
      {pairs.length === 0 && <p className="note">{t('pairs.empty')}</p>}
      {pairs.map((pair) => (
        <article className="card" key={pair.id}>
          <h3>{t('pairs.with', { id: pair.otherNumber })}</h3>
          <p className={pair.stage === 'INTRODUCED' || pair.stage === 'ENGAGED' ? 'ok' : 'note'}>{t(`pairs.stage.${pair.stage}`)}</p>
          {pair.phone && (
            <dl className="facts">
              <div>
                <dt>{t('pairs.phone')}</dt>
                <dd>
                  <a href={`tel:${pair.phone}`}>{pair.phone}</a>
                </dd>
              </div>
              {pair.companionPhone && (
                <div>
                  <dt>{t('pairs.companion')}</dt>
                  <dd>
                    <a href={`tel:${pair.companionPhone}`}>{pair.companionPhone}</a>
                  </dd>
                </div>
              )}
            </dl>
          )}
          {pair.phone && <p className="note">{t('pairs.safety')}</p>}
          {pair.askMet && (
            <div className="report">
              <h4>{t('pairs.askMet')}</h4>
              <span className="actions">
                {(['YES', 'NOT_YET', 'NO'] as const).map((answer) => (
                  <button
                    key={answer}
                    className="button small"
                    type="button"
                    onClick={() => void act(`/api/v1/pairs/${pair.id}/met`, { answer }, undefined, t('pairs.metSaved'))}
                  >
                    {t(`pairs.met.${answer}`)}
                  </button>
                ))}
              </span>
              <small>{t('pairs.metNote')}</small>
            </div>
          )}
          {pair.photoIds.length > 0 && (
            <div className="photos">
              {pair.photoIds.map((id) => (
                <figure key={id}>
                  <img src={`/api/v1/photos/${id}`} alt="" />
                </figure>
              ))}
            </div>
          )}
          {pair.other && <CandidateFacts profile={pair.other.general} paired={pair.other} />}
          {pair.match && <MatchTopics key={myProfile ?? 0} match={pair.match} myProfile={myProfile} />}
          {pair.other &&
            (reporting === pair.id ? (
              <ReportForm
                profileNumber={pair.otherNumber}
                onCancel={() => setReporting(undefined)}
                onDone={() => {
                  setReporting(undefined)
                  setMessage(t('report.sent'))
                  void load()
                }}
              />
            ) : (
              <span className="actions">
                <button
                  className="button small"
                  type="button"
                  onClick={() => void act(`/api/v1/pairs/${pair.id}/stop`, undefined, t('pairs.stopConfirm'))}
                >
                  {t('pairs.stop')}
                </button>
                <button
                  className="button small"
                  type="button"
                  onClick={() => void act(`/api/v1/blocks/${pair.otherNumber}`, undefined, t('pairs.blockConfirm'))}
                >
                  {t('pairs.block')}
                </button>
                <button className="button small" type="button" onClick={() => setReporting(pair.id)}>
                  {t('pairs.report')}
                </button>
              </span>
            ))}
        </article>
      ))}
      <p>
        <Link to="/cabinet">{t('nav.cabinet')}</Link>
      </p>
    </>
  )
}
