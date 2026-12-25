import { useCallback, useEffect, useLayoutEffect, useRef, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { Ban, CircleStop, Flag, Gem, HeartCrack, HeartHandshake, LifeBuoy, Phone, ShieldAlert, Undo2 } from 'lucide-react'
import { api, ApiError, type PairStage, type PairView, type ProfileView } from '../api'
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
  /** Ошибка действия с нижних кнопок карточки: её место — рядом с ними, под анкетой. */
  low?: boolean
}

interface Action {
  /** Что сказать, когда получилось. Без текста итог виден по самой карточке: меняется строка о паре. */
  done?: string
  /** Вопрос «вы уверены?» перед отправкой. */
  question?: Question
  low?: boolean
}

/**
 * Сервер отказал, потому что пара уже не та, что на экране: второй человек согласился, пару закрыли
 * или вышел срок. Такой отказ — не ошибка человека, и объяснять его нужно иначе. Все отказы «о паре»
 * (код начинается с pair.) именно такие: страница показывает только те кнопки, что годятся для
 * стадии, которую она знает.
 */
const changed = (error: unknown) => error instanceof ApiError && error.code.startsWith('pair.')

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

  // Номер запроса списка пар. Ответы приходят не по порядку: запоздавший затёр бы более свежий
  const latest = useRef(0)

  /** Перечитать пары. Возвращает текст ошибки, если не получилось. */
  const load = useCallback(async () => {
    const mine = ++latest.current
    try {
      const fresh = (await api.get<PairView[]>('/api/v1/pairs')) ?? []
      if (mine === latest.current) setPairs(fresh)
      return undefined
    } catch (e) {
      return errorText(e)
    }
  }, [errorText])

  useOnMount(() => {
    void load().then(setError)
    api
      .get<ProfileView[]>('/api/v1/profiles')
      .then((profiles) => setMyProfile(profiles[0]?.id))
      .catch(() => undefined)
  })

  // Пара, в которой только что закончилось действие: её итог нужно показать, а фокус — не потерять.
  // Фокус встаёт в той же отрисовке, что и итог (useLayoutEffect), сразу за возвратом фокуса на
  // нажатую кнопку (useBusy): отложенный эффект мог сработать уже после следующего нажатия
  const [settled, setSettled] = useState<{ pair: number }>()
  useLayoutEffect(() => {
    if (!settled) return
    const card = document.getElementById(`pair-${settled.pair}`)
    const status = card?.querySelector<HTMLElement>('.pair-status')
    const shown = card?.querySelector<HTMLElement>('[role="alert"], [role="status"]') ?? status
    // Итог мог оказаться за краем экрана: карточка длинная, а после действия ещё и меняет высоту
    if (typeof shown?.scrollIntoView === 'function') shown.scrollIntoView({ block: 'nearest' })
    // Нажатой кнопки на странице уже нет (вместо «Обменяться телефонами» стоит «Отозвать согласие»),
    // и фокус остался «нигде»: с клавиатуры путь по странице начался бы сначала, а программа чтения
    // с экрана промолчала бы. Ставим фокус на строку о том, что с парой сейчас
    const active = document.activeElement
    if (!active || active === document.body) status?.focus({ preventScroll: true })
  }, [settled])

  // Блок, который открылся на месте нажатой кнопки (или кнопка на месте закрытого блока): фокус
  // переходит на него после отрисовки
  const focusNext = useRef<string | undefined>(undefined)
  useEffect(() => {
    if (!focusNext.current) return
    document.getElementById(focusNext.current)?.focus()
    focusNext.current = undefined
  })

  /**
   * Действие в одной паре. Итог и ошибку показываем в её же карточке: на телефоне верх страницы
   * к этому времени уже не виден. Пока запрос идёт, кнопки выключены — второе нажатие ничего не
   * отправит. Пока открыто окно с вопросом, кнопки включены: после «Отмены» фокус возвращается на
   * ту, что открыла окно, а на выключенную кнопку он встать не может.
   *
   * Пару перечитываем и после отказа сервера: иначе на экране остались бы кнопки, которые уже
   * ничего не делают, и человек не узнал бы, например, что телефоны открылись.
   */
  async function act(pair: number, send: () => Promise<unknown>, action: Action = {}) {
    if (action.question && !(await confirm({ danger: true, ...action.question }))) return
    await run(async () => {
      setOutcome(undefined)
      setAsking((current) => (current === pair ? undefined : current))
      try {
        await send()
      } catch (e) {
        if (!changed(e)) setOutcome({ pair, error: errorText(e), low: action.low })
        const stale = await load()
        // «Ниже — как она выглядит сейчас» можно написать, только если пару удалось перечитать
        if (changed(e)) setOutcome({ pair, error: t(stale ? 'pairs.changedUnseen' : 'pairs.changed'), low: action.low })
        return
      }
      // Действие выполнено. Если перечитать пару не удалось, «готово» не пишем: карточка осталась
      // прежней, и человек решил бы, что кнопка не сработала
      const stale = await load()
      setOutcome(stale ? { pair, error: t('pairs.reloadFailed'), low: action.low } : action.done ? { pair, ok: action.done } : undefined)
    })
    setSettled({ pair })
  }

  const post = (pair: number, action: string, body?: unknown) => () => api.post(`/api/v1/pairs/${pair}/${action}`, body)
  const remove = (pair: number, action: string) => () => api.delete(`/api/v1/pairs/${pair}/${action}`)

  /**
   * «На меня давят»: только после вопроса. Сообщение снимает согласие человека, и отменить его сам
   * он не может — случайное касание рядом с «Нужен совет» не должно этого делать.
   */
  const reportPressure = (pair: number) =>
    void act(pair, post(pair, 'help', { pressure: true }), {
      question: {
        title: t('pairs.help.pressureTitle'),
        text: t('pairs.help.pressureText'),
        confirmLabel: t('pairs.help.pressureConfirm'),
      },
    })

  /** Пока двое решают, текст зависит от того, нажал ли человек кнопку сам. Про второго не говорим ничего. */
  const stageText = (pair: PairView) => t(`pairs.stage.${pair.stage === 'MUTUAL' && pair.agreed ? 'AGREED' : pair.stage}`)

  return (
    <>
      <PageHead title={t('pairs.title')} />
      {!pairs && (error ? <ErrorText>{error}</ErrorText> : <Loading />)}
      {pairs && (
        <div className="stack loose">
          {pairs.length === 0 && <Empty icon={<HeartHandshake />}>{t('pairs.empty')}</Empty>}
          {pairs.map((pair) => {
            const mine = outcome?.pair === pair.id ? outcome : undefined
            // Ошибка действия с нижних кнопок стоит рядом с ними, а не наверху длинной карточки
            const lowError = mine?.low ? mine.error : undefined
            return (
              <article className={`card person ${pair.stage === 'CLOSED' ? 'closed' : ''}`} key={pair.id} id={`pair-${pair.id}`}>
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
                {/* Что с парой сейчас. Строка меняется после действий — программа чтения с экрана произносит её сама */}
                <p
                  className={`pair-status ${pair.stage === 'INTRODUCED' || pair.stage === 'ENGAGED' ? 'ok' : 'callout'}`}
                  aria-live="polite"
                  tabIndex={-1}
                >
                  {stageText(pair)}
                </p>
                {pair.decideBy && (
                  <p className="note">
                    {t(pair.stage === 'ESCALATED' ? 'pairs.decideByReported' : 'pairs.decideBy', { date: dateText(pair.decideBy, true) })}
                  </p>
                )}
                {pair.stage === 'CLOSED' && pair.pressureReported && <p className="note">{t('pairs.closedReported')}</p>}
                {mine && (
                  <>
                    <OkText>{mine.ok}</OkText>
                    <ErrorText>{lowError ? undefined : mine.error}</ErrorText>
                  </>
                )}

                {pair.stage === 'MUTUAL' && (
                  <Deciding
                    // Согласие дано или отозвано — форма начинается заново. Номер родственника, набранный
                    // раньше, сервер при отзыве стёр, и в форме он остаться не должен: иначе он ушёл бы
                    // со следующим согласием сам
                    key={pair.agreed ? 'agreed' : 'asking'}
                    pair={pair}
                    busy={busy}
                    onAgree={(companionPhone) =>
                      void act(pair.id, post(pair.id, 'phones', { companionPhone }), {
                        question: {
                          title: t('pairs.agreeTitle'),
                          text: t('pairs.agreeText'),
                          confirmLabel: t('pairs.agree'),
                          danger: false,
                        },
                      })
                    }
                    onWithdraw={() => void act(pair.id, remove(pair.id, 'phones'), { done: t('pairs.withdrawn') })}
                  />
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
                {pair.phone && pair.myCompanionPhone && (
                  <p className="note">
                    {t('pairs.myCompanionSees')} <strong>{phoneText(pair.myCompanionPhone)}</strong>
                  </p>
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
                          onClick={() => void act(pair.id, post(pair.id, 'met', { answer }), { done: t('pairs.metSaved') })}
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
                      void act(pair.id, post(pair.id, 'engaged'), {
                        done: t('pairs.engaged.marked'),
                        question: {
                          title: t('pairs.engaged.title'),
                          text: t('pairs.engaged.text'),
                          confirmLabel: t('pairs.engaged.mark'),
                          danger: false,
                        },
                      })
                    }
                    onUnmark={() => void act(pair.id, remove(pair.id, 'engaged'), { done: t('pairs.engaged.unmarked') })}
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
                    {pair.decideBy && <p className="note">{t('pairs.help.deadline')}</p>}
                    <span className="actions">
                      <button
                        className="button small quiet"
                        type="button"
                        disabled={busy}
                        onClick={() => void act(pair.id, remove(pair.id, 'help'), { done: t('pairs.help.cancelled') })}
                      >
                        {t('pairs.help.cancel')}
                      </button>
                      {/* Давить могут начать и тогда, когда человек уже ждёт звонка: сообщить об этом можно, не отменяя просьбу */}
                      {pair.stage === 'MUTUAL' && (
                        <button className="button small danger-text" type="button" disabled={busy} onClick={() => reportPressure(pair.id)}>
                          {t('pairs.help.pressure')}
                        </button>
                      )}
                    </span>
                  </div>
                )}
                {(pair.stage === 'MUTUAL' || pair.stage === 'INTRODUCED') &&
                  !pair.helpAsked &&
                  (asking === pair.id ? (
                    <div className="report" id={`pair-${pair.id}-help`} tabIndex={-1} role="group" aria-labelledby={`pair-${pair.id}-help-title`}>
                      <h3 id={`pair-${pair.id}-help-title`}>
                        <LifeBuoy aria-hidden="true" />
                        {t('pairs.help.title')}
                      </h3>
                      <p className="note">{t('pairs.help.lead')}</p>
                      {pair.decideBy && <p className="note">{t('pairs.help.deadline')}</p>}
                      <div className="choices">
                        <button
                          className="choice"
                          type="button"
                          disabled={busy}
                          onClick={() => void act(pair.id, post(pair.id, 'help', { pressure: false }), { done: t('pairs.help.sent') })}
                        >
                          <strong>{t('pairs.help.advice')}</strong>
                          <small>{t('pairs.help.adviceNote')}</small>
                        </button>
                        {/* О давлении сообщают, пока телефоны не открыты: потом помогают «Остановить», блокировка и жалоба */}
                        {pair.stage === 'MUTUAL' ? (
                          <button className="choice alarm" type="button" disabled={busy} onClick={() => reportPressure(pair.id)}>
                            <strong>{t('pairs.help.pressure')}</strong>
                            <small>{t('pairs.help.pressureNote')}</small>
                          </button>
                        ) : (
                          <p className="note">{t('pairs.help.pressureLater')}</p>
                        )}
                      </div>
                      <span className="actions">
                        <button
                          className="button quiet"
                          type="button"
                          onClick={() => {
                            focusNext.current = `pair-${pair.id}-call`
                            setAsking(undefined)
                          }}
                        >
                          {t('ui.cancel')}
                        </button>
                      </span>
                    </div>
                  ) : (
                    <div className="help-line">
                      <span className="note">{t(pair.stage === 'MUTUAL' ? 'pairs.help.hint' : 'pairs.help.hintLater')}</span>
                      <button
                        className="button small"
                        type="button"
                        id={`pair-${pair.id}-call`}
                        onClick={() => {
                          focusNext.current = `pair-${pair.id}-help`
                          setAsking(pair.id)
                        }}
                      >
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

                <ErrorText>{lowError}</ErrorText>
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
                          void act(pair.id, post(pair.id, 'stop'), {
                            done: t('pairs.endedDone'),
                            question: {
                              title: t('pairs.endedTitle'),
                              text: t('pairs.endedText'),
                              confirmLabel: t('pairs.ended'),
                            },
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
                        setSettled({ pair: pair.id })
                      }}
                    />
                  ) : (
                    <div className="actions person-actions">
                      <button
                        className="button small"
                        type="button"
                        disabled={busy}
                        onClick={() =>
                          void act(pair.id, post(pair.id, 'stop'), {
                            low: true,
                            question: {
                              title: t('app.stopTitle'),
                              text: t('app.stopText'),
                              confirmLabel: t('pairs.stop'),
                            },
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
                          void act(pair.id, () => api.post(`/api/v1/blocks/${pair.otherNumber}`), {
                            low: true,
                            question: {
                              title: t('app.blockTitle'),
                              text: t('app.blockText'),
                              confirmLabel: t('pairs.block'),
                            },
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
            )
          })}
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
      <div className="stack tight">
        {/* Номер родственника человек видит таким, каким его получит второй: опечатку ещё можно заметить */}
        {props.pair.myCompanionPhone && (
          <p className="note">
            {t('pairs.myCompanionWill')} <strong>{phoneText(props.pair.myCompanionPhone)}</strong>. {t('pairs.myCompanionFix')}
          </p>
        )}
        <div className="actions">
          <button className="button small quiet" type="button" disabled={props.busy} onClick={props.onWithdraw}>
            <Undo2 />
            {t('pairs.withdraw')}
          </button>
        </div>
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
          // Поле появилось по нажатию кнопки, которой после этого на экране нет: фокус переходит в него
          autoFocus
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
