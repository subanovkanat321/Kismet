import { useCallback, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useParams } from 'react-router-dom'
import { CircleCheck, Lock, RefreshCw } from 'lucide-react'
import { api, type AnswerSaved, type Question, type TestView } from '../api'
import {
  EditsNote,
  editsLocked,
  ErrorText,
  Loading,
  PageHead,
  useBusy,
  useConfirm,
  useErrorText,
  useLanguage,
  useOnMount,
  useProfileTexts,
} from '../ui'

interface Pending {
  value?: number
  importance?: number
}

/** Тест ценностей. Каждый ответ сохраняется сразу; тест можно закрыть и продолжить позже. */
export default function Quiz() {
  const { id } = useParams()
  const { t } = useTranslation()
  const language = useLanguage()
  const texts = useProfileTexts()
  const errorText = useErrorText()
  const confirm = useConfirm()
  const [test, setTest] = useState<TestView>()
  // Вопрос с «важностью» сохраняется, когда выбраны и ответ, и важность; до этого выбор живёт здесь
  const [pending, setPending] = useState<Record<number, Pending>>({})
  const [error, setError] = useState<string>()
  // Ответ не сохранился: ошибку показываем прямо у вопроса — внизу длинной страницы её не увидеть
  const [failed, setFailed] = useState<{ id: number; text: string }>()
  // Человек уже согласился начать «день изменений»: пока сервер не ответил, второй раз не спрашиваем
  const editDayStarted = useRef(false)
  const [consenting, whileConsenting] = useBusy()
  // Список вопросов на экране устарел: сервер сказал, что он изменился, а скачать его заново не
  // вышло. Счётчик уже новый, вопросы прежние. Пока список не загрузится, говорим об этом у
  // счётчика (он всегда на виду) и пробуем снова при каждом следующем ответе
  const [stale, setStale] = useState(false)
  const staleNow = useRef(false)
  const [reloading, whileReloading] = useBusy()
  // Тест уже на экране: сбой загрузки тогда не заменяет страницу ошибкой, а помечает список устаревшим
  const shown = useRef(false)
  // Ответы уходят на сервер по одному и в том порядке, в каком человек их дал. Отправленные
  // разом, они могли бы дойти не по порядку: два быстрых нажатия на один вопрос сохранили бы
  // первый выбор вместо второго, а счётчик «отвечено» показал бы число из более раннего ответа.
  // Варианты на время отправки не выключаем: выключенный вариант теряет фокус, и человек,
  // который отвечает с клавиатуры, оказался бы в начале страницы
  const queue = useRef(Promise.resolve())
  const inTurn = (job: () => Promise<void>) => (queue.current = queue.current.then(job).catch(() => undefined))

  const load = useCallback(async () => {
    try {
      const loaded = await api.get<TestView>(`/api/v1/profiles/${id}/questions`)
      setTest(loaded)
      // Вопроса в списке больше нет — начатый по нему выбор забываем. Иначе, когда вопрос вернётся,
      // прежний вариант стоял бы отмеченным, хотя ответ на сервере уже стёрт
      const listed = new Set(loaded.items.map((item) => item.question.id))
      setPending((all) => Object.fromEntries(Object.entries(all).filter(([key]) => listed.has(Number(key)))))
      shown.current = true
      staleNow.current = false
      setStale(false)
    } catch (e) {
      if (shown.current) {
        staleNow.current = true
        setStale(true)
      } else {
        setError(errorText(e))
      }
    }
  }, [id, errorText])

  /**
   * Сервер ответил на отправленный выбор (принял или отказал): на экране снова то, что сохранено.
   * Если человек за это время выбрал другое, его новый выбор не трогаем — он уже стоит в очереди.
   */
  const settle = (questionId: number, sent: Pending) =>
    setPending((all) =>
      all[questionId] === sent ? Object.fromEntries(Object.entries(all).filter(([key]) => Number(key) !== questionId)) : all,
    )

  useOnMount(() => void load())

  if (!test) return error ? <ErrorText>{error}</ErrorText> : <Loading />

  async function choose(question: Question, saved: Pending, change: Pending) {
    const next = { ...saved, ...pending[question.id], ...change }
    const complete = next.value !== undefined && (!question.asksImportance || next.importance !== undefined)
    const edits = test?.edits
    if (complete && edits && !edits.pending && !editDayStarted.current) {
      // Одобренная анкета: первое за день изменение ответа скрывает кандидатов до утра — спрашиваем заранее
      const agreed = await confirm({
        title: t('edits.confirmTitle'),
        text: t('edits.confirmText', { left: edits.left }),
        confirmLabel: t('edits.confirmLabel'),
      })
      if (!agreed) return
      editDayStarted.current = true
    }
    setPending((all) => ({ ...all, [question.id]: next }))
    if (!complete) return
    setError(undefined)
    setFailed(undefined)
    void inTurn(() => save(question, next))
  }

  async function save(question: Question, next: Pending) {
    // Список уже устарел — берём его заново при любом исходе, даже если этот ответ не сохранится
    let reload = staleNow.current
    try {
      const saved = await api.put<AnswerSaved | undefined>(`/api/v1/profiles/${id}/answers/${question.id}`, {
        value: next.value,
        importance: question.asksImportance ? next.importance : null,
      })
      // Счётчики прислал сервер, сам ответ мы знаем — тест заново не загружаем.
      // Раньше каждый ответ стоил двух запросов, и второй скачивал весь тест
      const answer = { value: next.value as number, importance: question.asksImportance ? (next.importance ?? null) : null }
      setTest(
        (before) =>
          before && {
            ...before,
            ...(saved && { total: saved.total, answered: saved.answered, edits: saved.edits }),
            items: before.items.map((item) => (item.question.id === question.id ? { ...item, answer } : item)),
          },
      )
      // Ответ открыл или скрыл другие вопросы — список берём заново. Так же поступаем, если
      // сервер счётчиков не прислал: лишний запрос лучше неверного числа на экране
      if (!saved || saved.listChanged) reload = true
      // Прежний отказ по этому вопросу больше не к месту
      setFailed((before) => (before?.id === question.id ? undefined : before))
    } catch (e) {
      setFailed({ id: question.id, text: errorText(e) })
    }
    if (reload) await load()
    // И после отказа тоже: выбор на экране возвращается к сохранённому, иначе казалось бы, что ответ принят
    settle(question.id, next)
  }

  function reloadList() {
    // В той же очереди, что и ответы: список вопросов меняется строго по порядку
    void whileReloading(() => inTurn(load))
  }

  function giveReligionConsent() {
    void whileConsenting(() =>
      // В той же очереди, что и ответы: список вопросов меняется строго по порядку
      inTurn(async () => {
        setError(undefined)
        try {
          await api.put('/api/v1/consents/RELIGION')
          await load()
        } catch (e) {
          setError(errorText(e))
        }
      }),
    )
  }

  const sections = [...new Set(test.items.map((item) => item.question.section))]
  const scale = Object.entries(texts.quiz.scale).map(([value, text]) => ({ value: Number(value), text }))
  // Пока список устарел, «тест пройден» не говорим: на экране могут быть не все вопросы
  const done = !stale && test.answered === test.total && !test.religionConsentNeeded
  const locked = editsLocked(test.edits)

  return (
    <>
      <PageHead title={t('profile.quiz.title')} lead={t('app.quizLead')} back={{ to: `/profile/${id}`, label: t('profile.open') }} />

      <div className="quiz-progress">
        <span aria-live="polite">{t('profile.quiz.progress', { answered: test.answered, total: test.total })}</span>
        <progress max={test.total || 1} value={test.answered} aria-hidden="true" />
        {stale && (
          <div className="quiz-stale" role="alert">
            <span>{t('profile.quiz.stale')}</span>
            <button className="button small" type="button" disabled={reloading} onClick={reloadList}>
              <RefreshCw aria-hidden="true" />
              {t('ui.retry')}
            </button>
          </div>
        )}
      </div>

      <div className="stack">
        {test.edits && <EditsNote edits={test.edits} where="test" />}
        {test.ownerOnlyHidden && (
          <p className="callout">
            <Lock aria-hidden="true" />
            <span>{t('profile.quiz.ownerOnly')}</span>
          </p>
        )}
        {test.religionConsentNeeded && (
          <div className="consent-prompt">
            <Lock aria-hidden="true" />
            <div>
              <strong>{texts.quiz.sections.RELIGION}</strong>
              <p className="note">{t('profile.quiz.religionConsent')}</p>
            </div>
            <button className="button small" type="button" disabled={consenting} onClick={giveReligionConsent}>
              {t('profile.giveConsent')}
            </button>
          </div>
        )}
        {/* Согласие не записалось: ошибка здесь же, у кнопки, а не внизу длинной страницы */}
        <ErrorText>{error}</ErrorText>
      </div>

      {sections.map((section) => {
        const items = test.items.filter((item) => item.question.section === section)
        return (
          <section key={section} className="quiz-section">
            <h2 className="section-title">
              {texts.quiz.sections[section]}
              <span className="badge">
                {items.filter((item) => item.answer).length}/{items.length}
              </span>
            </h2>
            {items.map(({ question, answer }) => {
              const saved: Pending = answer ? { value: answer.value, importance: answer.importance ?? undefined } : {}
              const current = { ...saved, ...pending[question.id] }
              const options =
                question.kind === 'SCALE5'
                  ? scale
                  : question.options.map((option) => ({
                      value: option.value,
                      text: language === 'ky' ? option.textKy : option.textRu,
                    }))
              const textId = `q${question.id}-text`
              return (
                <article key={question.id} className={`card question ${answer ? 'answered' : ''}`}>
                  <h3 id={textId}>
                    {language === 'ky' ? question.textKy : question.textRu}
                    {answer && <CircleCheck aria-hidden="true" />}
                  </h3>
                  <div className={`options ${question.kind === 'SCALE5' ? 'scale' : ''}`} role="radiogroup" aria-labelledby={textId}>
                    {options.map((option) => (
                      <label key={option.value} className="option">
                        <input
                          type="radio"
                          name={`q${question.id}`}
                          checked={current.value === option.value}
                          disabled={locked}
                          onChange={() => void choose(question, saved, { value: option.value })}
                        />
                        <span>{option.text}</span>
                      </label>
                    ))}
                  </div>
                  {question.asksImportance && (
                    <div className="importance">
                      <span className="field-label" id={`q${question.id}-importance`}>
                        {t('profile.quiz.importance')}
                      </span>
                      <div className="chips" role="radiogroup" aria-labelledby={`q${question.id}-importance ${textId}`}>
                        {Object.entries(texts.quiz.importanceOptions).map(([value, text]) => (
                          <label key={value} className="chip">
                            <input
                              type="radio"
                              name={`q${question.id}-importance`}
                              checked={current.importance === Number(value)}
                              disabled={locked}
                              onChange={() => void choose(question, saved, { importance: Number(value) })}
                            />
                            <span>{text}</span>
                          </label>
                        ))}
                      </div>
                    </div>
                  )}
                  {failed?.id === question.id && <ErrorText>{failed.text}</ErrorText>}
                </article>
              )
            })}
          </section>
        )
      })}

      <div className="stack after-form">
        {done && (
          <p className="ok" role="status">
            {t('profile.quiz.done')}
          </p>
        )}
        <div>
          <Link className={`button ${done ? 'primary' : ''}`} to={`/profile/${id}`}>
            {t('profile.open')}
          </Link>
        </div>
      </div>
    </>
  )
}
