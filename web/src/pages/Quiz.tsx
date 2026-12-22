import { useCallback, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useParams } from 'react-router-dom'
import { api, type Question, type TestView } from '../api'
import { ErrorText, useErrorText, useOnMount, useProfileTexts } from '../ui'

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
  const [test, setTest] = useState<TestView>()
  // Вопрос с «важностью» сохраняется, когда выбраны и ответ, и важность; до этого выбор живёт здесь
  const [pending, setPending] = useState<Record<number, Pending>>({})
  const [error, setError] = useState<string>()

  const load = useCallback(async () => {
    try {
      setTest(await api.get<TestView>(`/api/v1/profiles/${id}/questions`))
    } catch (e) {
      setError(errorText(e))
    }
  }, [id, errorText])

  useOnMount(() => void load())

  if (!test) return error ? <ErrorText>{error}</ErrorText> : <p>{t('common.loading')}</p>

  async function choose(question: Question, saved: Pending, change: Pending) {
    const next = { ...saved, ...pending[question.id], ...change }
    setPending({ ...pending, [question.id]: next })
    if (next.value === undefined || (question.asksImportance && next.importance === undefined)) return
    setError(undefined)
    try {
      await api.put(`/api/v1/profiles/${id}/answers/${question.id}`, {
        value: next.value,
        importance: question.asksImportance ? next.importance : null,
      })
      // Ответ мог открыть или скрыть другие вопросы — список берём заново
      await load()
    } catch (e) {
      setError(errorText(e))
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

  return (
    <>
      <h2>{t('profile.quiz.title')}</h2>
      <p className="note" aria-live="polite">
        {t('profile.quiz.progress', { answered: test.answered, total: test.total })}
      </p>
      <progress max={test.total} value={test.answered} />
      {test.ownerOnlyHidden && <p className="note">{t('profile.quiz.ownerOnly')}</p>}
      {test.religionConsentNeeded && (
        <p className="note">
          {t('profile.quiz.religionConsent')}{' '}
          <button className="button small" type="button" onClick={() => void giveReligionConsent()}>
            {t('profile.giveConsent')}
          </button>
        </p>
      )}
      {sections.map((section) => (
        <section key={section}>
          <h3>{texts.quiz.sections[section]}</h3>
          {test.items
            .filter((item) => item.question.section === section)
            .map(({ question, answer }) => {
              const saved: Pending = answer ? { value: answer.value, importance: answer.importance ?? undefined } : {}
              const current = { ...saved, ...pending[question.id] }
              const options =
                question.kind === 'SCALE5'
                  ? scale
                  : question.options.map((option) => ({
                      value: option.value,
                      text: i18n.language === 'ky' ? option.textKy : option.textRu,
                    }))
              return (
                <fieldset key={question.id} className={answer ? 'answered' : undefined}>
                  <legend>{i18n.language === 'ky' ? question.textKy : question.textRu}</legend>
                  {options.map((option) => (
                    <label key={option.value} className="check">
                      <input
                        type="radio"
                        name={`q${question.id}`}
                        checked={current.value === option.value}
                        onChange={() => void choose(question, saved, { value: option.value })}
                      />
                      <span>{option.text}</span>
                    </label>
                  ))}
                  {question.asksImportance && (
                    <div className="importance">
                      <small>{t('profile.quiz.importance')}</small>
                      {Object.entries(texts.quiz.importanceOptions).map(([value, text]) => (
                        <label key={value} className="check">
                          <input
                            type="radio"
                            name={`q${question.id}-importance`}
                            checked={current.importance === Number(value)}
                            onChange={() => void choose(question, saved, { importance: Number(value) })}
                          />
                          <span>{text}</span>
                        </label>
                      ))}
                    </div>
                  )}
                </fieldset>
              )
            })}
        </section>
      ))}
      <ErrorText>{error}</ErrorText>
      {test.answered === test.total && !test.religionConsentNeeded && <p className="ok">{t('profile.quiz.done')}</p>}
      <p>
        <Link to={`/profile/${id}`}>{t('profile.open')}</Link>
      </p>
    </>
  )
}
