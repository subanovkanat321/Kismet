import { useCallback, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Phone, PhoneCall, Scale, UserRound } from 'lucide-react'
import { api, type PairStage, type Sex, type Topic } from '../api'
import { phoneText } from '../text'
import { Empty, ErrorText, Field, Loading, PageHead, useErrorText, useOnMount } from '../ui'
import { useAdmin } from './context'
import { Due } from './parts'

interface Task {
  pairId: number
  stage: PairStage
  task: 'CALL' | 'FOLLOWUP' | 'ESCALATED'
  side: Sex
  profileNumber: number
  otherProfileNumber: number
  consent: 'YES' | 'THINKING' | null
  attempts: number
  dueAt: string
  overdue: boolean
  afterPause: boolean
}

interface Detail {
  task: Task
  name: string | null
  phone: string | null
  relativeStarted: boolean
  redFlags: Topic[]
}

const outcomes = ['YES', 'THINKING', 'NO_ANSWER', 'NO', 'PRESSURE'] as const
const outcomeLook = { YES: 'deep', THINKING: '', NO_ANSWER: '', NO: '', PRESSURE: 'danger-text' } as const
const followups = ['CONTINUING', 'ENGAGED', 'ENDED'] as const
const taskIcon = { CALL: PhoneCall, FOLLOWUP: PhoneCall, ESCALATED: Scale } as const

/** Дело — это пара и сторона: у одной пары два дела, по одному на каждого из двоих. */
const key = (task: Task) => `${task.pairId}-${task.side}`

/**
 * Звонки по парам. Менеджер видит имя и телефон только человека своей стороны и только
 * открыв дело (это пишется в журнал). Телефоны паре открывает сервер, когда записаны два «да».
 */
