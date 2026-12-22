import { useCallback, useState, type ChangeEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useParams } from 'react-router-dom'
import { api, ApiError, type PhotoItem } from '../api'
import { ErrorText, useDateText, useErrorText, useOnMount } from '../ui'

/** Фото анкеты и селфи для сверки. Загружает только сам человек. */
interface Viewed {
  kind: 'MANAGER' | 'PARTICIPANT'
  viewerNumber: number | null
  at: string
}

export default function Photos() {
  const { id } = useParams()
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [items, setItems] = useState<PhotoItem[]>()
  const [busy, setBusy] = useState(false)
  const [needConsent, setNeedConsent] = useState(false)
  const [error, setError] = useState<string>()
  const [views, setViews] = useState<Viewed[]>()
  const dateText = useDateText()

  const load = useCallback(async () => {
    try {
      setItems(await api.get<PhotoItem[]>(`/api/v1/profiles/${id}/photos`))
      // Список просмотров видит только сам человек; представителю сервер его не отдаёт
      setViews(await api.get<Viewed[]>(`/api/v1/profiles/${id}/photo-views`).catch(() => undefined))
    } catch (e) {
      setError(errorText(e))
    }
  }, [id, errorText])

  useOnMount(() => void load())

  async function upload(event: ChangeEvent<HTMLInputElement>, selfie: boolean) {
    const file = event.target.files?.[0]
    event.target.value = ''
    if (!file) return
    setError(undefined)
    setBusy(true)
    try {
      await api.upload(`/api/v1/profiles/${id}/photos?selfie=${selfie}`, file)
      await load()
    } catch (e) {
      if (e instanceof ApiError && e.code === 'consent.photo_required') setNeedConsent(true)
      else setError(errorText(e))
    } finally {
      setBusy(false)
    }
  }

  async function giveConsent() {
    try {
      await api.put('/api/v1/consents/PHOTO')
      setNeedConsent(false)
    } catch (e) {
      setError(errorText(e))
    }
  }

  async function remove(photoId: number) {
    setError(undefined)
    try {
      await api.delete(`/api/v1/photos/${photoId}`)
      await load()
    } catch (e) {
      setError(errorText(e))
    }
  }

  if (!items) return error ? <ErrorText>{error}</ErrorText> : <p>{t('common.loading')}</p>
  const photos = items.filter((item) => !item.selfie)
  const selfie = items.find((item) => item.selfie)

  return (
    <>
      <h2>{t('photos.title')}</h2>
      <p className="note">{t('photos.lead')}</p>
      <div className="photos">
        {photos.map((photo) => (
          <figure key={photo.id}>
            <img src={`/api/v1/photos/${photo.id}`} alt="" />
            <button className="button small" type="button" onClick={() => void remove(photo.id)}>
              {t('photos.delete')}
            </button>
          </figure>
        ))}
      </div>
      {photos.length < 3 && (
        <label className="button file">
          {t('photos.add')}
          <input type="file" name="photo" accept="image/jpeg,image/png" disabled={busy} onChange={(e) => void upload(e, false)} />
        </label>
      )}

      <h3>{t('photos.selfieTitle')}</h3>
      <p className="note">{t('photos.selfieLead')}</p>
      {selfie && <p className="ok">{selfie.present ? t('photos.selfieDone') : t('photos.selfieErased')}</p>}
      {(!selfie || selfie.present) && (
        <label className="button file">
          {selfie ? t('photos.selfieReplace') : t('photos.selfieAdd')}
          <input type="file" name="selfie" accept="image/jpeg,image/png" capture="user" disabled={busy} onChange={(e) => void upload(e, true)} />
        </label>
      )}

      {busy && <p className="note">{t('photos.uploading')}</p>}
      {needConsent && (
        <p className="note">
          {t('photos.consent')}{' '}
          <button className="button small" type="button" onClick={() => void giveConsent()}>
            {t('profile.giveConsent')}
          </button>
        </p>
      )}
      {views && (
        <section>
          <h3>{t('views.title')}</h3>
          {views.length === 0 && <p className="note">{t('views.empty')}</p>}
          <ul className="list">
            {views.map((view) => (
              <li key={`${view.viewerNumber}-${view.at}`}>
                {view.kind === 'MANAGER'
                  ? t('views.manager')
                  : view.viewerNumber
                    ? t('views.participant', { id: view.viewerNumber })
                    : t('views.former')}
                <small>{dateText(view.at, true)}</small>
              </li>
            ))}
          </ul>
        </section>
      )}
      <ErrorText>{error}</ErrorText>
      <p>
        <Link to={`/profile/${id}`}>{t('profile.open')}</Link>
      </p>
    </>
  )
}
