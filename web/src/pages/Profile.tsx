import { useCallback, useEffect, useId, useRef, useState, type ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { Camera, Check, CircleAlert, Eye, EyeOff, ListChecks, LoaderCircle, Lock, Send, Trash2 } from 'lucide-react'
import { api, ApiError, type ProfileFields, type ProfileView, type Purpose } from '../api'
import type { Missing } from '../journey'
import {
  EditsNote,
  editsLocked,
  ErrorText,
  Loading,
  PageHead,
  useBusy,
  useConfirm,
  useErrorText,
  useOnMount,
  useProfileTexts,
} from '../ui'

type Options = Record<string, string>
type FieldErrors = Record<string, string>
type SaveState = 'saved' | 'saving' | 'notSaved'

// Анкета сохраняется сама через секунду после последнего изменения: человек может закрыть
// страницу и продолжить позже, кнопки «Сохранить» нет.
const AUTOSAVE_DELAY_MS = 800
// Сохранить не удалось из-за связи или сбоя сервера — пробуем ещё раз сами через такие паузы.
// Дальше ждём человека: кнопка «Повторить» или следующее изменение.
const RETRY_DELAYS_MS = [2_000, 5_000, 15_000]
// Короткий список вариантов показываем кнопками (всё видно сразу), длинный — выпадающим списком
const CHIPS_UP_TO = 5
// Пока пустых полей больше, в списке «что осталось» называем их число, а не все подряд
const LIST_FIELDS_UP_TO = 8

// Поля, от которых зависит подбор: жёсткие фильтры и процент. Тот же список — на сервере
// (ProfileService.affectsMatching). В одобренной анкете их изменение начинает «день изменений».
const MATCHING_FIELDS: ReadonlySet<string> = new Set([
  'region',
  'languages',
  'maritalStatus',
  'children',
  'readyToMarry',
  'futureLiving',
  'topValues',
  'ownMeans',
  'partnerMeans',
  'partnerAgeFrom',
  'partnerAgeTo',
  'partnerMarital',
  'partnerWithChildren',
  'partnerReligionLevels',
  'partnerRegions',
])

const statusTone = { DRAFT: '', SUBMITTED: 'warn', APPROVED: 'ok', RETURNED: 'danger' } as const
const saveIcon = { saved: <Check />, saving: <LoaderCircle className="spin" />, notSaved: <CircleAlert /> }

export default function Profile() {
  const { id } = useParams()
  const { t } = useTranslation()
  const texts = useProfileTexts()
  const errorText = useErrorText()
  const navigate = useNavigate()
  const confirm = useConfirm()
  const [profile, setProfile] = useState<ProfileView>()
  const [fields, setFields] = useState<ProfileFields>()
  const [consents, setConsents] = useState<Purpose[]>([])
  const [fieldErrors, setFieldErrors] = useState<FieldErrors>({})
  const [missing, setMissing] = useState<Missing[]>()
  const [error, setError] = useState<string>()
  const [busy, run] = useBusy()
  const latest = useRef<ProfileFields | undefined>(undefined)
  // Человек уже согласился начать «день изменений»: пока сервер не ответил, второй раз не спрашиваем
  const editDayStarted = useRef(false)

  // Чего не хватает для отправки на проверку. Список — подсказка: если он не загрузился,
  // то же самое скажет сервер в ответ на кнопку «Отправить».
  const loadMissing = useCallback(async () => {
    try {
      setMissing((await api.get<Missing[]>(`/api/v1/profiles/${id}/missing`)) ?? [])
    } catch {
      setMissing(undefined)
    }
  }, [id])

  const load = useCallback(async () => {
    try {
      const [view, mine] = await Promise.all([
        api.get<ProfileView>(`/api/v1/profiles/${id}`),
        api.get<{ purpose: Purpose }[]>('/api/v1/consents'),
      ])
      setProfile(view)
      setFields(view.fields)
      setConsents(mine.map((consent) => consent.purpose))
      if (view.access === 'OWNER' && (view.status === 'DRAFT' || view.status === 'RETURNED')) void loadMissing()
    } catch (e) {
      setError(errorText(e))
    }
  }, [id, errorText, loadMissing])

  useOnMount(() => void load())

  const saver = useAutosave(`/api/v1/profiles/${id}`, {
    onSaved(saved, upToDate) {
      // Статус и «дни изменений» берём из ответа; поля — нет: человек мог печатать дальше
      if (saved?.id) setProfile(saved)
      setFieldErrors({})
      setError(undefined)
      // Пока шёл запрос, человек мог печатать дальше — тогда список «что осталось» обновит следующий запрос
      const mayBeSubmitted = profile?.access === 'OWNER' && (profile.status === 'DRAFT' || profile.status === 'RETURNED')
      if (upToDate && mayBeSubmitted) void loadMissing()
    },
    onFailed(e) {
      if (e instanceof ApiError && e.fields.length > 0) {
        setFieldErrors(Object.fromEntries(e.fields.map((item) => [item.field, item.code])))
      } else {
        setError(errorText(e))
      }
    },
  })

  if (!profile || !fields) return error ? <ErrorText>{error}</ErrorText> : <Loading />

  const owner = profile.access === 'OWNER'
  const editable = profile.access !== 'REPRESENTATIVE_VIEW' && profile.status !== 'SUBMITTED'
  const canSubmit = owner && (profile.status === 'DRAFT' || profile.status === 'RETURNED')

  function apply<K extends keyof ProfileFields>(key: K, value: ProfileFields[K]) {
    const base = latest.current ?? fields
    if (!base) return
    const draft = { ...base, [key]: value }
    setFields(draft)
    latest.current = draft
    saver.change(draft)
  }

  function change<K extends keyof ProfileFields>(key: K, value: ProfileFields[K]) {
    const edits = profile?.edits
    if (edits && !edits.pending && !editDayStarted.current && MATCHING_FIELDS.has(key)) {
      // Первое за день изменение того, что влияет на подбор, скрывает кандидатов до утра.
      // Анкета сохраняется сама, поэтому спрашиваем заранее: случайное нажатие не должно стоить дня
      void confirm({
        title: t('edits.confirmTitle'),
        text: t('edits.confirmText', { left: edits.left }),
        confirmLabel: t('edits.confirmLabel'),
      }).then((agreed) => {
        if (!agreed) return
        editDayStarted.current = true
        apply(key, value)
      })
      return
    }
    apply(key, value)
  }

  async function giveConsent(purpose: Purpose) {
    try {
      await api.put(`/api/v1/consents/${purpose}`)
      // Добавляем к тому списку, который есть сейчас, а не к тому, что был при нажатии: человек
      // мог дать два согласия подряд, и ответ на второе стёр бы первое
      setConsents((given) => [...given, purpose])
    } catch (e) {
      setError(errorText(e))
    }
  }

  async function submit() {
    setError(undefined)
    try {
      // На проверку должна уйти анкета с экрана: сначала дожидаемся сохранения всего, что
      // человек изменил. Не сохранилось — flush бросает ошибку, и анкету не отправляем
      await saver.flush()
      setProfile(await api.post<ProfileView>(`/api/v1/profiles/${id}/submit`))
      setMissing([])
      window.scrollTo(0, 0)
    } catch (e) {
      if (e instanceof ApiError && e.code === 'profile.incomplete') setMissing(e.fields)
      else setError(errorText(e))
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
    const agreed = await confirm({
      title: t('app.deleteProfileTitle'),
      text: t('app.deleteProfileText'),
      confirmLabel: t('profile.delete'),
      danger: true,
    })
    if (!agreed) return
    await run(async () => {
      try {
        await api.delete(`/api/v1/profiles/${id}`)
        // Анкеты больше нет: несохранённое при уходе со страницы отправлять некуда
        saver.discard()
        navigate('/cabinet')
      } catch (e) {
        setError(errorText(e))
      }
    })
  }

  const common = { fields, change, editable, errors: fieldErrors }
  // Поля, влияющие на подбор: закрыты, когда дни изменений в этом периоде кончились
  const matching = { ...common, locked: editsLocked(profile.edits) }
  const options = texts.options
  const sections = Object.entries(texts.sections)
  const errors = texts.fieldErrors as Record<string, string>
  const names = texts.fields as Record<string, string>
  const missingFields = (missing ?? []).filter((item) => item.field !== '_')

  return (
    <>
      <PageHead
        title={t('profile.number', { id: profile.id })}
        lead={editable ? t('app.profileLead') : undefined}
        back={{ to: '/cabinet', label: t('nav.cabinet') }}
      >
        <span className="actions">
          <span className={`badge ${statusTone[profile.status]}`}>{t(`profile.status.${profile.status}`)}</span>
          {editable && (
            <span className={`save-state ${saver.state}`} role="status">
              {saveIcon[saver.state]}
              {t(`profile.${saver.state}`)}
            </span>
          )}
          {editable && saver.state === 'notSaved' && (
            <button className="button small" type="button" onClick={saver.retry}>
              {t('ui.retry')}
            </button>
          )}
        </span>
      </PageHead>

      <div className="stack">
        {profile.access === 'REPRESENTATIVE_VIEW' && (
          <p className="callout">
            <Lock aria-hidden="true" />
            <span>{t('profile.readOnly')}</span>
          </p>
        )}
        {profile.access === 'REPRESENTATIVE_EDIT' && <p className="callout accent">{t('profile.relatives.limitedNote')}</p>}
        {profile.status === 'SUBMITTED' && (
          <p className="callout warn">
            <Lock aria-hidden="true" />
            <span>{t('profile.underReview')}</span>
          </p>
        )}
        {profile.status === 'RETURNED' && (
          <p className="error">
            {t('profile.returned')} {profile.returnReason}
          </p>
        )}
        {profile.hidden && (
          <p className="callout warn">
            <EyeOff aria-hidden="true" />
            <span>{t('profile.hiddenNote')}</span>
          </p>
        )}
        {profile.edits && <EditsNote edits={profile.edits} where="profile" />}

        <div className="actions">
          <Link className="button small" to={`/profile/${profile.id}/test`}>
            <ListChecks />
            {t('profile.quiz.title')}
          </Link>
          {owner && (
            <Link className="button small" to={`/profile/${profile.id}/photos`}>
              <Camera />
              {t('photos.title')}
            </Link>
          )}
        </div>
      </div>

      <SectionNav sections={sections} label={t('app.sectionsNav')} />

      <form className="stack loose" onSubmit={(event) => event.preventDefault()}>
        <Section number={1}>
          <Text name="name" {...common} hint={texts.hints.name} autoComplete="given-name" />
          <Choice name="sex" options={options.sex} {...common} locked={profile.status === 'APPROVED'} />
          <Text name="birthDate" type="date" {...common} locked={profile.status === 'APPROVED'} />
          <div className="pair">
            <Numeric name="heightCm" {...common} />
            <Numeric name="weightKg" {...common} />
          </div>
        </Section>
        <Section number={2}>
          <Choice name="region" options={options.region} {...matching} />
          <Text name="district" {...common} />
          <Choice name="birthRegion" options={options.region} {...common} />
        </Section>
        <Section number={3}>
          <Choice name="education" options={options.education} {...common} />
          <Text name="school" {...common} />
          <Choice name="workField" options={options.workField} {...common} />
          <Text name="occupation" {...common} />
          <Many name="languages" options={options.languages} {...matching} />
          <Choice name="preferredLanguage" options={options.preferredLanguage} {...common} hint={texts.hints.preferredLanguage} />
        </Section>
        <Section number={4}>
          <Choice name="maritalStatus" options={options.maritalStatus} {...matching} />
          <Choice name="children" options={options.children} {...matching} />
          <Choice name="readyToMarry" options={options.readyToMarry} {...matching} />
          <Choice name="futureLiving" options={options.futureLiving} {...matching} />
        </Section>
        <Section number={5}>
          <Many name="topValues" options={options.topValues} {...matching} hint={texts.hints.topValues} max={3} />
          <Choice name="ownMeans" options={options.ownMeans} {...matching} />
          <Choice name="partnerMeans" options={options.partnerMeans} {...matching} />
        </Section>
        <Section number={6}>
          <div className="pair">
            <Numeric name="partnerAgeFrom" {...matching} />
            <Numeric name="partnerAgeTo" {...matching} />
          </div>
          <Many name="partnerMarital" options={options.maritalStatus} {...matching} />
          <Choice
            name="partnerWithChildren"
            options={options.yesNo}
            {...matching}
            fields={{ ...fields, partnerWithChildren: fields.partnerWithChildren === null ? null : String(fields.partnerWithChildren) } as never}
            change={((key: 'partnerWithChildren', value: string | null) => change(key, value === null ? null : value === 'true')) as never}
          />
          {owner &&
            (consents.includes('RELIGION') ? (
              <Many name="partnerReligionLevels" options={options.religion} {...matching} emptyAsNull />
            ) : (
              <ConsentPrompt purpose="RELIGION" label={texts.fields.partnerReligionLevels} onGive={giveConsent} disabled={!editable} />
            ))}
          <Many name="partnerRegions" options={options.region} {...matching} />
        </Section>
        <Section number={7}>
          <Text name="about" multiline {...common} hint={texts.hints.about} />
          {owner &&
            (consents.includes('HEALTH') ? (
              <Text name="healthNote" multiline {...common} hint={texts.hints.healthNote} />
            ) : (
              <ConsentPrompt purpose="HEALTH" label={texts.fields.healthNote} onGive={giveConsent} disabled={!editable} />
            ))}
        </Section>
      </form>

      <div className="stack loose after-form">
        <ErrorText>{error}</ErrorText>

        {canSubmit && (
          <section className="card submit-card">
            <h2 className="section-title">{t('app.submitTitle')}</h2>
            <p className="note">{t('profile.submitHint')}</p>
            {missing && missing.length > 0 && (
              <div className="callout warn" role="status">
                <CircleAlert aria-hidden="true" />
                <div>
                  <strong>{t('profile.missing')}</strong>
                  <ul className="missing">
                    {missingFields.length > LIST_FIELDS_UP_TO ? (
                      <li>{t('cab.todo.profile.text', { count: missingFields.length })}</li>
                    ) : (
                      missingFields.map((item) => <li key={item.field}>{names[item.field] ?? item.field}</li>)
                    )}
                    {missing
                      .filter((item) => item.field === '_')
                      .map((item) => (
                        <li key={item.code}>
                          <MissingStep code={item.code} profileId={profile.id} text={errors[item.code] ?? item.code} />
                        </li>
                      ))}
                  </ul>
                </div>
              </div>
            )}
            <div>
              <button className="button primary large" type="button" disabled={busy} onClick={() => void run(submit)}>
                <Send />
                {t('profile.submit')}
              </button>
            </div>
          </section>
        )}

        {profile.access !== 'REPRESENTATIVE_VIEW' && (
          <section className="card flat">
            <h2 className="section-title">{t('app.manageTitle')}</h2>
            <div className="actions">
              {owner && profile.status === 'APPROVED' && (
                <button className="button" type="button" disabled={busy} onClick={() => void run(() => setHidden(!profile.hidden))}>
                  {profile.hidden ? <Eye /> : <EyeOff />}
                  {profile.hidden ? t('profile.show') : t('profile.hide')}
                </button>
              )}
              <button className="button quiet danger-text" type="button" disabled={busy} onClick={() => void remove()}>
                <Trash2 />
                {t('profile.delete')}
              </button>
            </div>
          </section>
        )}
      </div>
    </>
  )
}

/** Запрос сохранения в пути: что он везёт, чем его отменить и чем он кончился. */
interface Flight {
  body: ProfileFields
  stop: AbortController
  done: Promise<void>
  /** Ошибка запроса, если сохранить не удалось. */
  failure?: unknown
}

interface SaveHandlers {
  /** Сервер сохранил черновик. upToDate — на экране нет изменений новее сохранённых. */
  onSaved: (saved: ProfileView | undefined, upToDate: boolean) => void
  /** Последний черновик сохранить не удалось. */
  onFailed: (error: unknown) => void
}

/**
 * Сбой связи или сервера может пройти сам — такой запрос стоит повторить. Отказ сервера
 * (ошибка в поле, анкета уже на проверке) повтором не исправить.
 */
function worthRetrying(error: unknown): boolean {
  return error instanceof ApiError && (error.status === 0 || error.status === 429 || error.status >= 500)
}

/**
 * Автосохранение анкеты.
 * - Запрос уходит через AUTOSAVE_DELAY_MS после последнего изменения.
 * - В пути всегда один запрос. Сервер заменяет анкету целиком, и два запроса, дошедшие до
 *   него не по порядку, оставили бы в базе старый черновик — а на экране было бы «Сохранено».
 * - Неудачный запрос повторяется сам (RETRY_DELAYS_MS) и по кнопке «Повторить».
 * - Когда человек уходит — на другую страницу сайта, в другую вкладку или закрывает сайт, —
 *   несохранённое отправляется сразу, не дожидаясь паузы.
 */
function useAutosave(url: string, handlers: SaveHandlers) {
  const [state, setState] = useState<SaveState>('saved')
  // Запросы и таймеры живут дольше одной отрисовки: адрес и обработчики берём из последней
  const fresh = useRef({ url, handlers })
  useEffect(() => {
    fresh.current = { url, handlers }
  })

  const [saver] = useState(() => {
    // Новейшие несохранённые поля; undefined — на сервере то же, что на экране
    let draft: ProfileFields | undefined
    // Куда сохранять черновик. Адрес запоминаем в момент изменения: черновик принадлежит
    // той анкете, которую человек правил, даже если адрес страницы после этого сменился
    let target = url
    let flying: Flight | undefined
    // Пауза перед сохранением или перед повтором
    let timer: number | undefined
    // Сколько раз подряд не удалось сохранить один и тот же черновик
    let failures = 0
    // Сервер отказался принять этот черновик: без нового изменения слать его снова незачем
    let refused = false
    // Страница анкеты на экране: есть кому показать итог и есть смысл повторять
    let watched = false

    function wait(delay: number) {
      window.clearTimeout(timer)
      timer = window.setTimeout(() => {
        timer = undefined
        if (draft && !flying) start(draft)
      }, delay)
    }

    function start(body: ProfileFields): Flight {
      window.clearTimeout(timer)
      timer = undefined
      const stop = new AbortController()
      const flight: Flight = { body, stop, done: Promise.resolve() }
      flying = flight
      if (watched) setState('saving')
      flight.done = (async () => {
        let saved: ProfileView | undefined
        let failed = false
        try {
          // keepalive: запрос дойдёт до сервера, даже если страницу закроют, пока он в пути
          saved = await api.put<ProfileView>(target, body, { keepalive: true, signal: stop.signal })
        } catch (e) {
          failed = true
          flight.failure = e
        }
        if (flying === flight) flying = undefined
        // Запрос отменили мы сами (leave, discard): его ответ уже никому не нужен
        if (stop.signal.aborted) return
        if (!failed) {
          const upToDate = draft === body
          if (upToDate) draft = undefined
          failures = 0
          if (watched) {
            fresh.current.handlers.onSaved(saved, upToDate)
            if (upToDate) setState('saved')
          }
        } else if (draft === body) {
          failures++
          refused = !worthRetrying(flight.failure)
          if (watched) {
            setState('notSaved')
            fresh.current.handlers.onFailed(flight.failure)
            const delay = RETRY_DELAYS_MS[failures - 1]
            if (!refused && delay !== undefined) wait(delay)
          }
          return
        }
        // Пока запрос был в пути, человек изменил что-то ещё. Пауза после изменения уже
        // прошла — отправляем сразу; ещё идёт — отправит таймер
        if (draft && timer === undefined) start(draft)
      })()
      return flight
    }

    /** Человек уходит со страницы: несохранённое отправляем сразу, не дожидаясь паузы. */
    function leave() {
      window.clearTimeout(timer)
      timer = undefined
      // Всё сохранено или последний черновик уже в пути — делать нечего. Поэтому повторный
      // вызов (вкладку сначала скрыли, потом закрыли) второго запроса не шлёт
      if (!draft || refused || flying?.body === draft) return
      // В пути старый черновик, а ждать его ответа некогда: отменяем его и шлём последний
      flying?.stop.abort()
      start(draft)
    }

    return {
      /** Человек что-то изменил: сохраним после паузы. */
      change(next: ProfileFields) {
        draft = next
        target = fresh.current.url
        failures = 0
        refused = false
        setState('saving')
        wait(AUTOSAVE_DELAY_MS)
      },
      /** Кнопка «Повторить». */
      retry() {
        failures = 0
        if (draft && !flying) start(draft)
      },
      /** Сохранить несохранённое сейчас и дождаться ответа. Бросает ошибку, если сохранить не удалось. */
      async flush() {
        while (draft) {
          // В пути всегда один запрос: если он уже есть, ждём его, а не шлём второй
          const flight = flying ?? start(draft)
          await flight.done
          if (draft === flight.body) throw flight.failure
        }
      },
      /** Анкеты больше нет: несохранённое отправлять некуда. */
      discard() {
        window.clearTimeout(timer)
        timer = undefined
        draft = undefined
        flying?.stop.abort()
      },
      leave,
      attach() {
        watched = true
      },
      detach() {
        watched = false
        leave()
      },
    }
  })

  useEffect(() => {
    saver.attach()
    // «Вкладка скрыта» — последнее событие, на которое можно положиться: телефон может
    // закрыть сайт в фоне, уже ничего не сообщив странице
    const onHide = () => {
      if (document.visibilityState === 'hidden') saver.leave()
    }
    document.addEventListener('visibilitychange', onHide)
    window.addEventListener('pagehide', saver.leave)
    return () => {
      document.removeEventListener('visibilitychange', onHide)
      window.removeEventListener('pagehide', saver.leave)
      saver.detach()
    }
  }, [saver])

  return { state, change: saver.change, flush: saver.flush, retry: saver.retry, discard: saver.discard }
}

/** Недостающий шаг вне анкеты (тест, фото, селфи) — сразу ссылкой туда, где его сделать. */
function MissingStep({ code, profileId, text }: { code: string; profileId: number; text: string }) {
  const to =
    code === 'photo.required' || code === 'selfie.required'
      ? `/profile/${profileId}/photos`
      : code === 'test.incomplete' || code === 'consent.religion_required'
        ? `/profile/${profileId}/test`
        : undefined
  return to ? <Link to={to}>{text}</Link> : <>{text}</>
}

/**
 * Номер раздела анкеты, который сейчас перед глазами. Браузер сам сообщает, когда раздел
 * входит в полосу в верхней части экрана и выходит из неё (IntersectionObserver), —
 * слушать каждое движение прокрутки не нужно.
 */
function useCurrentSection(numbers: string[]) {
  const [current, setCurrent] = useState(numbers[0])
  const key = numbers.join(',')
  useEffect(() => {
    if (typeof IntersectionObserver === 'undefined') return
    const visible = new Set<number>()
    const observer = new IntersectionObserver(
      (entries) => {
        for (const entry of entries) {
          const number = Number(entry.target.id.replace('section-', ''))
          if (entry.isIntersecting) visible.add(number)
          else visible.delete(number)
        }
        if (visible.size > 0) setCurrent(String(Math.min(...visible)))
      },
      // Узкая полоса на четверти высоты экрана: в ней одновременно бывает только один раздел
      { rootMargin: '-25% 0px -74% 0px' },
    )
    for (const number of key.split(',')) {
      const node = document.getElementById(`section-${number}`)
      if (node) observer.observe(node)
    }
    return () => observer.disconnect()
  }, [key])
  return current
}

/**
 * Оглавление анкеты. На телефоне — полоса кнопок под шапкой, на широком экране — колонка
 * слева от формы. Текущий раздел подсвечен; в полосе он сам выезжает на середину.
 */
function SectionNav({ sections, label }: { sections: [string, string][]; label: string }) {
  const current = useCurrentSection(sections.map(([number]) => number))
  const list = useRef<HTMLDivElement>(null)

  useEffect(() => {
    const box = list.current
    const link = box?.querySelector<HTMLElement>('[aria-current]')
    // Прокручиваем только саму полосу (по горизонтали), страницу не трогаем
    if (box && link && box.scrollWidth > box.clientWidth && typeof box.scrollTo === 'function') {
      box.scrollTo({ left: link.offsetLeft - (box.clientWidth - link.offsetWidth) / 2, behavior: 'smooth' })
    }
  }, [current])

  return (
    <nav className="section-nav" aria-label={label}>
      <div ref={list}>
        {sections.map(([number, title]) => (
          <a key={number} href={`#section-${number}`} aria-current={number === current ? 'true' : undefined}>
            <b>{number}</b>
            {title}
          </a>
        ))}
      </div>
    </nav>
  )
}

function Section({ number, children }: { number: number; children: ReactNode }) {
  const texts = useProfileTexts()
  return (
    <section className="card form-section" id={`section-${number}`} aria-labelledby={`section-${number}-title`}>
      <h2 className="section-title" id={`section-${number}-title`}>
        <span className="num" aria-hidden="true">
          {number}
        </span>
        {(texts.sections as Record<number, string>)[number]}
      </h2>
      {children}
    </section>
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

interface Described {
  id: string
  'aria-describedby'?: string
  'aria-invalid'?: true
}

/** Подпись, подсказка и ошибка одного поля. Подсказку и ошибку программа чтения с экрана прочтёт вместе с полем. */
function Row(props: { name: string; errors: FieldErrors; hint?: string; children: (attrs: Described) => ReactNode }) {
  const texts = useProfileTexts()
  const id = useId()
  const error = props.errors[props.name]
  const describedBy = [props.hint && `${id}-hint`, error && `${id}-error`].filter(Boolean).join(' ') || undefined
  return (
    <div className="field">
      <label htmlFor={id}>{(texts.fields as Record<string, string>)[props.name]}</label>
      {props.children({ id, 'aria-describedby': describedBy, 'aria-invalid': error ? true : undefined })}
      {props.hint && <small id={`${id}-hint`}>{props.hint}</small>}
      {error && (
        <small id={`${id}-error`} className="field-error">
          {(texts.fieldErrors as Record<string, string>)[error] ?? error}
        </small>
      )}
    </div>
  )
}

/** То же для группы кнопок-вариантов: у группы подпись общая, а не у каждой кнопки. */
function Group(props: { name: string; errors: FieldErrors; hint?: string; role: 'radiogroup' | 'group'; children: ReactNode }) {
  const texts = useProfileTexts()
  const id = useId()
  const error = props.errors[props.name]
  const describedBy = [props.hint && `${id}-hint`, error && `${id}-error`].filter(Boolean).join(' ') || undefined
  return (
    <div className="field" role={props.role} aria-labelledby={id} aria-describedby={describedBy}>
      <span id={id}>{(texts.fields as Record<string, string>)[props.name]}</span>
      <div className="chips">{props.children}</div>
      {props.hint && <small id={`${id}-hint`}>{props.hint}</small>}
      {error && (
        <small id={`${id}-error`} className="field-error">
          {(texts.fieldErrors as Record<string, string>)[error] ?? error}
        </small>
      )}
    </div>
  )
}

function Text<K extends 'name' | 'district' | 'school' | 'occupation' | 'about' | 'healthNote' | 'birthDate'>(
  props: Common<K> & { type?: string; multiline?: boolean; autoComplete?: string },
) {
  const { name, fields, change, editable, locked, multiline, type, autoComplete } = props
  const value = fields[name] ?? ''
  const onChange = (text: string) => change(name, (text === '' ? null : text) as never)
  const disabled = !editable || locked
  return (
    <Row {...props}>
      {(attrs) =>
        multiline ? (
          <textarea {...attrs} name={name} rows={4} value={value} disabled={disabled} onChange={(e) => onChange(e.target.value)} />
        ) : (
          <input
            {...attrs}
            name={name}
            type={type ?? 'text'}
            value={value}
            disabled={disabled}
            autoComplete={autoComplete ?? 'off'}
            onChange={(e) => onChange(e.target.value)}
          />
        )
      }
    </Row>
  )
}

function Numeric<K extends 'heightCm' | 'weightKg' | 'partnerAgeFrom' | 'partnerAgeTo'>(props: Common<K>) {
  const { name, fields, change, editable, locked } = props
  return (
    <Row {...props}>
      {(attrs) => (
        <input
          {...attrs}
          name={name}
          type="number"
          inputMode="numeric"
          value={fields[name] ?? ''}
          disabled={!editable || locked}
          onChange={(e) => change(name, (e.target.value === '' ? null : Number(e.target.value)) as never)}
        />
      )}
    </Row>
  )
}

function Choice<K extends keyof ProfileFields>(props: Common<K> & { options: Options }) {
  const { name, fields, change, editable, locked, options } = props
  const current = (fields[name] as string | null) ?? ''
  const disabled = !editable || locked
  const entries = Object.entries(options)

  if (entries.length <= CHIPS_UP_TO) {
    return (
      <Group {...props} role="radiogroup">
        {entries.map(([value, label]) => (
          <label key={value} className="chip">
            <input
              type="radio"
              name={name}
              value={value}
              checked={current === value}
              disabled={disabled}
              onChange={() => change(name, value as never)}
              // Повторное нажатие на выбранный вариант снимает выбор: иначе ответ нельзя было бы очистить
              onClick={() => current === value && change(name, null as never)}
            />
            <span>{label}</span>
          </label>
        ))}
      </Group>
    )
  }

  return (
    <Row {...props}>
      {(attrs) => (
        <select
          {...attrs}
          name={name}
          value={current}
          disabled={disabled}
          onChange={(e) => change(name, (e.target.value === '' ? null : e.target.value) as never)}
        >
          <option value="">—</option>
          {entries.map(([value, label]) => (
            <option key={value} value={value}>
              {label}
            </option>
          ))}
        </select>
      )}
    </Row>
  )
}

function Many<K extends 'languages' | 'topValues' | 'partnerMarital' | 'partnerReligionLevels' | 'partnerRegions'>(
  props: Common<K> & { options: Options; max?: number; emptyAsNull?: boolean },
) {
  const { name, fields, change, editable, locked, options, max, emptyAsNull } = props
  const selected: string[] = fields[name] ?? []

  function toggle(value: string, on: boolean) {
    const next = on ? [...selected, value] : selected.filter((item) => item !== value)
    change(name, (next.length === 0 && emptyAsNull ? null : next) as never)
  }

  return (
    <Group {...props} role="group">
      {Object.entries(options).map(([value, label]) => {
        const on = selected.includes(value)
        return (
          <label key={value} className="chip">
            <input
              type="checkbox"
              name={`${name}.${value}`}
              checked={on}
              disabled={!editable || locked || (!on && max !== undefined && selected.length >= max)}
              onChange={(e) => toggle(value, e.target.checked)}
            />
            <span>{label}</span>
          </label>
        )
      })}
    </Group>
  )
}

function ConsentPrompt(props: { purpose: Purpose; label: string; onGive: (purpose: Purpose) => Promise<void>; disabled: boolean }) {
  const { t } = useTranslation()
  // «Занято» у каждого согласия своё: второе нажатие на ту же кнопку ничего не шлёт, а другое
  // согласие в это время дать можно
  const [busy, run] = useBusy()
  return (
    <div className="consent-prompt">
      <Lock aria-hidden="true" />
      <div>
        <strong>{props.label}</strong>
        <p className="note">
          {t('profile.consentNeeded')} «{t(`purpose.${props.purpose}`)}»
        </p>
      </div>
      <button
        className="button small"
        type="button"
        disabled={props.disabled || busy}
        onClick={() => void run(() => props.onGive(props.purpose))}
      >
        {t('profile.giveConsent')}
      </button>
    </div>
  )
}