export default function PairTasks() {
  const { t } = useTranslation()
  const { chief, refreshWork } = useAdmin()
  const errorText = useErrorText()
  const [tasks, setTasks] = useState<Task[]>()
  const [detail, setDetail] = useState<Detail>()
  const [companion, setCompanion] = useState('')
  const [note, setNote] = useState('')
  const [error, setError] = useState<string>()
  const [busy, setBusy] = useState(false)

  const load = useCallback(async () => {
    try {
      setTasks(await api.get<Task[]>('/api/admin/v1/pairs'))
    } catch (e) {
      setError(errorText(e))
    }
  }, [errorText])

  useOnMount(() => void load())

  // Дело, которое менеджер открывает прямо сейчас: запрос ушёл, ответа ещё нет
  const opening = useRef<string | undefined>(undefined)

  async function open(task: Task) {
    const wanted = key(task)
    // Второе нажатие на ту же кнопку, пока дело открывается. Запрос уже в пути, а каждое
    // открытие дела сервер пишет в журнал: в нём не должно быть двух записей за одно открытие
    if (opening.current === wanted) return
    opening.current = wanted
    setError(undefined)
    setCompanion('')
    setNote('')
    try {
      const opened = await api.get<Detail>(`/api/admin/v1/pairs/${task.pairId}?side=${task.side}`)
      // Пока шёл ответ, менеджер открыл другое дело. Ответы приходят не по порядку, и этот,
      // запоздавший, подменил бы на экране то дело, на которое менеджер уже смотрит
      if (opening.current !== wanted) return
      setDetail(opened)
    } catch (e) {
      if (opening.current === wanted) setError(errorText(e))
    } finally {
      if (opening.current === wanted) opening.current = undefined
    }
  }

  async function send(path: string, body: unknown) {
    if (!detail) return
    setError(undefined)
    setBusy(true)
    try {
      await api.post(`/api/admin/v1/pairs/${detail.task.pairId}/${path}`, body)
      setDetail(undefined)
      await load()
      refreshWork()
    } catch (e) {
      setError(errorText(e))
    } finally {
      setBusy(false)
    }
  }

  return (
    <>
      <PageHead title={t('adminPairs.title')} lead={t('adm.pairs.lead')} />
      <div className="stack">
        <ErrorText>{error}</ErrorText>
        {!tasks && !error && <Loading />}
        {tasks?.length === 0 && <Empty icon={<PhoneCall />}>{t('adminPairs.empty')}</Empty>}
        {tasks && tasks.length > 0 && (
          <ul className="tasks">
            {tasks.map((task) => {
              const Icon = taskIcon[task.task]
              const opened = detail && key(detail.task) === key(task)
              const marks = [
                task.afterPause && t('adminPairs.afterPause'),
                task.attempts > 0 && t('adminPairs.attempts', { count: task.attempts }),
                task.consent === 'THINKING' && t('adminPairs.thinking'),
              ].filter(Boolean)
              return (
                <li key={key(task)} className={task.overdue ? 'overdue' : undefined}>
                  <span className={`icon-badge ${task.task === 'ESCALATED' ? 'accent' : ''}`}>
                    <Icon aria-hidden="true" />
                  </span>
                  <div>
                    <strong>
                      {t(`adminPairs.task.${task.task}`)}: {t('adminPairs.item', { pair: task.pairId, profile: task.profileNumber })}
                      {chief && ` (${t(`adminPairs.side.${task.side}`)})`}
                    </strong>
                    <span className="task-marks">
                      <Due at={task.dueAt} overdue={task.overdue} />
                      {marks.map((mark) => (
                        <span key={String(mark)} className="badge warn">
                          {mark}
                        </span>
                      ))}
                    </span>
                  </div>
                  {!opened && (
                    <button className="button small deep" type="button" onClick={() => void open(task)}>
                      {t('adminPairs.open')}
                    </button>
                  )}
                  {opened && (
                    <div className="task-more stack">
                      <div className="contact">
                        <span className="icon-badge deep">
                          <UserRound aria-hidden="true" />
                        </span>
                        <div>
                          <small>{t('adminPairs.name')}</small>
                          <strong>{detail.name ?? '—'}</strong>
                        </div>
                        {detail.phone && (
                          <a className="button primary" href={`tel:${detail.phone}`}>
                            <Phone aria-hidden="true" />
                            {phoneText(detail.phone)}
                          </a>
                        )}
                      </div>
                      {detail.relativeStarted && <p className="callout accent">{t('adminPairs.relativeStarted')}</p>}
                      {task.task === 'CALL' && (
                        <>
                          <p className="callout">{t('adminPairs.script')}</p>
                          {detail.redFlags.length > 0 && (
                            <p className="callout warn">
                              <span>
                                {t('adminPairs.redFlags')}{' '}
                                {detail.redFlags
                                  // Нового пункта в словаре может ещё не быть — тогда называем раздел,
                                  // а не показываем имя ключа (так же, как в карточке совпадения)
                                  .map((flag) =>
                                    flag.item
                                      ? t(`match.items.${flag.item}`, { defaultValue: t(`match.sections.${flag.section}`) })
                                      : t(`match.sections.${flag.section}`),
                                  )
                                  .join(', ')}
                              </span>
                            </p>
                          )}
                          <Field label={t('adminPairs.companion')} name="companionPhone" type="tel" value={companion} onChange={(e) => setCompanion(e.target.value)} />
                          <Field label={t('adminPairs.note')} name="note" maxLength={500} value={note} onChange={(e) => setNote(e.target.value)} />
                          <div className="stack tight" role="group" aria-label={t('adm.pairs.answer')}>
                            <span className="field-label">{t('adm.pairs.answer')}</span>
                            <span className="actions">
                              {outcomes.map((outcome) => (
                                <button
                                  key={outcome}
                                  className={`button small ${outcomeLook[outcome]}`}
                                  type="button"
                                  disabled={busy}
                                  onClick={() =>
                                    void send('calls', { side: task.side, outcome, note, companionPhone: outcome === 'YES' ? companion : undefined })
                                  }
                                >
                                  {t(`adminPairs.outcome.${outcome}`)}
                                </button>
                              ))}
                            </span>
                          </div>
                        </>
                      )}
                      {task.task === 'FOLLOWUP' && (
                        <>
                          <Field label={t('adminPairs.note')} name="note" maxLength={500} value={note} onChange={(e) => setNote(e.target.value)} />
                          <div className="stack tight" role="group" aria-label={t('adm.pairs.result')}>
                            <span className="field-label">{t('adm.pairs.result')}</span>
                            <span className="actions">
                              {followups.map((outcome) => (
                                <button key={outcome} className="button small" type="button" disabled={busy} onClick={() => void send('followup', { outcome, note })}>
                                  {t(`adminPairs.followup.${outcome}`)}
                                </button>
                              ))}
                            </span>
                          </div>
                        </>
                      )}
                      {task.task === 'ESCALATED' && (
                        <div className="stack tight" role="group" aria-label={t('adm.pairs.chief')}>
                          <span className="field-label">{t('adm.pairs.chief')}</span>
                          <span className="actions">
                            <button className="button small deep" type="button" disabled={busy} onClick={() => void send('resolve', { resume: true })}>
                              {t('adminPairs.resume')}
                            </button>
                            <button className="button small danger-text" type="button" disabled={busy} onClick={() => void send('resolve', { resume: false })}>
                              {t('adminPairs.closePair')}
                            </button>
                          </span>
                        </div>
                      )}
                      <div className="actions">
                        <button className="button small quiet" type="button" onClick={() => setDetail(undefined)}>
                          {t('adminPairs.close')}
                        </button>
                      </div>
                    </div>
                  )}
                </li>
              )
            })}
          </ul>
        )}
      </div>
    </>
  )
}
