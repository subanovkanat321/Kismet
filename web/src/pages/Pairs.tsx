import { useCallback, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Ban, CircleStop, Flag, HeartCrack, HeartHandshake, Phone, ShieldAlert } from 'lucide-react'
import { api, type PairStage, type PairView, type ProfileView } from '../api'
import { CandidateFacts, MatchBlock, PersonHead, ReportForm, useQuestionTexts } from '../match'
import { phoneText } from '../text'
import { Empty, ErrorText, Loading, OkText, PageHead, useConfirm, useErrorText, useOnMount } from '../ui'

// Сколько шагов пути пройдено на каждой стадии: интерес → звонок менеджера → телефон открыт
const stepsDone: Record<PairStage, number> = { CALLING: 1, PAUSED: 1, ESCALATED: 1, INTRODUCED: 3, ENGAGED: 3, CLOSED: 0 }
const stageTone: Record<PairStage, string> = {
  CALLING: 'deep',
  PAUSED: 'warn',
  ESCALATED: 'warn',
  INTRODUCED: 'ok',
  ENGAGED: 'ok',
  CLOSED: '',
}

interface Question {
  title: string
  text: string
  confirmLabel: string
}

/** Пары человека. Что показать, решает сервер по стадии пары: здесь нет ни одной проверки «можно ли». */
export default function Pairs() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const confirm = useConfirm()
  const [pairs, setPairs] = useState<PairView[]>()
  const [myProfile, setMyProfile] = useState<number>()
  const [reporting, setReporting] = useState<number>()
  const [message, setMessage] = useState<string>()
  const [error, setError] = useState<string>()
  // Тексты вопросов — один запрос на всю страницу; каждая пара берёт из него свои темы
  const questionText = useQuestionTexts(myProfile)

  const load = useCallback(async () => {
    try {
      setPairs((await api.get<PairView[]>('/api/v1/pairs')) ?? [])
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

  async function act(url: string, body?: unknown, question?: Question, done?: string) {
    if (question && !(await confirm({ ...question, danger: true }))) return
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

  const steps = ['interest', 'call', 'phone'] as const

  return (
    <>
      <PageHead title={t('pairs.title')} />
      {!pairs && (error ? <ErrorText>{error}</ErrorText> : <Loading />)}
      {pairs && (
        <div className="stack loose">
          <OkText>{message}</OkText>
          <ErrorText>{error}</ErrorText>
          {pairs.length === 0 && <Empty icon={<HeartHandshake />}>{t('pairs.empty')}</Empty>}
          {pairs.map((pair) => (
            <article className={`card person ${pair.stage === 'CLOSED' ? 'closed' : ''}`} key={pair.id}>
              <PersonHead
                title={pair.other?.name ?? t('match.number', { id: pair.otherNumber })}
                profile={pair.other?.general}
                percent={pair.match?.percent}
              >
                {pair.other?.name && <p className="note">{t('match.number', { id: pair.otherNumber })}</p>}
                <span className={`badge ${stageTone[pair.stage]}`}>{t(`app.stage.${pair.stage}`)}</span>
              </PersonHead>

              {pair.stage !== 'CLOSED' && (
                <ol className="steps" aria-label={t('pairs.with', { id: pair.otherNumber })}>
                  {steps.map((step, index) => (
                    <li
                      key={step}
                      className={index < stepsDone[pair.stage] ? 'done' : index === stepsDone[pair.stage] ? 'current' : undefined}
                    >
                      {t(`app.pairSteps.${step}`)}
                    </li>
                  ))}
                </ol>
              )}
              <p className={pair.stage === 'INTRODUCED' || pair.stage === 'ENGAGED' ? 'ok' : 'callout'}>{t(`pairs.stage.${pair.stage}`)}</p>

              {pair.phone && (
                <div className="phone-box">
                  <div>
                    <span className="field-label">{t('pairs.phone')}</span>
                    <a className="phone-number" href={`tel:${pair.phone}`}>
                      {phoneText(pair.phone)}
                    </a>
                  </div>
                  <a className="button primary" href={`tel:${pair.phone}`}>
                    <Phone />
                    {t('app.call')}
                  </a>
                  {pair.companionPhone && (
                    <div className="companion">
                      <span className="field-label">{t('pairs.companion')}</span>
                      <a href={`tel:${pair.companionPhone}`}>{phoneText(pair.companionPhone)}</a>
                    </div>
                  )}
                </div>
              )}
              {pair.phone && (
                <p className="callout accent">
                  <ShieldAlert aria-hidden="true" />
                  <span>{t('pairs.safety')}</span>
                </p>
              )}

              {pair.askMet && (
                <div className="report">
                  <h3>{t('pairs.askMet')}</h3>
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
                  <small className="note">{t('pairs.metNote')}</small>
                </div>
              )}

              {pair.photoIds.length > 0 && (
                <div className="photo-grid">
                  {pair.photoIds.map((id, index) => (
                    <figure key={id}>
                      <img src={`/api/v1/photos/${id}`} alt={t('app.otherPhotoAlt', { id: pair.otherNumber, n: index + 1 })} />
                    </figure>
                  ))}
                </div>
              )}
              {pair.other && <CandidateFacts profile={pair.other.general} paired={pair.other} />}
              {pair.match && <MatchBlock match={pair.match} questionText={questionText} />}

              {/* После сватовства анкеты скрыты. Не состоялось — человек сам закрывает пару и возвращается в подбор */}
              {pair.stage === 'ENGAGED' && (
                <div className="person-actions">
                  <small className="note">{t('pairs.endedHint')}</small>
                  <div className="actions">
                    <button
                      className="button small"
                      type="button"
                      onClick={() =>
                        void act(
                          `/api/v1/pairs/${pair.id}/stop`,
                          undefined,
                          { title: t('pairs.endedTitle'), text: t('pairs.endedText'), confirmLabel: t('pairs.ended') },
                          t('pairs.endedDone'),
                        )
                      }
                    >
                      <HeartCrack />
                      {t('pairs.ended')}
                    </button>
                  </div>
                </div>
              )}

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
                  <div className="actions person-actions">
                    <button
                      className="button small"
                      type="button"
                      onClick={() =>
                        void act(`/api/v1/pairs/${pair.id}/stop`, undefined, {
                          title: t('app.stopTitle'),
                          text: t('app.stopText'),
                          confirmLabel: t('pairs.stop'),
                        })
                      }
                    >
                      <CircleStop />
                      {t('pairs.stop')}
                    </button>
                    <button
                      className="button small"
                      type="button"
                      onClick={() =>
                        void act(`/api/v1/blocks/${pair.otherNumber}`, undefined, {
                          title: t('app.blockTitle'),
                          text: t('app.blockText'),
                          confirmLabel: t('pairs.block'),
                        })
                      }
                    >
                      <Ban />
                      {t('pairs.block')}
                    </button>
                    <button className="button quiet small" type="button" onClick={() => setReporting(pair.id)}>
                      <Flag />
                      {t('pairs.report')}
                    </button>
                  </div>
                ))}
            </article>
          ))}
        </div>
      )}
    </>
  )
}
