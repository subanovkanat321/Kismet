import { useCallback, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { api, type PairStage, type Sex, type Topic } from '../api'
import { ErrorText, Field, useDateText, useErrorText, useOnMount } from '../ui'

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
const followups = ['CONTINUING', 'ENGAGED', 'ENDED'] as const

/**
 * Звонки по парам. Менеджер видит имя и телефон только человека своей стороны и только
 * открыв дело (это пишется в журнал). Телефоны паре открывает сервер, когда записаны два «да».
 */
export default function PairTasks({ chief }: { chief: boolean }) {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const dateText = useDateText()
  const [tasks, setTasks] = useState<Task[]>([])
  const [detail, setDetail] = useState<Detail>()
  const [companion, setCompanion] = useState('')
  const [note, setNote] = useState('')
  const [error, setError] = useState<string>()

  const load = useCallback(async () => {
    try {
      setTasks(await api.get<Task[]>('/api/admin/v1/pairs'))
    } catch (e) {
      setError(errorText(e))
    }
  }, [errorText])

  useOnMount(() => void load())

  async function open(task: Task) {
    setError(undefined)
    setCompanion('')
    setNote('')
    try {
      setDetail(await api.get<Detail>(`/api/admin/v1/pairs/${task.pairId}?side=${task.side}`))
    } catch (e) {
      setError(errorText(e))
    }
  }

  async function send(path: string, body: unknown) {
    if (!detail) return
    setError(undefined)
    try {
      await api.post(`/api/admin/v1/pairs/${detail.task.pairId}/${path}`, body)
      setDetail(undefined)
      await load()
    } catch (e) {
      setError(errorText(e))
    }
  }

  const key = (task: Task) => `${task.pairId}-${task.side}`

  return (
    <section>
      <h3>{t('adminPairs.title')}</h3>
      {tasks.length === 0 && <p className="note">{t('adminPairs.empty')}</p>}
      <ul className="list">
        {tasks.map((task) => (
          <li key={key(task)}>
            <strong>
              {t(`adminPairs.task.${task.task}`)}: {t('adminPairs.item', { pair: task.pairId, profile: task.profileNumber })}
              {chief && ` (${t(`adminPairs.side.${task.side}`)})`}
            </strong>
            <span className={task.overdue ? 'error' : undefined}>
              {task.overdue ? t('adminPairs.overdue') : t('adminPairs.due', { date: dateText(task.dueAt, true) })}
            </span>
            <small>
              {[
                task.afterPause && t('adminPairs.afterPause'),
                task.attempts > 0 && t('adminPairs.attempts', { count: task.attempts }),
                task.consent === 'THINKING' && t('adminPairs.thinking'),
              ]
                .filter(Boolean)
                .join(' · ')}
            </small>
            {detail && key(detail.task) === key(task) ? (
              <div className="report">
                <dl className="facts">
                  <div>
                    <dt>{t('adminPairs.name')}</dt>
                    <dd>{detail.name}</dd>
                  </div>
                  <div>
                    <dt>{t('adminPairs.phone')}</dt>
                    <dd>{detail.phone && <a href={`tel:${detail.phone}`}>{detail.phone}</a>}</dd>
                  </div>
                </dl>
                {detail.relativeStarted && <p className="note">{t('adminPairs.relativeStarted')}</p>}
                {task.task === 'CALL' && (
                  <>
                    <p className="note">{t('adminPairs.script')}</p>
                    {detail.redFlags.length > 0 && (
                      <p className="note">
                        {t('adminPairs.redFlags')}{' '}
                        {detail.redFlags
                          .map((flag) => (flag.item ? t(`match.items.${flag.item}`) : t(`match.sections.${flag.section}`)))
                          .join(', ')}
                      </p>
                    )}
                    <Field label={t('adminPairs.companion')} name="companionPhone" type="tel" value={companion} onChange={(e) => setCompanion(e.target.value)} />
                    <Field label={t('adminPairs.note')} name="note" maxLength={500} value={note} onChange={(e) => setNote(e.target.value)} />
                    <span className="actions">
                      {outcomes.map((outcome) => (
                        <button
                          key={outcome}
                          className="button small"
                          type="button"
                          onClick={() =>
                            void send('calls', { side: task.side, outcome, note, companionPhone: outcome === 'YES' ? companion : undefined })
                          }
                        >
                          {t(`adminPairs.outcome.${outcome}`)}
                        </button>
                      ))}
                    </span>
                  </>
                )}
                {task.task === 'FOLLOWUP' && (
                  <>
                    <Field label={t('adminPairs.note')} name="note" maxLength={500} value={note} onChange={(e) => setNote(e.target.value)} />
                    <span className="actions">
                      {followups.map((outcome) => (
                        <button key={outcome} className="button small" type="button" onClick={() => void send('followup', { outcome, note })}>
                          {t(`adminPairs.followup.${outcome}`)}
                        </button>
                      ))}
                    </span>
                  </>
                )}
                {task.task === 'ESCALATED' && (
                  <span className="actions">
                    <button className="button small" type="button" onClick={() => void send('resolve', { resume: true })}>
                      {t('adminPairs.resume')}
                    </button>
                    <button className="button small" type="button" onClick={() => void send('resolve', { resume: false })}>
                      {t('adminPairs.closePair')}
                    </button>
                  </span>
                )}
                <button className="button small" type="button" onClick={() => setDetail(undefined)}>
                  {t('adminPairs.close')}
                </button>
              </div>
            ) : (
              <button className="button small" type="button" onClick={() => void open(task)}>
                {t('adminPairs.open')}
              </button>
            )}
          </li>
        ))}
      </ul>
      <ErrorText>{error}</ErrorText>
    </section>
  )
}
