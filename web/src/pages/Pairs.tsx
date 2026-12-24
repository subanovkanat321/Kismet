import { useCallback, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { Ban, CircleStop, Flag, Gem, HeartCrack, HeartHandshake, LifeBuoy, Phone, ShieldAlert, Undo2 } from 'lucide-react'
import { api, type PairStage, type PairView, type ProfileView } from '../api'
import { CandidateFacts, MatchBlock, PersonHead, ReportForm, useQuestionTexts } from '../match'
import { phoneText } from '../text'
import { Empty, ErrorText, Field, Loading, OkText, PageHead, useBusy, useConfirm, useDateText, useErrorText, useOnMount } from '../ui'

// Сколько шагов пути пройдено на каждой стадии: взаимный интерес → согласие обоих → телефон открыт
const stepsDone: Record<PairStage, number> = { MUTUAL: 1, ESCALATED: 1, INTRODUCED: 3, ENGAGED: 3, CLOSED: 0 }
const stageTone: Record<PairStage, string> = {
  MUTUAL: 'deep',
  ESCALATED: 'warn',
  INTRODUCED: 'ok',
  ENGAGED: 'ok',
  CLOSED: '',
}
const steps = ['interest', 'agree', 'phone'] as const

interface Question {
  title: string
  text: string
  confirmLabel: string
  danger?: boolean
}

/** Что случилось в карточке пары после нажатия: «готово» или ошибка. */
interface Outcome {
  pair: number
  ok?: string
  error?: string
}

/**
 * Пары человека. Знакомятся двое сами: каждый нажимает «Обменяться телефонами», и номера открываются,
 * когда нажали оба. Что показать и что разрешить, решает сервер по стадии пары: здесь нет ни одной
 * проверки «можно ли».
 */
export default function Pairs() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const dateText = useDateText()
  const confirm = useConfirm()
  const [pairs, setPairs] = useState<PairView[]>()
  const [myProfile, setMyProfile] = useState<number>()
  const [reporting, setReporting] = useState<number>()
  const [asking, setAsking] = useState<number>()
  const [outcome, setOutcome] = useState<Outcome>()
  const [error, setError] = useState<string>()
  const [busy, run] = useBusy()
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

  /**
   * Действие в одной паре. Итог и ошибку показываем в её же карточке: на телефоне верх страницы
   * к этому времени уже не виден. Пока запрос идёт, кнопки выключены — второе нажатие ничего не
   * отправит. Пока открыто окно с вопросом, кнопки включены: после «Отмены» фокус возвращается на
   * ту, что открыла окно, а на выключенную кнопку он встать не может.
   */
  async function act(pair: number, send: () => Promise<unknown>, done?: string, question?: Question) {
    if (question && !(await confirm({ danger: true, ...question }))) return
    await run(async () => {
      setOutcome(undefined)
      try {
        await send()
        setOutcome(done ? { pair, ok: done } : undefined)
        await load()
      } catch (e) {
        setOutcome({ pair, error: errorText(e) })
      }
    })
  }

  const post = (pair: number, action: string, body?: unknown) => () => api.post(`/api/v1/pairs/${pair}/${action}`, body)
  const remove = (pair: number, action: string) => () => api.delete(`/api/v1/pairs/${pair}/${action}`)

  /** Пока двое решают, текст зависит от того, нажал ли человек кнопку сам. Про второго не говорим ничего. */
  const stageText = (pair: PairView) => t(`pairs.stage.${pair.stage === 'MUTUAL' && pair.agreed ? 'AGREED' : pair.stage}`)

  return (
    <>
      <PageHead title={t('pairs.title')} />
      {!pairs && (error ? <ErrorText>{error}</ErrorText> : <Loading />)}
      {pairs && (
        <div className="stack loose">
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
              <p className={pair.stage === 'INTRODUCED' || pair.stage === 'ENGAGED' ? 'ok' : 'callout'}>{stageText(pair)}</p>
              {pair.decideBy && <p className="note">{t('pairs.decideBy', { date: dateText(pair.decideBy) })}</p>}

              {pair.stage === 'MUTUAL' && (
                <Deciding
                  pair={pair}
                  busy={busy}
                  onAgree={(companionPhone) =>
                    void act(pair.id, post(pair.id, 'phones', { companionPhone }), undefined, {
                      title: t('pairs.agreeTitle'),
                      text: t('pairs.agreeText'),
                      confirmLabel: t('pairs.agree'),
                      danger: false,
                    })
                  }
                  onWithdraw={() => void act(pair.id, remove(pair.id, 'phones'), t('pairs.withdrawn'))}
                />
              )}
              {outcome?.pair === pair.id && (
                <>
                  <OkText>{outcome.ok}</OkText>
                  <ErrorText>{outcome.error}</ErrorText>
                </>
              )}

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
                        disabled={busy}
                        onClick={() => void act(pair.id, post(pair.id, 'met', { answer }), t('pairs.metSaved'))}
                      >
                        {t(`pairs.met.${answer}`)}
                      </button>
                    ))}
                  </span>
                  <small className="note">{t('pairs.metNote')}</small>
                </div>
              )}

              {pair.stage === 'INTRODUCED' && (
                <Engagement
                  pair={pair}
                  busy={busy}
                  onMark={() =>
                    void act(pair.id, post(pair.id, 'engaged'), undefined, {
                      title: t('pairs.engaged.title'),
                      text: t('pairs.engaged.text'),
                      confirmLabel: t('pairs.engaged.mark'),
                      danger: false,
                    })
                  }
                  onUnmark={() => void act(pair.id, remove(pair.id, 'engaged'))}
                />
              )}

              {/* Помощь менеджера — рядом с решением, а не под анкетой: тому, на кого давят, кнопку искать некогда */}
              {pair.helpAsked && (
                <div className="report">
                  <h3>
                    <LifeBuoy aria-hidden="true" />
                    {t('pairs.help.askedTitle')}
                  </h3>
                  <p className="note">{t('pairs.help.asked')}</p>
                  <span className="actions">
                    <button className="button small quiet" type="button" disabled={busy} onClick={() => void act(pair.id, remove(pair.id, 'help'))}>
                      {t('pairs.help.cancel')}
                    </button>
                  </span>
                </div>
              )}
              {(pair.stage === 'MUTUAL' || pair.stage === 'INTRODUCED') &&
                !pair.helpAsked &&
                (asking === pair.id ? (
                  <div className="report">
                    <h3>
                      <LifeBuoy aria-hidden="true" />
                      {t('pairs.help.title')}
                    </h3>
                    <p className="note">{t('pairs.help.lead')}</p>
                    <div className="choices">
                      <button
                        className="choice"
                        type="button"
                        disabled={busy}
                        onClick={() => {
                          setAsking(undefined)
                          void act(pair.id, post(pair.id, 'help', { pressure: false }))
                        }}
                      >
                        <strong>{t('pairs.help.advice')}</strong>
                        <small>{t('pairs.help.adviceNote')}</small>
                      </button>
                      {/* О давлении сообщают, пока телефоны не открыты: потом помогают «Остановить», блокировка и жалоба */}
                      {pair.stage === 'MUTUAL' && (
                        <button
                          className="choice alarm"
                          type="button"
                          disabled={busy}
                          onClick={() => {
                            setAsking(undefined)
                            void act(pair.id, post(pair.id, 'help', { pressure: true }))
                          }}
                        >
                          <strong>{t('pairs.help.pressure')}</strong>
                          <small>{t('pairs.help.pressureNote')}</small>
                        </button>
                      )}
                    </div>
                    <span className="actions">
                      <button className="button quiet" type="button" onClick={() => setAsking(undefined)}>
                        {t('ui.cancel')}
                      </button>
                    </span>
                  </div>
                ) : (
                  <div className="help-line">
                    <span className="note">{t(pair.stage === 'MUTUAL' ? 'pairs.help.hint' : 'pairs.help.hintLater')}</span>
                    <button className="button small" type="button" onClick={() => setAsking(pair.id)}>
                      <LifeBuoy />
                      {t('pairs.help.button')}
                    </button>
                  </div>
                ))}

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
                      disabled={busy}
                      onClick={() =>
                        void act(pair.id, post(pair.id, 'stop'), t('pairs.endedDone'), {
                          title: t('pairs.endedTitle'),
                          text: t('pairs.endedText'),
                          confirmLabel: t('pairs.ended'),
                        })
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
                      setOutcome({ pair: pair.id, ok: t('report.sent') })
                      void load()
                    }}
                  />
                ) : (
                  <div className="actions person-actions">
                    <button
                      className="button small"
                      type="button"
                      disabled={busy}
                      onClick={() =>
                        void act(pair.id, post(pair.id, 'stop'), undefined, {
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
                      disabled={busy}
                      onClick={() =>
                        void act(pair.id, () => api.post(`/api/v1/blocks/${pair.otherNumber}`), undefined, {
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

/**
 * Пока двое решают: «Обменяться телефонами» или, если человек уже согласился, «Отозвать согласие».
 * Вместе с согласием можно оставить телефон родственника, который участвует в знакомстве.
 */
function Deciding(props: { pair: PairView; busy: boolean; onAgree: (companionPhone: string) => void; onWithdraw: () => void }) {
  const { t } = useTranslation()
  const [withCompanion, setWithCompanion] = useState(false)
  const [companion, setCompanion] = useState('')

  if (props.pair.agreed) {
    return (
      <div className="actions">
        <button className="button small quiet" type="button" disabled={props.busy} onClick={props.onWithdraw}>
          <Undo2 />
          {t('pairs.withdraw')}
        </button>
      </div>
    )
  }

  function submit(event: FormEvent) {
    event.preventDefault()
    props.onAgree(withCompanion ? companion : '')
  }

  return (
    <form className="decide" onSubmit={submit}>
      {withCompanion && (
        <Field
          label={t('pairs.companionField')}
          hint={t('pairs.companionHint')}
          name="companionPhone"
          type="tel"
          inputMode="tel"
          autoComplete="off"
          value={companion}
          onChange={(event) => setCompanion(event.target.value)}
        />
      )}
      <div className="actions">
        <button className="button primary" type="submit" disabled={props.busy}>
          <Phone />
          {t('pairs.agree')}
        </button>
        {!withCompanion && (
          <button className="button quiet small" type="button" onClick={() => setWithCompanion(true)}>
            {t('pairs.addCompanion')}
          </button>
        )}
      </div>
    </form>
  )
}

/**
 * После обмена телефонами: «Мы договорились о сватовстве или никахе». Отметка одного ничего не
 * меняет — второго об этом спрашивают; анкеты закрываются для подбора, когда отметили оба.
 */
function Engagement(props: { pair: PairView; busy: boolean; onMark: () => void; onUnmark: () => void }) {
  const { t } = useTranslation()
  const { pair, busy } = props

  if (pair.engagedByMe) {
    return (
      <div className="report">
        <h3>
          <Gem aria-hidden="true" />
          {t('pairs.engaged.waitTitle')}
        </h3>
        <p className="note">{t('pairs.engaged.wait')}</p>
        <span className="actions">
          <button className="button small quiet" type="button" disabled={busy} onClick={props.onUnmark}>
            {t('pairs.engaged.unmark')}
          </button>
        </span>
      </div>
    )
  }
  if (pair.engagedByOther) {
    return (
      <div className="report">
        <h3>
          <Gem aria-hidden="true" />
          {t('pairs.engaged.askTitle')}
        </h3>
        <p className="note">{t('pairs.engaged.ask')}</p>
        <span className="actions">
          <button className="button small primary" type="button" disabled={busy} onClick={props.onMark}>
            {t('pairs.engaged.confirm')}
          </button>
        </span>
      </div>
    )
  }
  return (
    <div className="person-actions">
      <small className="note">{t('pairs.engaged.hint')}</small>
      <div className="actions">
        <button className="button small" type="button" disabled={busy} onClick={props.onMark}>
          <Gem />
          {t('pairs.engaged.mark')}
        </button>
      </div>
    </div>
  )
}
