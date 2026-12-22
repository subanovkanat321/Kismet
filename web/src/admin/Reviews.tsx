import { useCallback, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { api, type PhotoItem, type ProfileFields, type Sex } from '../api'
import { fieldOrder, fieldText } from '../profileText'
import { ErrorText, useDateText, useErrorText, useOnMount, useProfileTexts } from '../ui'

interface QueueItem {
  id: number
  sex: Sex
  dueAt: string
  overdue: boolean
}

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

interface Awaiting {
  id: number
  sex: Sex | null
  at: string
}

/** Проверка анкет: очередь, просмотр с фото и селфи, одобрение или возврат. */
export default function Reviews({ chief }: { chief: boolean }) {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [queue, setQueue] = useState<QueueItem[]>([])
  const [claims, setClaims] = useState<Awaiting[]>([])
  const [opened, setOpened] = useState<number>()
  const [link, setLink] = useState<{ id: number; path: string; phone: string }>()
  const [error, setError] = useState<string>()

  const load = useCallback(async () => {
    try {
      const [reviews, awaiting] = await Promise.all([
        api.get<QueueItem[]>('/api/admin/v1/reviews'),
        api.get<Awaiting[]>('/api/admin/v1/claims'),
      ])
      setQueue(reviews)
      setClaims(awaiting)
    } catch (e) {
      setError(errorText(e))
    }
  }, [errorText])

  useOnMount(() => void load())

  async function claimLink(id: number) {
    setError(undefined)
    try {
      setLink({ id, ...(await api.post<{ path: string; phone: string }>(`/api/admin/v1/profiles/${id}/claim-link`)) })
    } catch (e) {
      setError(errorText(e))
    }
  }

  if (opened !== undefined) {
    return (
      <ReviewDetail
        id={opened}
        chief={chief}
        onClose={() => {
          setOpened(undefined)
          void load()
        }}
      />
    )
  }

  return (
    <>
      <section>
        <h3>{t('review.title')}</h3>
        {queue.length === 0 && <p className="note">{t('review.empty')}</p>}
        <ul className="list">
          {queue.map((item) => (
            <QueueRow key={item.id} item={item} onOpen={() => setOpened(item.id)} />
          ))}
        </ul>
      </section>
      <section>
        <h3>{t('review.claims')}</h3>
        {claims.length === 0 && <p className="note">{t('review.claimsEmpty')}</p>}
        <ul className="list">
          {claims.map((item) => (
            <ClaimRow key={item.id} item={item} link={link?.id === item.id ? link : undefined} onLink={() => void claimLink(item.id)} />
          ))}
        </ul>
        <ErrorText>{error}</ErrorText>
      </section>
    </>
  )
}

function QueueRow({ item, onOpen }: { item: QueueItem; onOpen: () => void }) {
  const { t } = useTranslation()
  const texts = useProfileTexts()
  const dateText = useDateText()
  return (
    <li>
      <strong>
        {t('profile.number', { id: item.id })} · {texts.options.sex[item.sex]}
      </strong>
      <span className={item.overdue ? 'field-error' : undefined}>
        {item.overdue ? t('review.overdue') : t('review.due', { date: dateText(item.dueAt, true) })}
      </span>
      <button className="button small" type="button" onClick={onOpen}>
        {t('review.open')}
      </button>
    </li>
  )
}

function ClaimRow(props: { item: Awaiting; link?: { path: string; phone: string }; onLink: () => void }) {
  const { t } = useTranslation()
  const dateText = useDateText()
  return (
    <li>
      <strong>{t('profile.number', { id: props.item.id })}</strong>
      <span>{t('review.claimUntil', { date: dateText(props.item.at) })}</span>
      <button className="button small" type="button" onClick={props.onLink}>
        {t('review.claimLink')}
      </button>
      {props.link && (
        <small>
          {t('review.claimSend', { phone: props.link.phone })} <code>{window.location.origin + props.link.path}</code>
        </small>
      )}
    </li>
  )
}

function ReviewDetail({ id, chief, onClose }: { id: number; chief: boolean; onClose: () => void }) {
  const { t } = useTranslation()
  const texts = useProfileTexts()
  const errorText = useErrorText()
  const [detail, setDetail] = useState<Detail>()
  const [photos, setPhotos] = useState<PhotoItem[]>([])
  const [health, setHealth] = useState<string>()
  const [check, setCheck] = useState<TestCheck>()
  const [reason, setReason] = useState('')
  const [error, setError] = useState<string>()

  useOnMount(() => {
    void (async () => {
      try {
        const [profile, items] = await Promise.all([
          api.get<Detail>(`/api/admin/v1/reviews/${id}`),
          api.get<PhotoItem[]>(`/api/admin/v1/profiles/${id}/photos`),
        ])
        setDetail(profile)
        setPhotos(items)
        // Подсказка, а не решение: тест пройден слишком быстро или ответы одинаковые
        setCheck(await api.get<TestCheck>(`/api/admin/v1/profiles/${id}/test-check`).catch(() => undefined))
      } catch (e) {
        setError(errorText(e))
      }
    })()
  })

  async function act(action: () => Promise<unknown>) {
    setError(undefined)
    try {
      await action()
      onClose()
    } catch (e) {
      setError(errorText(e))
    }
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

  if (!detail) return error ? <ErrorText>{error}</ErrorText> : <p>{t('common.loading')}</p>
  const selfie = photos.find((photo) => photo.selfie)

  return (
    <section>
      <h3>{t('profile.number', { id })}</h3>
      {detail.relativeStarted && <p className="note">{t('review.relativeStarted')}</p>}
      <div className="photos">
        {photos
          .filter((photo) => !photo.selfie)
          .map((photo) => (
            <figure key={photo.id}>
              <img src={`/api/admin/v1/photos/${photo.id}`} alt="" />
            </figure>
          ))}
        <figure>
          {selfie?.present ? <img src={`/api/admin/v1/photos/${selfie.id}`} alt="" /> : <span>{t('review.noSelfie')}</span>}
          <figcaption>{t('review.selfie')}</figcaption>
        </figure>
      </div>
      {check?.tooFast && <p className="error">{t('tools.testFast', { seconds: check.seconds })}</p>}
      {check?.sameAnswers && <p className="error">{t('tools.testSame')}</p>}
      <dl className="facts">
        {fieldOrder.map((key) => (
          <div key={key}>
            <dt>{(texts.fields as Record<string, string>)[key]}</dt>
            <dd>{fieldText(texts, key, detail.fields[key]) || '—'}</dd>
          </div>
        ))}
      </dl>
      {detail.hasHealthNote &&
        (health !== undefined ? (
          <p className="note">
            {t('review.health')}: {health}
          </p>
        ) : chief ? (
          <button className="button small" type="button" onClick={() => void showHealth()}>
            {t('review.healthShow')}
          </button>
        ) : (
          <p className="note">{t('review.healthHidden')}</p>
        ))}
      <ErrorText>{error}</ErrorText>
      <button className="button primary" type="button" onClick={() => void act(() => api.post(`/api/admin/v1/reviews/${id}/approve`))}>
        {t('review.approve')}
      </button>
      <form onSubmit={giveBack}>
        <h4>{t('review.returnTitle')}</h4>
        <label className="field">
          <span>{t('review.reason')}</span>
          <textarea name="reason" rows={3} value={reason} maxLength={500} onChange={(e) => setReason(e.target.value)} required />
        </label>
        <button className="button" type="submit">
          {t('review.giveBack')}
        </button>
      </form>
      <button className="button small" type="button" onClick={onClose}>
        {t('review.back')}
      </button>
    </section>
  )
}
