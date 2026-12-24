import { useEffect, useState, type FormEvent, type ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { Flag } from 'lucide-react'
import { api, type CandidateProfile, type MatchCard, type PairedProfile, type TestView, type Topic } from './api'
import { AvatarMark } from './brand'
import { fieldText } from './profileText'
import { ErrorText, Ring, useAgeText, useErrorText, useLanguage, useProfileTexts } from './ui'

// Общие части экранов «Кандидаты» и «Мои пары»: сведения о человеке, карточка совпадения, жалоба.

/**
 * Тексты вопросов теста по номеру — чтобы назвать тему карточки словами.
 *
 * Хук вызывает страница, один раз, и передаёт ответ во все карточки. Раньше его вызывала каждая
 * карточка: на пять кандидатов уходило пять одинаковых запросов за всем тестом на двух языках —
 * это самый тяжёлый ответ сервера.
 * Номер своей анкеты страница узнаёт не сразу, поэтому запрос уходит, когда номер появился.
 */
export function useQuestionTexts(profileId: number | undefined) {
  const language = useLanguage()
  const [texts, setTexts] = useState<Record<number, { ru: string; ky: string }>>({})

  useEffect(() => {
    if (!profileId) return
    // Страницу могли закрыть раньше, чем пришёл ответ: тогда он уже никому не нужен
    let wanted = true
    api
      .get<TestView>(`/api/v1/profiles/${profileId}/questions`)
      .then((view) => {
        if (!wanted) return
        setTexts(Object.fromEntries(view.items.map(({ question }) => [question.id, { ru: question.textRu, ky: question.textKy }])))
      })
      // Без текстов вопросов карточка покажет названия разделов
      .catch(() => undefined)
    return () => {
      wanted = false
    }
  }, [profileId])

  return (id: number) => texts[id]?.[language]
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

/**
 * Шапка карточки человека: знак вместо фото, заголовок, возраст с ростом и кольцо с процентом.
 *
 * Уровни заголовков идут подряд, без пропусков: страница — h1, карточка человека — h2, блоки
 * внутри карточки (темы совпадения, жалоба, вопрос о встрече) — h3. По заголовкам страницу
 * листает программа чтения с экрана, и пропущенный уровень выглядит для неё как потерянный раздел.
 */
export function PersonHead(props: { title: string; profile?: CandidateProfile; percent?: number; children?: ReactNode }) {
  const { t } = useTranslation()
  const ageText = useAgeText()
  const { profile, percent } = props
  return (
    <div className="candidate-head">
      <AvatarMark />
      <div>
        <h2>{props.title}</h2>
        {profile && (
          <p className="note">
            {ageText(profile.age)}
            {profile.heightCm ? ` · ${t('match.height', { cm: profile.heightCm })}` : ''}
          </p>
        )}
        {props.children}
      </div>
      {percent !== undefined && <Ring percent={percent} label={t('match.percent', { percent })} />}
    </div>
  )
}

/** Темы карточки совпадения. Сам процент показывает кольцо в шапке карточки. */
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
      {groups
        .filter(([, topics]) => topics.length > 0)
        .map(([title, topics, tone]) => (
          <div key={title} className={tone}>
            <h3>{title}</h3>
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
  'region', 'birthRegion', 'education', 'workField', 'maritalStatus', 'children', 'languages', 'preferredLanguage',
  'readyToMarry', 'futureLiving', 'topValues',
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
    if (paired.weightKg) rows.push([t('match.facts.weight'), t('match.weight', { kg: paired.weightKg })])
    if (paired.school) rows.push([t('match.facts.school'), paired.school])
    if (paired.occupation) rows.push([t('match.facts.occupation'), paired.occupation])
    if (paired.about) rows.push([t('match.facts.about'), paired.about])
  }
  return (
    <dl className="facts">
      {rows.map(([label, value]) => (
        <div key={label}>
          <dt>{label}</dt>
          <dd>{value}</dd>
        </div>
      ))}
    </dl>
  )
}

const reasons = ['PRESSURE', 'FAKE', 'HID_MARRIAGE', 'MONEY', 'CONTACT', 'OTHER'] as const

export function ReportForm({ profileNumber, onDone, onCancel }: { profileNumber: number; onDone: () => void; onCancel: () => void }) {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [reason, setReason] = useState<string>(reasons[0])
  const [text, setText] = useState('')
  const [error, setError] = useState<string>()
  // Пока жалоба отправляется, кнопка выключена: два нажатия подряд не дадут двух жалоб
  const [busy, setBusy] = useState(false)

  async function submit(event: FormEvent) {
    event.preventDefault()
    if (busy) return
    setError(undefined)
    setBusy(true)
    try {
      await api.post('/api/v1/reports', { profileNumber, reason, text })
      onDone()
    } catch (e) {
      setError(errorText(e))
      setBusy(false)
    }
  }

  return (
    <form className="report" onSubmit={(event) => void submit(event)}>
      <h3>
        <Flag aria-hidden="true" />
        {t('report.title', { id: profileNumber })}
      </h3>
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
        <button className="button primary" type="submit" disabled={busy}>
          {t('report.send')}
        </button>
        <button className="button quiet" type="button" onClick={onCancel}>
          {t('report.cancel')}
        </button>
      </span>
    </form>
  )
}
