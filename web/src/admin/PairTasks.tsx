import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { LifeBuoy, Phone, PhoneCall, Scale, UserRound } from 'lucide-react'
import { api, ApiError, type PairStage, type Sex, type Topic } from '../api'
import { phoneText } from '../text'
import { Empty, ErrorText, Field, Loading, PageHead, useBusy, useConfirm, useDateText, useErrorText, useOnMount } from '../ui'
import { useAdmin } from './context'
import { Due } from './parts'

interface Task {
  pairId: number
  /**
   * Стадия пары, какой её положено видеть этому менеджеру. У сообщения о давлении она настоящая:
   * пара может быть уже закрыта, а поговорить с человеком всё равно нужно.
   */
  stage: PairStage
  /** HELP — человек попросил позвонить; ESCALATED — человек сообщил о давлении (видит только главный менеджер). */
  task: 'HELP' | 'ESCALATED'
  side: Sex
  profileNumber: number
  otherProfileNumber: number
  attempts: number
  dueAt: string
  overdue: boolean
  /** Срок пары: только в сообщении о давлении и только пока пара открыта. */
  decideBy: string | null
}

interface Detail {
  task: Task
  name: string | null
  phone: string | null
  relativeStarted: boolean
  redFlags: Topic[]
}

const outcomes = ['DONE', 'NO_ANSWER', 'PRESSURE'] as const
const outcomeLook = { DONE: 'deep', NO_ANSWER: '', PRESSURE: 'danger-text' } as const
const taskIcon = { HELP: PhoneCall, ESCALATED: Scale } as const

/** Дело — это пара и сторона: позвать менеджера может каждый из двоих, и это два разных дела. */
const key = (task: Task) => `${task.pairId}-${task.side}`
const openButton = (task: Task) => `task-${key(task)}-open`
const caseBlock = (task: Task) => `task-${key(task)}-case`

/** Отказ «дело уже не то, что на экране»: его закрыл другой менеджер, сам человек или срок пары. */
const changed = (error: unknown) => error instanceof ApiError && error.code.startsWith('pair.')

/** Какой сценарий разговора показать: он зависит от дела и от того, что с парой сейчас. */
function scriptOf(task: Task) {
  if (task.task === 'ESCALATED') return task.stage === 'CLOSED' ? 'adminPairs.scriptClosed' : 'adminPairs.scriptPressure'
  return task.stage === 'INTRODUCED' ? 'adminPairs.scriptLater' : 'adminPairs.script'
}

/**
 * Помощь парам. Знакомятся люди сами: телефоны открывает сервер, когда согласие дали оба. Здесь —
 * только те, кто сам позвал менеджера, и сообщения о давлении для главного менеджера. Имя и телефон
 * человека своей стороны менеджер видит, только открыв дело (это пишется в журнал).
 */
