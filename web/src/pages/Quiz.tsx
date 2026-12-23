import { useCallback, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useParams } from 'react-router-dom'
import { CircleCheck, Lock } from 'lucide-react'
import { api, type Question, type TestView } from '../api'
import { EditsNote, editsLocked, ErrorText, Loading, PageHead, useConfirm, useErrorText, useOnMount, useProfileTexts } from '../ui'

interface Pending {
  value?: number
  importance?: number
}

/** Тест ценностей. Каждый ответ сохраняется сразу; тест можно закрыть и продолжить позже. */
export default function Quiz() {
  const { id } = useParams()
  const { t, i18n } = useTranslation()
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

  const load = useCallback(async () => {
    try {
      setTest(await api.get<TestView>(`/api/v1/profiles/${id}/questions`))
    } catch (e) {
      setError(errorText(e))
    }
  }, [id, errorText])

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
    try {
      await api.put(`/api/v1/profiles/${id}/answers/${question.id}`, {
        value: next.value,
        importance: question.asksImportance ? next.importance : null,
      })
      // Ответ мог открыть или скрыть другие вопросы — список берём заново
      await load()
    } catch (e) {
      // Выбор на экране возвращаем к сохранённому: иначе казалось бы, что ответ принят
      setPending((all) => Object.fromEntries(Object.entries(all).filter(([key]) => Number(key) !== question.id)))
      setFailed({ id: question.id, text: errorText(e) })
    }
  }

  async function giveReligionConsent() {
    try {
      await api.put('/api/v1/consents/RELIGION')
      await load()
    } catch (e) {
      setError(errorText(e))
    }
  }

  const sections = [...new Set(test.items.map((item) => item.question.section))]
  const scale = Object.entries(texts.quiz.scale).map(([value, text]) => ({ value: Number(value), text }))
  const done = test.answered === test.total && !test.religionConsentNeeded
  const locked = editsLocked(test.edits)

  return (
    <>
      <PageHead title={t('profile.quiz.title')} lead={t('app.quizLead')} back={{ to: `/profile/${id}`, label: t('profile.open') }} />

      <div className="quiz-progress">
        <span aria-live="polite">{t('profile.quiz.progress', { answered: test.answered, total: test.total })}</span>
        <progress max={test.total || 1} value={test.answered} aria-hidden="true" />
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
            <button className="button small" type="button" onClick={() => void giveReligionConsent()}>
              {t('profile.giveConsent')}
            </button>
          </div>
        )}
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
                      text: i18n.language === 'ky' ? option.textKy : option.textRu,
                    }))
              const textId = `q${question.id}-text`
              return (
                <article key={question.id} className={`card question ${answer ? 'answered' : ''}`}>
                  <h3 id={textId}>
                    {i18n.language === 'ky' ? question.textKy : question.textRu}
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
        <ErrorText>{error}</ErrorText>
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
