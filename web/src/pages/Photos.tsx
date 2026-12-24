import { useCallback, useState, type ChangeEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { useParams } from 'react-router-dom'
import { Eye, ImagePlus, Lock, ScanFace, ShieldCheck, Trash2, UserRound } from 'lucide-react'
import { api, ApiError, type PhotoItem, type ProfileView, type Purpose } from '../api'
import { ErrorText, Loading, PageHead, useBusy, useConfirm, useDateText, useErrorText, useOnMount } from '../ui'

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
  // Дано ли согласие «Фото». undefined — не знаем: список согласий ещё не пришёл или не загрузился.
  // Тогда файл выбрать можно, а нет ли согласия, скажет сервер
  const [consent, setConsent] = useState<boolean>()
  // Файл, который сервер не принял без согласия. Держим его, чтобы после согласия отправить
  // самим: человеку не нужно искать и выбирать то же фото второй раз
  const [waiting, setWaiting] = useState<{ file: File; selfie: boolean }>()
  // Одно «занято» на загрузку и согласие: пока одно идёт, второе не начать
  const [busy, run] = useBusy()
  // Идёт именно загрузка файла: только тогда на плитке написано «Загружаем…»
  const [uploading, setUploading] = useState(false)
  const [error, setError] = useState<string>()
  const [views, setViews] = useState<Viewed[]>()

  const load = useCallback(async () => {
    try {
      // Фото и «кто смотрел» друг от друга не зависят: запрашиваем одновременно
      const [photos, viewed] = await Promise.all([
        api.get<PhotoItem[]>(`/api/v1/profiles/${id}/photos`),
        // Список просмотров видит только сам человек; представителю сервер его не отдаёт
        api.get<Viewed[]>(`/api/v1/profiles/${id}/photo-views`).catch(() => undefined),
      ])
      setItems(photos ?? [])
      setViews(viewed)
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
    // Согласие «Фото» узнаём вместе со страницей и спрашиваем его до выбора файла. Раньше о нём
    // говорил только сервер — уже получив файл целиком: несколько мегабайт через мобильный
    // интернет уходили зря, а фото потом приходилось выбирать и отправлять заново
    api
      .get<{ purpose: Purpose }[]>('/api/v1/consents')
      // Ответ мог задержаться, а человек за это время уже дал согласие (или сервер уже сказал,
      // что его нет). То, что страница узнала позже, этот ответ не заменяет
      .then((mine) => setConsent((known) => known ?? mine.some((item) => item.purpose === 'PHOTO')))
      .catch(() => undefined)
  })

  async function send(file: File, selfie: boolean) {
    setError(undefined)
    setUploading(true)
    try {
      await api.upload(`/api/v1/profiles/${id}/photos?selfie=${selfie}`, file)
      await load()
    } catch (e) {
      if (e instanceof ApiError && e.code === 'consent.photo_required') {
        // Согласия всё-таки нет: его отозвали на другом устройстве или мы не смогли о нём узнать.
        // Файл оставляем у себя и отправим сразу после согласия
        setConsent(false)
        setWaiting({ file, selfie })
      } else {
        setError(errorText(e))
      }
    } finally {
      setUploading(false)
    }
  }

  function choose(event: ChangeEvent<HTMLInputElement>, selfie: boolean) {
    const file = event.target.files?.[0]
    // Поле очищаем: иначе браузер не сообщит, если человек выберет тот же файл ещё раз
    event.target.value = ''
    if (file) void run(() => send(file, selfie))
  }

  function giveConsent() {
    void run(async () => {
      setError(undefined)
      try {
        await api.put('/api/v1/consents/PHOTO')
        setConsent(true)
        // Фото уже выбрано — отправляем его, не заставляя выбирать заново
        const chosen = waiting
        setWaiting(undefined)
        if (chosen) await send(chosen.file, chosen.selfie)
      } catch (e) {
        setError(errorText(e))
      }
    })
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

  // Заголовок страницы виден сразу, а не после загрузки: по нему называется вкладка, и на него
  // встаёт фокус после перехода (ScrollManager)
  const head = <PageHead title={t('photos.title')} lead={t('photos.lead')} back={{ to: `/profile/${id}`, label: t('profile.open') }} />
  if (!items) {
    return (
      <>
        {head}
        {error ? <ErrorText>{error}</ErrorText> : <Loading />}
      </>
    )
  }
  const photos = items.filter((item) => !item.selfie)
  const selfie = items.find((item) => item.selfie)
  // Без согласия выбрать файл нельзя: сначала согласие, потом фото
  const noConsent = consent === false

  return (
    <>
      {head}
      <div className="stack loose">
        {locked && (
          <p className="callout warn">
            <Lock aria-hidden="true" />
            <span>{t('photos.locked')}</span>
          </p>
        )}
        {noConsent && !locked && (
          <div className="consent-prompt">
            <Lock aria-hidden="true" />
            <div>
              <strong>{t('purpose.PHOTO')}</strong>
              <p className="note">{t('photos.consent')}</p>
            </div>
            <button className="button small" type="button" disabled={busy} onClick={giveConsent}>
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
                <span>{uploading ? t('photos.uploading') : t('photos.add')}</span>
                <input type="file" name="photo" accept="image/jpeg,image/png" disabled={busy || noConsent} onChange={(e) => choose(e, false)} />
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
                <input
                  type="file"
                  name="selfie"
                  accept="image/jpeg,image/png"
                  capture="user"
                  disabled={busy || noConsent}
                  onChange={(e) => choose(e, true)}
                />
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