export default function PairTasks() {
  const { t } = useTranslation()
  const { chief, refreshWork } = useAdmin()
  const errorText = useErrorText()
  const dateText = useDateText()
  const confirm = useConfirm()
  const [tasks, setTasks] = useState<Task[]>()
  const [detail, setDetail] = useState<Detail>()
  const [note, setNote] = useState('')
  // Ошибка относится к делу: её место — в его строке, а не над списком, где её не видно
  const [problem, setProblem] = useState<{ key?: string; text: string }>()
  const [busy, run] = useBusy()

  /** Перечитать список. Возвращает его, если получилось. */
  const load = useCallback(async () => {
    try {
      const fresh = await api.get<Task[]>('/api/admin/v1/pairs')
      setTasks(fresh)
      // Открытого дела в списке больше нет — закрываем его и в памяти страницы. Иначе, появись у того
      // же человека новое дело, оно показалось бы открытым само: телефон на экране, а в журнале пусто
      setDetail((current) => (current && fresh.some((row) => key(row) === key(current.task)) ? current : undefined))
      return fresh
    } catch (e) {
      setProblem({ text: errorText(e) })
      return undefined
    }
  }, [errorText])

  useOnMount(() => void load())

  // Куда поставить фокус после отрисовки: кнопка, которую нажал менеджер, со страницы исчезает.
  // Первое из названных мест, которое есть на странице. Фокус встаёт в той же отрисовке
  // (useLayoutEffect): отложенный эффект мог сработать уже после следующего нажатия менеджера
  const focusNext = useRef<string[]>([])
  useLayoutEffect(() => {
    if (focusNext.current.length === 0) return
    const target = focusNext.current.map((id) => document.getElementById(id)).find((node) => node)
    focusNext.current = []
    target?.focus()
  })

  // Сообщение об ошибке могло оказаться за краем экрана — показываем его
  const alert = useRef<HTMLDivElement>(null)
  useEffect(() => {
    if (problem && typeof alert.current?.scrollIntoView === 'function') alert.current.scrollIntoView({ block: 'nearest' })
  }, [problem])

  /**
   * Сервер отказал. Скорее всего, список на экране устарел: дело закрыл другой менеджер, человек
   * отменил просьбу, пара закрылась, просьба стала сообщением о давлении. Перечитываем список.
   * Открытое дело рисуется по своей строке и после этого показывает то, что есть сейчас, а заметка
   * менеджера остаётся: человек тот же. Если строки больше нет, дело закрывается (это делает load).
   *
   * @param task дело таким, каким оно было на экране в момент нажатия
   */
  async function refused(task: Task, e: unknown) {
    const fresh = await load()
    // «Список обновлён» можно написать, только если его удалось перечитать
    const text = !changed(e) ? errorText(e) : t(fresh ? 'adminPairs.changed' : 'adminPairs.changedUnseen')
    const now = fresh?.find((row) => key(row) === key(task))
    // Дело исчезло или стало другим — нажатой кнопки на экране могло не остаться. «Стало другим» видно
    // по стадии: у просьбы о помощи и у сообщения о давлении в одной паре она всегда разная. Фокус —
    // на деле, если оно открыто, иначе на его строке или на списке. Если ничего не изменилось (сбой
    // связи), фокус сам возвращается на нажатую кнопку (useBusy)
    if (fresh && (!now || now.stage !== task.stage)) {
      focusNext.current = [caseBlock(task), openButton(task), 'pair-tasks']
    }
    setProblem({ key: key(task), text })
    refreshWork()
  }

  // Дело, которое менеджер открывает прямо сейчас: запрос ушёл, ответа ещё нет
  const opening = useRef<string | undefined>(undefined)

  async function open(task: Task) {
    const wanted = key(task)
    // Второе нажатие на ту же кнопку, пока дело открывается. Запрос уже в пути, а каждое
    // открытие дела сервер пишет в журнал: в нём не должно быть двух записей за одно открытие
    if (opening.current === wanted) return
    opening.current = wanted
    setProblem(undefined)
    try {
      const opened = await api.get<Detail>(`/api/admin/v1/pairs/${task.pairId}?side=${task.side}`)
      // Пока шёл ответ, менеджер открыл другое дело. Ответы приходят не по порядку, и этот,
      // запоздавший, подменил бы на экране то дело, на которое менеджер уже смотрит
      if (opening.current !== wanted) return
      setDetail(opened)
      // Заметка относилась к прежнему делу. Стираем её, только когда новое действительно открылось
      setNote('')
      // Сервер прислал дело таким, какое оно сейчас: строка списка могла устареть
      setTasks((rows) => rows?.map((row) => (key(row) === wanted ? opened.task : row)))
      focusNext.current = [caseBlock(opened.task)]
    } catch (e) {
      if (opening.current === wanted) await refused(task, e)
    } finally {
      if (opening.current === wanted) opening.current = undefined
    }
  }

  function send(path: string, body: unknown) {
    if (!detail) return Promise.resolve()
    // Дело таким, какое оно на экране сейчас: открытое дело рисуется по строке списка, а её обновляет
    // каждое перечитывание. Сравнивать после отказа с делом, каким оно было при открытии, уже нельзя
    const sent = tasks?.find((row) => key(row) === key(detail.task)) ?? detail.task
    return run(async () => {
      // Другое дело, которое в эту секунду ещё открывается, уже не откроется: после итога открытое
      // дело закрывается, и оно закрылось бы следом, едва показав менеджеру чужой телефон
      opening.current = undefined
      setProblem(undefined)
      try {
        await api.post(`/api/admin/v1/pairs/${sent.pairId}/${path}`, body)
      } catch (e) {
        await refused(sent, e)
        return
      }
      setDetail(undefined)
      await load()
      refreshWork()
      // Дело либо ушло из списка, либо осталось («не ответил»): фокус — на его строке или на списке.
      // Назначаем в самом конце: следующая отрисовка — уже с включёнными кнопками, а на выключенную
      // кнопку фокус не встаёт
      focusNext.current = [openButton(sent), 'pair-tasks']
    })
  }

  /** Закрытую пару не вернуть: решение главного менеджера применяется только после подтверждения. */
  async function closePair(side: Sex) {
    const sure = await confirm({ title: t('adminPairs.closeTitle'), text: t('adminPairs.closeText'), confirmLabel: t('adminPairs.closePair'), danger: true })
    if (sure) await send('resolve', { side, resume: false })
  }

  const title = (task: Task) =>
    `${t(`adminPairs.task.${task.task}`)}: ${t('adminPairs.item', { pair: task.pairId, profile: task.profileNumber })}` +
    (chief ? ` (${t(`adminPairs.side.${task.side}`)})` : '')

  const listed = (wanted?: string) => tasks?.some((task) => key(task) === wanted)

  return (
    <>
      <PageHead title={t('adminPairs.title')} lead={t('adm.pairs.lead')} />
      <div className="stack" id="pair-tasks" tabIndex={-1}>
        {problem && !listed(problem.key) && (
          <div ref={alert}>
            <ErrorText>{problem.text}</ErrorText>
          </div>
        )}
        {!tasks && !problem && <Loading />}
        {tasks?.length === 0 && <Empty icon={<LifeBuoy />}>{t('adminPairs.empty')}</Empty>}
        {tasks && tasks.length > 0 && (
          <ul className="tasks">
            {tasks.map((task) => {
              const Icon = taskIcon[task.task]
              // Открыто ли это дело. Имя и телефон — из ответа сервера на открытие; само дело — строка
              // списка: открытие и каждое перечитывание списка её обновляют
              const shown = detail && key(detail.task) === key(task) ? detail : undefined
              const failed = problem?.key === key(task) ? problem.text : undefined
              return (
                <li key={key(task)} className={task.overdue ? 'overdue' : undefined}>
                  <span className={`icon-badge ${task.task === 'ESCALATED' ? 'accent' : ''}`}>
                    <Icon aria-hidden="true" />
                  </span>
                  <div>
                    <strong>{title(task)}</strong>
                    <span className="task-marks">
                      <Due at={task.dueAt} overdue={task.overdue} />
                      {task.attempts > 0 && <span className="badge warn">{t('adminPairs.attempts', { count: task.attempts })}</span>}
                      {task.stage === 'CLOSED' && <span className="badge">{t('adminPairs.pairClosed')}</span>}
                    </span>
                  </div>
                  {!shown && (
                    // Пока уходит итог по открытому делу, другое не открываем: оно закрылось бы само,
                    // а в журнале осталась бы лишняя запись об открытии
                    <button className="button small deep" type="button" id={openButton(task)} disabled={busy} onClick={() => void open(task)}>
                      {t('adminPairs.open')}
                    </button>
                  )}
                  {!shown && failed && (
                    <div className="task-more" ref={alert}>
                      <ErrorText>{failed}</ErrorText>
                    </div>
                  )}
                  {shown && (
                    <div className="task-more stack" id={caseBlock(task)} tabIndex={-1} role="group" aria-label={title(task)}>
                      <div className="contact">
                        <span className="icon-badge deep">
                          <UserRound aria-hidden="true" />
                        </span>
                        <div>
                          <small>{t('adminPairs.name')}</small>
                          <strong>{shown.name ?? '—'}</strong>
                        </div>
                        {shown.phone && (
                          <a className="button primary" href={`tel:${shown.phone}`}>
                            <Phone aria-hidden="true" />
                            {phoneText(shown.phone)}
                          </a>
                        )}
                      </div>
                      {shown.relativeStarted && <p className="callout accent">{t('adminPairs.relativeStarted')}</p>}
                      <p className="callout">{t(scriptOf(task))}</p>
                      {task.decideBy && <p className="note">{t('adminPairs.deadline', { date: dateText(task.decideBy, true) })}</p>}
                      {/* Сообщили оба: это два дела, и пара вернётся к решению только после обоих.
                          Стадия ESCALATED бывает только у сообщения о давлении, и только пока пара открыта */}
                      {task.stage === 'ESCALATED' &&
                        tasks.some((other) => other.pairId === task.pairId && other.side !== task.side && other.task === 'ESCALATED') && (
                          <p className="callout warn">{t('adminPairs.bothReported')}</p>
                        )}
                      {shown.redFlags.length > 0 && (
                        <p className="callout warn">
                          <span>
                            {t('adminPairs.redFlags')}{' '}
                            {shown.redFlags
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
                      {task.task === 'HELP' && (
                        <>
                          <Field label={t('adminPairs.note')} name="note" maxLength={500} value={note} onChange={(e) => setNote(e.target.value)} />
                          <div className="stack tight" role="group" aria-label={t('adm.pairs.answer')}>
                            <span className="field-label">{t('adm.pairs.answer')}</span>
                            <span className="actions">
                              {outcomes
                                // Когда телефоны уже открыты, «давление» не записывают: пару закрывает сам человек
                                .filter((outcome) => outcome !== 'PRESSURE' || task.stage !== 'INTRODUCED')
                                .map((outcome) => (
                                  <button
                                    key={outcome}
                                    className={`button small ${outcomeLook[outcome]}`}
                                    type="button"
                                    disabled={busy}
                                    onClick={() => void send('help', { side: task.side, outcome, note })}
                                  >
                                    {t(`adminPairs.outcome.${outcome}`)}
                                  </button>
                                ))}
                            </span>
                          </div>
                        </>
                      )}
                      {task.task === 'ESCALATED' && (
                        <div className="stack tight" role="group" aria-label={t('adm.pairs.chief')}>
                          <span className="field-label">{t('adm.pairs.chief')}</span>
                          {task.stage === 'CLOSED' ? (
                            // Пара уже закрыта: решать нечего, остаётся отметить, что с человеком поговорили
                            <span className="actions">
                              <button
                                className="button small deep"
                                type="button"
                                disabled={busy}
                                onClick={() => void send('resolve', { side: task.side, resume: false })}
                              >
                                {t('adminPairs.talked')}
                              </button>
                            </span>
                          ) : (
                            <span className="actions">
                              <button
                                className="button small deep"
                                type="button"
                                disabled={busy}
                                onClick={() => void send('resolve', { side: task.side, resume: true })}
                              >
                                {t('adminPairs.resume')}
                              </button>
                              <button className="button small danger-text" type="button" disabled={busy} onClick={() => void closePair(task.side)}>
                                {t('adminPairs.closePair')}
                              </button>
                            </span>
                          )}
                        </div>
                      )}
                      {failed && (
                        <div ref={alert}>
                          <ErrorText>{failed}</ErrorText>
                        </div>
                      )}
                      <div className="actions">
                        <button
                          className="button small quiet"
                          type="button"
                          onClick={() => {
                            focusNext.current = [openButton(task)]
                            setDetail(undefined)
                          }}
                        >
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
