import { useCallback, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'
import { ClipboardList, Clock, EyeOff, Flag, Heart, Hourglass, RefreshCw, Search, ShieldCheck, X } from 'lucide-react'
import { api, type CandidatesView, type ProfileView } from '../api'
import { CandidateFacts, MatchBlock, PersonHead, ReportForm, useQuestionTexts } from '../match'
import { Empty, ErrorText, Loading, OkText, PageHead, useBusy, useDateText, useErrorText, useOnMount } from '../ui'

interface Pending {
  pending: { profileNumber: number; expiresAt: string }[]
  limit: number
}

/** Пять кандидатов: без имени и фото. Ответ «не подходит» второй стороне не виден. */
export default function Candidates() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [view, setView] = useState<CandidatesView>()
  const [error, setError] = useState<string>()

  const load = useCallback(async () => {
    try {
      setView(await api.get<CandidatesView>('/api/v1/candidates'))
    } catch (e) {
      setError(errorText(e))
    }
  }, [errorText])

  useOnMount(() => void load())

  return (
    <>
      <PageHead title={t('match.title')} lead={view?.state === 'READY' ? t('match.lead') : undefined} />
      {!view && (error ? <ErrorText>{error}</ErrorText> : <Loading />)}
      {view?.state === 'NO_PROFILE' && (
        <Empty
          icon={<ClipboardList />}
          action={
            <Link className="button primary" to="/cabinet">
              {t('match.toCabinet')}
            </Link>
          }
        >
          {t('match.noProfile')}
        </Empty>
      )}
      {view?.state === 'NOT_APPROVED' && <Empty icon={<ShieldCheck />}>{t('match.notApproved')}</Empty>}
      {view?.state === 'HIDDEN' && <Empty icon={<EyeOff />}>{t('match.hidden')}</Empty>}
      {view?.state === 'UPDATING' && <Empty icon={<RefreshCw />}>{t('match.updating')}</Empty>}
      {view?.state === 'WAITING' && <Waiting gate={view.gate} />}
      {view?.state === 'READY' && <Ready view={view} reload={load} />}
    </>
  )
}

/** Подбор ещё закрыт: показываем, сколько одобренных анкет уже есть и сколько нужно. */
function Waiting({ gate }: { gate: CandidatesView['gate'] }) {
  const { t } = useTranslation()
  const rows = [
    [t('app.gateMen'), gate.men],
    [t('app.gateWomen'), gate.women],
  ] as const
  return (
    <section className="card gate">
      <div className="row" style={{ justifyContent: 'flex-start' }}>
        <span className="icon-badge accent">
          <Hourglass />
        </span>
        <p style={{ flex: 1 }}>{t('match.waiting', gate)}</p>
      </div>
      {rows.map(([label, count]) => (
        <div key={label} className="gate-row">
          <span>{label}</span>
          <progress max={gate.needed || 1} value={Math.min(count, gate.needed)} aria-hidden="true" />
          <b>{t('app.gateCount', { count, needed: gate.needed })}</b>
        </div>
      ))}
    </section>
  )
}

function Ready({ view, reload }: { view: CandidatesView; reload: () => Promise<void> }) {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const dateText = useDateText()
  const [myProfile, setMyProfile] = useState<number>()
  const [pending, setPending] = useState<Pending>()
  const [reporting, setReporting] = useState<number>()
  const [message, setMessage] = useState<{ text: string; mutual?: boolean }>()
  const [error, setError] = useState<string>()
  const [busy, run] = useBusy()
  // Тексты вопросов — один запрос на всю страницу; каждая карточка берёт из него свои темы
  const questionText = useQuestionTexts(myProfile)
  // Кому человек уже ответил в списке, который сейчас на экране. Карточку убираем сразу, не
  // дожидаясь нового списка: если он не загрузится, карточка с кнопками осталась бы, а второе
  // нажатие дало бы ошибку. Новый список сервер пришлёт уже без этих людей.
  const [answered, setAnswered] = useState<{ list: CandidatesView; numbers: number[] }>()
  const hidden = answered?.list === view ? answered.numbers : []
  const candidates = view.candidates.filter(({ profile }) => !hidden.includes(profile.number))

  const loadPending = useCallback(() => {
    api
      .get<Pending>('/api/v1/interests')
      .then(setPending)
      .catch(() => undefined)
  }, [])

  useOnMount(() => {
    loadPending()
    api
      .get<ProfileView[]>('/api/v1/profiles')
      .then((profiles) => setMyProfile(profiles[0]?.id))
      .catch(() => undefined)
  })

  async function answer(number: number, interested: boolean) {
    setError(undefined)
    setMessage(undefined)
    try {
      const result = await api.post<{ mutual: boolean } | undefined>(
        `/api/v1/candidates/${number}/${interested ? 'interest' : 'decline'}`,
      )
      setAnswered({ list: view, numbers: [...hidden, number] })
      if (interested) setMessage({ text: result?.mutual ? t('match.mutual') : t('match.interestSent'), mutual: result?.mutual })
      await reload()
      loadPending()
    } catch (e) {
      setError(errorText(e))
    }
  }

  return (
    <div className="stack loose">
      <p className="note">{t('match.percentNote')}</p>
      {message && (
        <OkText>
          {message.text}{' '}
          {message.mutual && (
            <Link to="/pairs">
              <strong>{t('nav.pairs')}</strong>
            </Link>
          )}
        </OkText>
      )}
      <ErrorText>{error}</ErrorText>
      {candidates.length === 0 && <Empty icon={<Search />}>{t('match.empty')}</Empty>}
      {candidates.map(({ profile, match }) => (
        <article className="card person" key={profile.number}>
          <PersonHead title={t('match.number', { id: profile.number })} profile={profile} percent={match.percent} />
          <CandidateFacts profile={profile} />
          <MatchBlock match={match} questionText={questionText} />
          {reporting === profile.number ? (
            <ReportForm
              profileNumber={profile.number}
              onCancel={() => setReporting(undefined)}
              onDone={() => {
                setReporting(undefined)
                setMessage({ text: t('report.sent') })
                void reload()
              }}
            />
          ) : (
            <div className="person-actions">
              <div className="actions">
                <button
                  className="button primary"
                  type="button"
                  disabled={busy}
                  onClick={() => void run(() => answer(profile.number, true))}
                >
                  <Heart />
                  {t('match.interest')}
                </button>
                <button
                  className="button"
                  type="button"
                  disabled={busy}
                  onClick={() => void run(() => answer(profile.number, false))}
                >
                  <X />
                  {t('match.decline')}
                </button>
                <button className="button quiet small push" type="button" onClick={() => setReporting(profile.number)}>
                  <Flag />
                  {t('pairs.report')}
                </button>
              </div>
              <small className="note">{t('match.declineNote')}</small>
            </div>
          )}
        </article>
      ))}
      {pending && pending.pending.length > 0 && (
        <section className="card flat">
          <h2 className="section-title">
            <Clock aria-hidden="true" />
            {t('match.pendingTitle')}
            <span className="badge">
              {pending.pending.length}/{pending.limit}
            </span>
          </h2>
          <p className="note">{t('match.pendingLead', { limit: pending.limit })}</p>
          <ul className="rows">
            {pending.pending.map((item) => (
              <li key={item.profileNumber}>
                <span className="icon-badge accent">
                  <Hourglass />
                </span>
                <span>{t('match.pendingItem', { id: item.profileNumber, date: dateText(item.expiresAt) })}</span>
              </li>
            ))}
          </ul>
        </section>
      )}
    </div>
  )
}
