import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { api, ApiError, type ProfileFields, type ProfileView, type Purpose } from '../api'
import { ErrorText, useErrorText, useOnMount, useProfileTexts } from '../ui'

type Options = Record<string, string>
type FieldErrors = Record<string, string>

// Анкета сохраняется сама через секунду после последнего изменения: человек может закрыть
// страницу и продолжить позже, кнопки «Сохранить» нет.
const AUTOSAVE_DELAY_MS = 800

export default function Profile() {
  const { id } = useParams()
  const { t } = useTranslation()
  const texts = useProfileTexts()
  const errorText = useErrorText()
  const navigate = useNavigate()
  const [profile, setProfile] = useState<ProfileView>()
  const [fields, setFields] = useState<ProfileFields>()
  const [consents, setConsents] = useState<Purpose[]>([])
  const [saveState, setSaveState] = useState<'saved' | 'saving' | 'notSaved'>('saved')
  const [fieldErrors, setFieldErrors] = useState<FieldErrors>({})
  const [missing, setMissing] = useState<string[]>([])
  const [error, setError] = useState<string>()
  const timer = useRef<number | undefined>(undefined)
  const latest = useRef<ProfileFields | undefined>(undefined)

  const load = useCallback(async () => {
    try {
      const [view, mine] = await Promise.all([
        api.get<ProfileView>(`/api/v1/profiles/${id}`),
        api.get<{ purpose: Purpose }[]>('/api/v1/consents'),
      ])
      setProfile(view)
      setFields(view.fields)
      setConsents(mine.map((consent) => consent.purpose))
    } catch (e) {
      setError(errorText(e))
    }
  }, [id, errorText])

  useOnMount(() => void load())
  useEffect(() => () => window.clearTimeout(timer.current), [])

  if (!profile || !fields) return error ? <ErrorText>{error}</ErrorText> : <p>{t('common.loading')}</p>

  const owner = profile.access === 'OWNER'
  const editable = profile.access !== 'REPRESENTATIVE_VIEW' && profile.status !== 'SUBMITTED'

  async function save(draft: ProfileFields) {
    setSaveState('saving')
    try {
      await api.put<ProfileView>(`/api/v1/profiles/${id}`, draft)
      setFieldErrors({})
      setError(undefined)
      // Пока шёл запрос, человек мог печатать дальше — тогда «сохранено» покажет следующий запрос
      if (latest.current === draft) setSaveState('saved')
    } catch (e) {
      setSaveState('notSaved')
      if (e instanceof ApiError && e.fields.length > 0) {
        setFieldErrors(Object.fromEntries(e.fields.map((item) => [item.field, item.code])))
      } else {
        setError(errorText(e))
      }
    }
  }

  function change<K extends keyof ProfileFields>(key: K, value: ProfileFields[K]) {
    if (!fields) return
    const draft = { ...fields, [key]: value }
    setFields(draft)
    latest.current = draft
    setMissing([])
    setSaveState('saving')
    window.clearTimeout(timer.current)
    timer.current = window.setTimeout(() => void save(draft), AUTOSAVE_DELAY_MS)
  }

  async function giveConsent(purpose: Purpose) {
    try {
      await api.put(`/api/v1/consents/${purpose}`)
      setConsents([...consents, purpose])
    } catch (e) {
      setError(errorText(e))
    }
  }

  async function submit() {
    setError(undefined)
    window.clearTimeout(timer.current)
    try {
      if (latest.current) await api.put(`/api/v1/profiles/${id}`, latest.current)
      setProfile(await api.post<ProfileView>(`/api/v1/profiles/${id}/submit`))
      setMissing([])
    } catch (e) {
      if (e instanceof ApiError && e.code === 'profile.incomplete') {
        const errors = texts.fieldErrors as Record<string, string>
        const names = texts.fields as Record<string, string>
        setMissing(e.fields.map((item) => (item.field === '_' ? errors[item.code] : names[item.field]) ?? item.code))
      } else {
        setError(errorText(e))
      }
    }
  }

  async function setHidden(hidden: boolean) {
    try {
      setProfile(await api.put<ProfileView>(`/api/v1/profiles/${id}/hidden`, { hidden }))
    } catch (e) {
      setError(errorText(e))
    }
  }

  async function remove() {
    if (!window.confirm(t('profile.deleteConfirm'))) return
    try {
      await api.delete(`/api/v1/profiles/${id}`)
      navigate('/cabinet')
    } catch (e) {
      setError(errorText(e))
    }
  }

  const common = { fields, change, editable, errors: fieldErrors }
  const options = texts.options

  return (
    <>
      <h2>{t('profile.number', { id: profile.id })}</h2>
      <p className="note">
        {t(`profile.status.${profile.status}`)}
        {editable && <> · {t(`profile.${saveState}`)}</>}
        {' · '}
        <Link to={`/profile/${profile.id}/test`}>{t('profile.test')}</Link>
        {owner && (
          <>
            {' · '}
            <Link to={`/profile/${profile.id}/photos`}>{t('photos.title')}</Link>
          </>
        )}
      </p>
      {profile.access === 'REPRESENTATIVE_VIEW' && <p className="note">{t('profile.readOnly')}</p>}
      {profile.access === 'REPRESENTATIVE_EDIT' && <p className="note">{t('profile.relatives.limitedNote')}</p>}
      {profile.status === 'SUBMITTED' && <p className="note">{t('profile.underReview')}</p>}
      {profile.status === 'RETURNED' && (
        <p className="error">
          {t('profile.returned')} {profile.returnReason}
        </p>
      )}
      {profile.hidden && <p className="note">{t('profile.hiddenNote')}</p>}

      <form onSubmit={(event) => event.preventDefault()}>
        <fieldset>
          <legend>{texts.sections[1]}</legend>
          <Text name="name" {...common} hint={texts.hints.name} />
          <Choice name="sex" options={options.sex} {...common} locked={profile.status === 'APPROVED'} />
          <Text name="birthDate" type="date" {...common} locked={profile.status === 'APPROVED'} />
          <Numeric name="heightCm" {...common} />
          <Numeric name="weightKg" {...common} />
        </fieldset>
        <fieldset>
          <legend>{texts.sections[2]}</legend>
          <Choice name="region" options={options.region} {...common} />
          <Text name="district" {...common} />
          <Choice name="birthRegion" options={options.region} {...common} />
        </fieldset>
        <fieldset>
          <legend>{texts.sections[3]}</legend>
          <Choice name="education" options={options.education} {...common} />
          <Text name="school" {...common} />
          <Choice name="workField" options={options.workField} {...common} />
          <Text name="occupation" {...common} />
          <Many name="languages" options={options.languages} {...common} />
        </fieldset>
        <fieldset>
          <legend>{texts.sections[4]}</legend>
          <Choice name="maritalStatus" options={options.maritalStatus} {...common} />
          <Choice name="children" options={options.children} {...common} />
          <Choice name="readyToMarry" options={options.readyToMarry} {...common} />
          <Choice name="futureLiving" options={options.futureLiving} {...common} />
        </fieldset>
        <fieldset>
          <legend>{texts.sections[5]}</legend>
          <Many name="topValues" options={options.topValues} {...common} hint={texts.hints.topValues} max={3} />
          <Choice name="ownMeans" options={options.ownMeans} {...common} />
          <Choice name="partnerMeans" options={options.partnerMeans} {...common} />
        </fieldset>
        <fieldset>
          <legend>{texts.sections[6]}</legend>
          <Numeric name="partnerAgeFrom" {...common} />
          <Numeric name="partnerAgeTo" {...common} />
          <Many name="partnerMarital" options={options.maritalStatus} {...common} />
          <Choice
            name="partnerWithChildren"
            options={options.yesNo}
            {...common}
            fields={{ ...fields, partnerWithChildren: fields.partnerWithChildren === null ? null : String(fields.partnerWithChildren) } as never}
            change={((key: 'partnerWithChildren', value: string | null) => change(key, value === null ? null : value === 'true')) as never}
          />
          {owner &&
            (consents.includes('RELIGION') ? (
              <Many name="partnerReligionLevels" options={options.religion} {...common} emptyAsNull />
            ) : (
              <ConsentPrompt purpose="RELIGION" label={texts.fields.partnerReligionLevels} onGive={giveConsent} disabled={!editable} />
            ))}
          <Many name="partnerRegions" options={options.region} {...common} />
        </fieldset>
        <fieldset>
          <legend>{texts.sections[7]}</legend>
          <Text name="about" multiline {...common} hint={texts.hints.about} />
          {owner &&
            (consents.includes('HEALTH') ? (
              <Text name="healthNote" multiline {...common} hint={texts.hints.healthNote} />
            ) : (
              <ConsentPrompt purpose="HEALTH" label={texts.fields.healthNote} onGive={giveConsent} disabled={!editable} />
            ))}
        </fieldset>
      </form>

      {missing.length > 0 && (
        <div className="error" role="alert">
          {t('profile.missing')}
          <ul>
            {missing.map((name) => (
              <li key={name}>{name}</li>
            ))}
          </ul>
        </div>
      )}
      <ErrorText>{error}</ErrorText>

      {owner && (profile.status === 'DRAFT' || profile.status === 'RETURNED') && (
        <>
          <p className="note">{t('profile.submitHint')}</p>
          <button className="button" type="button" onClick={() => void submit()}>
            {t('profile.submit')}
          </button>
        </>
      )}
      <div className="actions">
        {owner && profile.status === 'APPROVED' && (
          <button className="button small" type="button" onClick={() => void setHidden(!profile.hidden)}>
            {profile.hidden ? t('profile.show') : t('profile.hide')}
          </button>
        )}
        {profile.access !== 'REPRESENTATIVE_VIEW' && (
          <button className="button small" type="button" onClick={() => void remove()}>
            {t('profile.delete')}
          </button>
        )}
        <Link to="/cabinet">{t('cabinet.title')}</Link>
      </div>
    </>
  )
}

