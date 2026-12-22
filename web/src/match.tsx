import { useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { api, type CandidateProfile, type MatchCard, type PairedProfile, type TestView, type Topic } from './api'
import { fieldText } from './profileText'
import { ErrorText, useErrorText, useOnMount, useProfileTexts } from './ui'

// Общие части экранов «Кандидаты» и «Мои пары»: сведения о человеке, карточка совпадения, жалоба.

/** Тексты вопросов теста по номеру — чтобы назвать тему карточки словами. */
export function useQuestionTexts(profileId: number | undefined) {
  const { i18n } = useTranslation()
  const [texts, setTexts] = useState<Record<number, { ru: string; ky: string }>>({})

  useOnMount(() => {
    if (!profileId) return
    api
      .get<TestView>(`/api/v1/profiles/${profileId}/questions`)
      .then((view) =>
        setTexts(Object.fromEntries(view.items.map(({ question }) => [question.id, { ru: question.textRu, ky: question.textKy }]))),
      )
      // Без текстов вопросов карточка покажет названия разделов
      .catch(() => undefined)
  })

  return (id: number) => texts[id]?.[i18n.language === 'ky' ? 'ky' : 'ru']
}

function useTopicText(questionText: (id: number) => string | undefined) {
  const { t } = useTranslation()
  return (topic: Topic): string => {
    const question = topic.questionId ? questionText(topic.questionId) : undefined
    if (question) return question
    if (topic.item) return t(`match.items.${topic.item}`, { defaultValue: t(`match.sections.${topic.section}`) })
    return t(`match.sections.${topic.section}`)
  }
}

export function MatchBlock({ match, questionText }: { match: MatchCard; questionText: (id: number) => string | undefined }) {
  const { t } = useTranslation()
  const topicText = useTopicText(questionText)
  const groups: [string, Topic[], string?][] = [
    [t('match.redFlags'), match.redFlags, 'warning'],
    [t('match.similar'), match.similar],
    [t('match.different'), match.different],
    [t('match.talkAbout'), match.talkAbout],
  ]
  return (
    <div className="match">
      <p className="percent">{t('match.percent', { percent: match.percent })}</p>
      {groups
        .filter(([, topics]) => topics.length > 0)
        .map(([title, topics, tone]) => (
          <div key={title} className={tone}>
            <h4>{title}</h4>
            <ul>
              {topics.map((topic) => (
                <li key={`${topic.section}-${topic.questionId}-${topic.item}`}>{topicText(topic)}</li>
              ))}
            </ul>
          </div>
        ))}
    </div>
  )
}

const generalFacts = [
  'region', 'birthRegion', 'education', 'workField', 'maritalStatus', 'children', 'languages', 'readyToMarry',
  'futureLiving', 'topValues',
] as const

/** Сведения о кандидате: только то, что отдал сервер. Имени и фото у кандидата нет. */
export function CandidateFacts({ profile, paired }: { profile: CandidateProfile; paired?: PairedProfile }) {
  const { t } = useTranslation()
  const texts = useProfileTexts()
  const rows: [string, string][] = []
  if (paired?.name) rows.push([t('match.facts.name'), paired.name])
  for (const key of generalFacts) {
    const text = fieldText(texts, key, profile[key])
    if (text) rows.push([t(`match.facts.${key}`), text])
  }
  if (paired) {
    if (paired.district) rows.push([t('match.facts.district'), paired.district])
    if (paired.weightKg) rows.push([t('match.facts.weight'), `${paired.weightKg} кг`])
    if (paired.school) rows.push([t('match.facts.school'), paired.school])
    if (paired.occupation) rows.push([t('match.facts.occupation'), paired.occupation])
    if (paired.about) rows.push([t('match.facts.about'), paired.about])
  }
  return (
    <>
      <p className="note">
        {t('match.age', { age: profile.age })}
        {profile.heightCm ? ` · ${t('match.height', { cm: profile.heightCm })}` : ''}
      </p>
      <dl className="facts">
        {rows.map(([label, value]) => (
          <div key={label}>
            <dt>{label}</dt>
            <dd>{value}</dd>
          </div>
        ))}
      </dl>
    </>
  )
}

const reasons = ['PRESSURE', 'FAKE', 'HID_MARRIAGE', 'MONEY', 'CONTACT', 'OTHER'] as const

export function ReportForm({ profileNumber, onDone, onCancel }: { profileNumber: number; onDone: () => void; onCancel: () => void }) {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [reason, setReason] = useState<string>(reasons[0])
  const [text, setText] = useState('')
  const [error, setError] = useState<string>()

  async function submit(event: FormEvent) {
    event.preventDefault()
    setError(undefined)
    try {
      await api.post('/api/v1/reports', { profileNumber, reason, text })
      onDone()
    } catch (e) {
      setError(errorText(e))
    }
  }

  return (
    <form className="report" onSubmit={(event) => void submit(event)}>
      <h4>{t('report.title', { id: profileNumber })}</h4>
      <p className="note">{t('report.lead')}</p>
      <label className="field">
        <span>{t('report.reason')}</span>
        <select name="reason" value={reason} onChange={(event) => setReason(event.target.value)}>
          {reasons.map((value) => (
            <option key={value} value={value}>
              {t(`report.reasons.${value}`)}
            </option>
          ))}
        </select>
      </label>
      <label className="field">
        <span>{t('report.text')}</span>
        <textarea name="text" maxLength={1000} value={text} onChange={(event) => setText(event.target.value)} />
      </label>
      <ErrorText>{error}</ErrorText>
      <span className="actions">
        <button className="button" type="submit">
          {t('report.send')}
        </button>
        <button className="button small" type="button" onClick={onCancel}>
          {t('report.cancel')}
        </button>
      </span>
    </form>
  )
}
