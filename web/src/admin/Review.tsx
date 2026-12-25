import { useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { useNavigate, useParams } from 'react-router-dom'
import { Check, Eye, Lock, TriangleAlert, Undo2 } from 'lucide-react'
import { api, type PhotoItem, type ProfileFields } from '../api'
import { fieldOrder, fieldText } from '../profileText'
import { ageOn } from '../text'
import { ErrorText, Loading, PageHead, useAgeText, useBusy, useConfirm, useDateText, useErrorText, useOnMount, useProfileTexts } from '../ui'
import { useAdmin } from './context'

interface Detail {
  id: number
  relativeStarted: boolean
  hasHealthNote: boolean
  fields: ProfileFields
}

interface TestCheck {
  tooFast: boolean
  sameAnswers: boolean
  seconds: number
}

/** Одна анкета на проверке: фото рядом с селфи, сама анкета и решение — одобрить или вернуть. */
export default function Review() {
  const id = Number(useParams().id)
  const { t } = useTranslation()
  const { chief, refreshWork } = useAdmin()
  const texts = useProfileTexts()
  const errorText = useErrorText()
  const confirm = useConfirm()
  const navigate = useNavigate()
  const dateText = useDateText()
  const ageText = useAgeText()
  const [detail, setDetail] = useState<Detail>()
  const [age, setAge] = useState<number>()
  const [photos, setPhotos] = useState<PhotoItem[]>([])
  const [health, setHealth] = useState<string>()
  const [check, setCheck] = useState<TestCheck>()
  const [returning, setReturning] = useState(false)
  const [reason, setReason] = useState('')
  const [error, setError] = useState<string>()
  const [busy, run] = useBusy()

  useOnMount(() => {
    // Подсказка, а не решение: тест пройден слишком быстро или ответы одинаковые. Запрашиваем её
    // одновременно с анкетой, а не после неё; не пришла — анкета открывается без подсказки
    api
      .get<TestCheck>(`/api/admin/v1/profiles/${id}/test-check`)
      .then(setCheck)
      .catch(() => undefined)
    void (async () => {
      try {
        const [profile, items] = await Promise.all([
          api.get<Detail>(`/api/admin/v1/reviews/${id}`),
          api.get<PhotoItem[]>(`/api/admin/v1/profiles/${id}/photos`),
        ])
        setDetail(profile)
        setPhotos(items)
        if (profile.fields.birthDate) setAge(ageOn(profile.fields.birthDate, new Date()))
      } catch (e) {
        setError(errorText(e))
      }
    })()
  })

  async function act(action: () => Promise<unknown>) {
    await run(async () => {
      setError(undefined)
      try {
        await action()
        refreshWork()
        navigate('/admin/reviews')
      } catch (e) {
        setError(errorText(e))
      }
    })
  }

  async function approve() {
    const agreed = await confirm({
      title: t('adm.reviews.approveTitle', { id }),
      text: t('adm.reviews.approveText'),
      confirmLabel: t('review.approve'),
    })
    if (agreed) await act(() => api.post(`/api/admin/v1/reviews/${id}/approve`))
  }

  async function showHealth() {
    try {
      setHealth((await api.get<{ healthNote: string }>(`/api/admin/v1/reviews/${id}/health`)).healthNote)
    } catch (e) {
      setError(errorText(e))
    }
  }

  function giveBack(event: FormEvent) {
    event.preventDefault()
    void act(() => api.post(`/api/admin/v1/reviews/${id}/return`, { reason }))
  }

  const back = { to: '/admin/reviews', label: t('review.back') }
  if (!detail) {
    return (
      <>
        <PageHead title={t('profile.number', { id })} back={back} />
        {error ? <ErrorText>{error}</ErrorText> : <Loading />}
      </>
    )
  }
  const selfie = photos.find((photo) => photo.selfie)
  const pictures = photos.filter((photo) => !photo.selfie)

  // Дату рождения показываем по-человечески и сразу с возрастом: его сверяют с фото
  function value(key: (typeof fieldOrder)[number]): string {
    const birthDate = detail?.fields.birthDate
    if (key === 'birthDate' && birthDate) {
      return age === undefined ? dateText(birthDate) : `${dateText(birthDate)} · ${ageText(age)}`
    }
    return fieldText(texts, key, detail?.fields[key]) || '—'
  }

  return (
    <>
      <PageHead title={t('profile.number', { id })} back={back} />
      <div className="review">
        <section className="card stack" aria-labelledby="photos-title">
          <h2 className="section-title" id="photos-title">
            {t('adm.reviews.photos')}
          </h2>
          <p className="note">{t('adm.reviews.photosLead')}</p>
          <div className="photo-grid review-photos">
            {pictures.map((photo, index) => (
              <figure key={photo.id}>
                <img src={`/api/admin/v1/photos/${photo.id}`} alt={t('adm.reviews.photo', { number: index + 1 })} />
                <figcaption>{t('adm.reviews.photo', { number: index + 1 })}</figcaption>
              </figure>
            ))}
            <figure className="selfie">
              {selfie?.present ? <img src={`/api/admin/v1/photos/${selfie.id}`} alt={t('review.selfie')} /> : <span>{t('review.noSelfie')}</span>}
              <figcaption>{t('review.selfie')}</figcaption>
            </figure>
          </div>
          {pictures.length === 0 && <p className="note">{t('adm.reviews.noPhotos')}</p>}
          {detail.relativeStarted && <p className="callout accent">{t('review.relativeStarted')}</p>}
          {check?.tooFast && (
            <p className="callout warn">
              <TriangleAlert aria-hidden="true" />
              <span>{t('tools.testFast', { seconds: check.seconds })}</span>
            </p>
          )}
          {check?.sameAnswers && (
            <p className="callout warn">
              <TriangleAlert aria-hidden="true" />
              <span>{t('tools.testSame')}</span>
            </p>
          )}
        </section>

        <section className="card stack" aria-labelledby="form-title">
          <h2 className="section-title" id="form-title">
            {t('adm.reviews.form')}
          </h2>
          <dl className="facts">
            {fieldOrder.map((key) => (
              <div key={key}>
                <dt>{(texts.fields as Record<string, string>)[key]}</dt>
                <dd>{value(key)}</dd>
              </div>
            ))}
          </dl>
          {detail.hasHealthNote &&
            (health !== undefined ? (
              <p className="callout">
                <span>
                  <strong>{t('review.health')}:</strong> {health}
                </span>
              </p>
            ) : chief ? (
              <button className="button small" type="button" onClick={() => void showHealth()}>
                <Eye aria-hidden="true" />
                {t('review.healthShow')}
              </button>
            ) : (
              <p className="callout">
                <Lock aria-hidden="true" />
                <span>{t('review.healthHidden')}</span>
              </p>
            ))}
        </section>

        {/* Решение — узкая полоса у нижнего края экрана: она видна, пока менеджер читает анкету */}
        <section className="card decision" aria-label={t('adm.reviews.decision')}>
          <ErrorText>{error}</ErrorText>
          {!returning && (
            <div className="actions">
              <button className="button deep" type="button" disabled={busy} onClick={() => void approve()}>
                <Check aria-hidden="true" />
                {t('review.approve')}
              </button>
              <button className="button" type="button" disabled={busy} onClick={() => setReturning(true)}>
                <Undo2 aria-hidden="true" />
                {t('adm.reviews.giveBackShort')}
              </button>
            </div>
          )}
          {returning && (
            <form className="stack" onSubmit={giveBack}>
              <h2 className="step-title">{t('review.returnTitle')}</h2>
              <label className="field">
                <span>{t('review.reason')}</span>
                <textarea name="reason" rows={3} value={reason} maxLength={500} onChange={(e) => setReason(e.target.value)} required autoFocus />
                <small>{t('adm.reviews.returnHint')}</small>
              </label>
              <div className="actions">
                <button className="button primary" type="submit" disabled={busy}>
                  <Undo2 aria-hidden="true" />
                  {t('review.giveBack')}
                </button>
                <button className="button quiet" type="button" onClick={() => setReturning(false)}>
                  {t('ui.cancel')}
                </button>
              </div>
            </form>
          )}
        </section>
      </div>
    </>
  )
}