interface Common<K extends keyof ProfileFields> {
  name: K
  fields: ProfileFields
  change: (key: K, value: never) => void
  editable: boolean
  errors: FieldErrors
  hint?: string
  locked?: boolean
}

function Row({ name, errors, hint, children }: { name: string; errors: FieldErrors; hint?: string; children: ReactNode }) {
  const texts = useProfileTexts()
  const error = errors[name]
  return (
    <label className="field">
      <span>{(texts.fields as Record<string, string>)[name]}</span>
      {children}
      {hint && <small>{hint}</small>}
      {error && <small className="field-error">{(texts.fieldErrors as Record<string, string>)[error] ?? error}</small>}
    </label>
  )
}

function Text<K extends 'name' | 'district' | 'school' | 'occupation' | 'about' | 'healthNote' | 'birthDate'>(
  props: Common<K> & { type?: string; multiline?: boolean },
) {
  const { name, fields, change, editable, locked, multiline, type } = props
  const value = fields[name] ?? ''
  const onChange = (text: string) => change(name, (text === '' ? null : text) as never)
  const disabled = !editable || locked
  return (
    <Row {...props}>
      {multiline ? (
        <textarea name={name} rows={4} value={value} disabled={disabled} onChange={(e) => onChange(e.target.value)} />
      ) : (
        <input name={name} type={type ?? 'text'} value={value} disabled={disabled} onChange={(e) => onChange(e.target.value)} />
      )}
    </Row>
  )
}

