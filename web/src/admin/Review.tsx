import { useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { useNavigate, useParams } from 'react-router-dom'
import { Check, Eye, Lock, Phone, PhoneCall, TriangleAlert, Undo2 } from 'lucide-react'
import { api, ApiError, type PhotoItem, type ProfileFields, type ProfileView } from '../api'
import { fieldOrder, fieldText } from '../profileText'
import { ageOn, phoneText } from '../text'
import {
  ErrorText,
  Loading,
  PageHead,
  useAgeText,
  useBusy,
  useConfirm,
  useDateText,
  useErrorText,
  useFocusNext,
  useOnMount,
  useProfileTexts,
} from '../ui'
import { useAdmin } from './context'

interface Detail {
  id: number
  status: ProfileView['status']
  relativeStarted: boolean
  hasHealthNote: boolean
  /** Когда менеджер подтвердил номер звонком. Пусто — ещё не подтверждён: одобрить анкету нельзя. */
  phoneConfirmedAt: string | null
  fields: ProfileFields
}

/** Длина причины возврата: столько принимает сервер (ReviewController.ReturnRequest). */
const REASON_MAX = 500

interface TestCheck {
  tooFast: boolean
  sameAnswers: boolean
  seconds: number
}

/**
 * Одна анкета на проверке: фото рядом с селфи, сама анкета, звонок человеку и решение — одобрить
 * или вернуть. Номер телефона открывается отдельной кнопкой: каждое открытие сервер пишет в журнал.
 */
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
  const [phone, setPhone] = useState<string>()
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

  // Кнопка, которую нажал менеджер, со страницы исчезает: вместо «Показать номер» стоит сам
  // номер, вместо «Номер подтверждён» — строка с датой. Фокус переходит на то, что появилось
  const focusNext = useFocusNext()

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

  /** Номер, по которому менеджер звонит. Открытие сервер записывает в журнал. */
  async function showPhone() {
    await run(async () => {
      setError(undefined)
      try {
        const shown = await api.get<{ phone: string }>(`/api/admin/v1/reviews/${id}/phone`)
        focusNext('review-phone')
        setPhone(shown.phone)
      } catch (e) {
        setError(errorText(e))
      }
    })
  }

  /** Менеджер дозвонился. Отметку нельзя снять, поэтому сначала спрашиваем. */
  async function confirmPhone() {
    const called = phone
    if (!called) return
    const agreed = await confirm({
      title: t('adm.reviews.callConfirmTitle'),
      text: t('adm.reviews.callConfirmText'),
      confirmLabel: t('adm.reviews.callConfirmYes'),
    })
    if (!agreed) return
    await run(async () => {
      setError(undefined)
      try {
        // Вместе с отметкой уходит номер, по которому звонили. Пока номер не подтверждён, человек
        // может исправить его в настройках — и во время звонка тоже; тогда сервер отметку не
        // поставит: новый номер никто не проверял
        await api.post(`/api/admin/v1/reviews/${id}/phone/confirm`, { phone: called })
        focusNext('review-phone-done')
        // Анкету заново не запрашиваем: каждое её открытие — запись в журнале
        setDetail((before) => before && { ...before, phoneConfirmedAt: new Date().toISOString() })
      } catch (e) {
        if (e instanceof ApiError && e.code === 'review.phone_changed') {
          // Номер на экране устарел. Убираем его: менеджер откроет новый (это новая запись в журнале)
          focusNext('review-phone-show')
          setPhone(undefined)
        }
        setError(errorText(e))
      }
    })
  }

  async function approve() {
    // Без подтверждённого номера сервер анкету не одобрит. Говорим об этом сразу и теми же
    // словами, а не после вопроса «Одобрить анкету?»
    if (needsCall) {
      setError(errorText(new ApiError(409, { code: 'review.phone_not_confirmed' })))
      return
    }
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

  /** Открыть или закрыть форму возврата. Ошибка прошлого действия («номер не подтверждён») к ней не относится. */
  function toggleReturning(open: boolean) {
    setError(undefined)
    setReturning(open)
  }

  /**
   * Готовая причина «не дозвонились». Менеджер мог уже написать своё (что ещё исправить в анкете) —
   * его текст остаётся, готовая причина встаёт следом; второй раз не добавляется.
   */
  function addUnreached() {
    const ready = t('adm.reviews.unreachedReason')
    const own = reason.trim()
    if (own.includes(ready)) return
    const next = own ? `${own}\n\n${ready}` : ready
    // Не помещается — ничего не обрезаем: человек прочёл бы оборванную фразу
    if (next.length > REASON_MAX) {
      setError(t('adm.reviews.unreachedNoRoom', { max: REASON_MAX }))
      return
    }
    setError(undefined)
    setReason(next)
  }

  function giveBack(event: FormEvent) {
    event.preventDefault()
    void act(() => api.post(`/api/admin/v1/reviews/${id}/return`, { reason }))
  }

  const back = { to: '/admin/reviews', label: t('review.back') }
  // Анкета на проверке, а номер ещё не подтверждён: менеджеру нужно позвонить
  const needsCall = detail?.status === 'SUBMITTED' && !detail.phoneConfirmedAt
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

        {(detail.phoneConfirmedAt || needsCall) && (
          <section className="card stack call" aria-labelledby="call-title">
            <h2 className="section-title" id="call-title">
              <PhoneCall aria-hidden="true" />
              {t('adm.reviews.call')}
            </h2>
            {detail.phoneConfirmedAt ? (
              <p className="ok" id="review-phone-done" tabIndex={-1}>
                {t('adm.reviews.callDone', { date: dateText(detail.phoneConfirmedAt) })}
              </p>
            ) : (
              <>
                <p className="note">{t('adm.reviews.callLead')}</p>
                {phone === undefined ? (
                  <div>
                    <button className="button" type="button" id="review-phone-show" disabled={busy} onClick={() => void showPhone()}>
                      <Eye aria-hidden="true" />
                      {t('adm.reviews.callShow')}
                    </button>
                  </div>
                ) : (
                  <div className="actions">
                    <a className="button primary" id="review-phone" href={`tel:${phone}`}>
                      <Phone aria-hidden="true" />
                      {phoneText(phone)}
                    </a>
                    <button className="button deep" type="button" disabled={busy} onClick={() => void confirmPhone()}>
                      <Check aria-hidden="true" />
                      {t('adm.reviews.callConfirm')}
                    </button>
                  </div>
                )}
                <p className="note">{t('adm.reviews.callFailed')}</p>
              </>
            )}
          </section>
        )}

        {/* Решение — узкая полоса у нижнего края экрана: она видна, пока менеджер читает анкету */}
        <section className="card decision" aria-label={t('adm.reviews.decision')}>
          <ErrorText>{error}</ErrorText>
          {!returning && (
            <div className="actions">
              <button className="button deep" type="button" disabled={busy} onClick={() => void approve()}>
                <Check aria-hidden="true" />
                {t('review.approve')}
              </button>
              <button className="button" type="button" disabled={busy} onClick={() => toggleReturning(true)}>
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
                <textarea name="reason" rows={3} value={reason} maxLength={REASON_MAX} onChange={(e) => setReason(e.target.value)} required autoFocus />
                <small>{t('adm.reviews.returnHint')}</small>
              </label>
              {needsCall && (
                <div>
                  <button className="button small" type="button" onClick={addUnreached}>
                    {t('adm.reviews.unreached')}
                  </button>
                </div>
              )}
              <div className="actions">
                <button className="button primary" type="submit" disabled={busy}>
                  <Undo2 aria-hidden="true" />
                  {t('review.giveBack')}
                </button>
                <button className="button quiet" type="button" onClick={() => toggleReturning(false)}>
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
