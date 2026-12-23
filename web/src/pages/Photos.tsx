import { useCallback, useState, type ChangeEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { useParams } from 'react-router-dom'
import { Eye, ImagePlus, Lock, ScanFace, ShieldCheck, Trash2, UserRound } from 'lucide-react'
import { api, ApiError, type PhotoItem, type ProfileView } from '../api'
import { ErrorText, Loading, PageHead, useConfirm, useDateText, useErrorText, useOnMount } from '../ui'

interface Viewed {
  kind: 'MANAGER' | 'PARTICIPANT'
  viewerNumber: number | null
  at: string
}

const MAX_PHOTOS = 3

/** Фото анкеты и селфи для сверки. Загружает только сам человек. */
export default function Photos() {
  const { id } = useParams()
  const { t } = useTranslation()
  const errorText = useErrorText()
  const dateText = useDateText()
  const confirm = useConfirm()
  const [items, setItems] = useState<PhotoItem[]>()
  const [locked, setLocked] = useState(false)
  const [busy, setBusy] = useState(false)
  const [needConsent, setNeedConsent] = useState(false)
  const [error, setError] = useState<string>()
  const [views, setViews] = useState<Viewed[]>()

  const load = useCallback(async () => {
    try {
      setItems((await api.get<PhotoItem[]>(`/api/v1/profiles/${id}/photos`)) ?? [])
      // Список просмотров видит только сам человек; представителю сервер его не отдаёт
      setViews(await api.get<Viewed[]>(`/api/v1/profiles/${id}/photo-views`).catch(() => undefined))
    } catch (e) {
      setError(errorText(e))
    }
  }, [id, errorText])

  useOnMount(() => {
    void load()
    // Пока анкета на проверке или одобрена, фото менять нельзя — тогда кнопки не показываем
    api
      .get<ProfileView>(`/api/v1/profiles/${id}`)
      .then((profile) => setLocked(profile?.status === 'SUBMITTED' || profile?.status === 'APPROVED'))
      .catch(() => undefined)
  })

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
    if (!(await confirm({ title: t('app.deletePhotoTitle'), confirmLabel: t('photos.delete'), danger: true }))) return
    setError(undefined)
    try {
      await api.delete(`/api/v1/photos/${photoId}`)
      await load()
    } catch (e) {
      setError(errorText(e))
    }
  }

  if (!items) return error ? <ErrorText>{error}</ErrorText> : <Loading />
  const photos = items.filter((item) => !item.selfie)
  const selfie = items.find((item) => item.selfie)

  return (
    <>
      <PageHead title={t('photos.title')} lead={t('photos.lead')} back={{ to: `/profile/${id}`, label: t('profile.open') }} />
      <div className="stack loose">
        {locked && (
          <p className="callout warn">
            <Lock aria-hidden="true" />
            <span>{t('photos.locked')}</span>
          </p>
        )}
        {needConsent && (
          <div className="consent-prompt">
            <Lock aria-hidden="true" />
            <div>
              <strong>{t('purpose.PHOTO')}</strong>
              <p className="note">{t('photos.consent')}</p>
            </div>
            <button className="button small" type="button" onClick={() => void giveConsent()}>
              {t('profile.giveConsent')}
            </button>
          </div>
        )}
        <ErrorText>{error}</ErrorText>

        <section className="card">
          <h2 className="section-title">
            {t('photos.title')}
            <span className="badge">
              {photos.length}/{MAX_PHOTOS}
            </span>
          </h2>
          <div className="photo-grid">
            {photos.map((photo, index) => (
              <figure key={photo.id}>
                <img src={`/api/v1/photos/${photo.id}`} alt={t('app.photoAlt', { n: index + 1 })} />
                {!locked && (
                  <button type="button" aria-label={`${t('photos.delete')}: ${t('app.photoAlt', { n: index + 1 })}`} onClick={() => void remove(photo.id)}>
                    <Trash2 />
                  </button>
                )}
              </figure>
            ))}
            {!locked && photos.length < MAX_PHOTOS && (
              <label className="photo-add">
                <ImagePlus aria-hidden="true" />
                <span>{busy ? t('photos.uploading') : t('photos.add')}</span>
                <input type="file" name="photo" accept="image/jpeg,image/png" disabled={busy} onChange={(e) => void upload(e, false)} />
              </label>
            )}
          </div>
        </section>

        <section className="card">
          <h2 className="section-title">
            <ScanFace aria-hidden="true" />
            {t('photos.selfieTitle')}
          </h2>
          <p className="note">{t('photos.selfieLead')}</p>
          {selfie && (selfie.present || locked) && (
            <p className="ok" role="status">
              {selfie.present ? t('photos.selfieDone') : t('photos.selfieErased')}
            </p>
          )}
          {/* Анкета вернулась в черновик, а селфи уже стёрто: для новой проверки нужно новое */}
          {selfie && !selfie.present && !locked && <p className="callout warn">{t('photos.selfieAgain')}</p>}
          {!locked && (
            <div>
              <label className={`button file ${selfie?.present ? '' : 'primary'}`}>
                <ScanFace />
                {selfie?.present ? t('photos.selfieReplace') : t('photos.selfieAdd')}
                <input type="file" name="selfie" accept="image/jpeg,image/png" capture="user" disabled={busy} onChange={(e) => void upload(e, true)} />
              </label>
            </div>
          )}
        </section>

        {views && (
          <section className="card">
            <h2 className="section-title">
              <Eye aria-hidden="true" />
              {t('views.title')}
            </h2>
            {views.length === 0 ? (
              <p className="note">{t('views.empty')}</p>
            ) : (
              <ul className="rows">
                {views.map((view) => (
                  <li key={`${view.kind}-${view.viewerNumber}-${view.at}`}>
                    <span className={`icon-badge ${view.kind === 'MANAGER' ? 'deep' : 'accent'}`}>
                      {view.kind === 'MANAGER' ? <ShieldCheck /> : <UserRound />}
                    </span>
                    <span>
                      {view.kind === 'MANAGER'
                        ? t('views.manager')
                        : view.viewerNumber
                          ? t('views.participant', { id: view.viewerNumber })
                          : t('views.former')}
                    </span>
                    <small>{dateText(view.at, true)}</small>
                  </li>
                ))}
              </ul>
            )}
          </section>
        )}
      </div>
    </>
  )
}