function Numeric<K extends 'heightCm' | 'weightKg' | 'partnerAgeFrom' | 'partnerAgeTo'>(props: Common<K>) {
  const { name, fields, change, editable } = props
  return (
    <Row {...props}>
      <input
        name={name}
        type="number"
        inputMode="numeric"
        value={fields[name] ?? ''}
        disabled={!editable}
        onChange={(e) => change(name, (e.target.value === '' ? null : Number(e.target.value)) as never)}
      />
    </Row>
  )
}

function Choice<K extends keyof ProfileFields>(props: Common<K> & { options: Options }) {
  const { name, fields, change, editable, locked, options } = props
  return (
    <Row {...props}>
      <select
        name={name}
        value={(fields[name] as string | null) ?? ''}
        disabled={!editable || locked}
        onChange={(e) => change(name, (e.target.value === '' ? null : e.target.value) as never)}
      >
        <option value="">—</option>
        {Object.entries(options).map(([value, label]) => (
          <option key={value} value={value}>
            {label}
          </option>
        ))}
      </select>
    </Row>
  )
}

function Many<K extends 'languages' | 'topValues' | 'partnerMarital' | 'partnerReligionLevels' | 'partnerRegions'>(
  props: Common<K> & { options: Options; max?: number; emptyAsNull?: boolean },
) {
  const { name, fields, change, editable, options, max, emptyAsNull, errors, hint } = props
  const texts = useProfileTexts()
  const selected: string[] = fields[name] ?? []
  const error = errors[name]

  function toggle(value: string, on: boolean) {
    const next = on ? [...selected, value] : selected.filter((item) => item !== value)
    change(name, (next.length === 0 && emptyAsNull ? null : next) as never)
  }

  return (
    <div className="field" role="group" aria-label={(texts.fields as Record<string, string>)[name]}>
      <span>{(texts.fields as Record<string, string>)[name]}</span>
      <div className="chips">
        {Object.entries(options).map(([value, label]) => {
          const on = selected.includes(value)
          return (
            <label key={value} className="chip">
              <input
                type="checkbox"
                name={`${name}.${value}`}
                checked={on}
                disabled={!editable || (!on && max !== undefined && selected.length >= max)}
                onChange={(e) => toggle(value, e.target.checked)}
              />
              <span>{label}</span>
            </label>
          )
        })}
      </div>
      {hint && <small>{hint}</small>}
      {error && <small className="field-error">{(texts.fieldErrors as Record<string, string>)[error] ?? error}</small>}
    </div>
  )
}

function ConsentPrompt(props: { purpose: Purpose; label: string; onGive: (purpose: Purpose) => Promise<void>; disabled: boolean }) {
  const { t } = useTranslation()
  return (
    <div className="field">
      <span>{props.label}</span>
      <small>
        {t('profile.consentNeeded')} «{t(`purpose.${props.purpose}`)}»
      </small>
      <button className="button small" type="button" disabled={props.disabled} onClick={() => void props.onGive(props.purpose)}>
        {t('profile.giveConsent')}
      </button>
    </div>
  )
}
