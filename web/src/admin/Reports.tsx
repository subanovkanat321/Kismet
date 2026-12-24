import { useCallback, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Flag, Scale } from 'lucide-react'
import { api, type EarlierPenalty, type Penalty } from '../api'
import { Empty, ErrorText, Field, Loading, PageHead, useConfirm, useDateText, useErrorText, useOnMount } from '../ui'
import { useAdmin } from './context'
import { Due } from './parts'

interface ReportView {
  report: { id: number; reporterProfileId: number; targetProfileId: number; reason: string; text: string | null; dueAt: string }
  overdue: boolean
  proposed: Penalty['kind'] | null
  /** Прежние меры этого человека — в том числе полученные с прежней анкетой. */
  earlier: EarlierPenalty[]
}

const kindTone = { WARNING: 'warn', RESTRICTION: 'warn', BAN: 'danger' } as const

/** Жалобы (срок 24 часа) и обжалования мер. Меру по лестнице подсказывает сервер, решает человек. */
export default function Reports() {
  const { t } = useTranslation()
  const { chief, refreshWork } = useAdmin()
  const errorText = useErrorText()
  const dateText = useDateText()
  const confirm = useConfirm()
  const [reports, setReports] = useState<ReportView[]>()
  const [appeals, setAppeals] = useState<Penalty[]>([])
  // Заметка у каждой жалобы своя: иначе текст, набранный в одной, появился бы во всех
  const [notes, setNotes] = useState<Record<number, string>>({})
  const [error, setError] = useState<string>()
  const [busy, setBusy] = useState(false)

  const load = useCallback(async () => {
    // Жалобы и обжалования друг от друга не зависят: запрашиваем их одновременно, а не по
    // очереди — страница открывается быстрее. Каждый список встаёт на место, как только пришёл
    const lists = [api.get<ReportView[]>('/api/admin/v1/reports').then(setReports)]
    if (chief) lists.push(api.get<Penalty[]>('/api/admin/v1/appeals').then(setAppeals))
    try {
      await Promise.all(lists)
    } catch (e) {
      setError(errorText(e))
    }
  }, [chief, errorText])

  useOnMount(() => void load())

  async function send(url: string, body: unknown) {
    setError(undefined)
    setBusy(true)
    try {
      await api.post(url, body)
      await load()
      refreshWork()
    } catch (e) {
      setError(errorText(e))
    } finally {
      setBusy(false)
    }
  }

  async function resolve(view: ReportView, justified: boolean) {
    const { id, targetProfileId } = view.report
    if (justified) {
      const agreed = await confirm({
        title: t('adm.reports.applyTitle', { id: targetProfileId }),
        text: t('adm.reports.applyText'),
        confirmLabel: t('adm.reports.apply'),
        danger: true,
      })
      if (!agreed) return
    }
    await send(`/api/admin/v1/reports/${id}/resolve`, { justified, note: notes[id] ?? '' })
  }

  return (
    <>
      <PageHead title={t('adminReports.title')} lead={t('adm.reports.lead')} />
      <div className="stack loose">
        <ErrorText>{error}</ErrorText>
        {!reports && !error && <Loading />}
        {reports?.length === 0 && <Empty icon={<Flag />}>{t('adminReports.empty')}</Empty>}
        {reports && reports.length > 0 && (
          <ul className="tasks">
            {reports.map((view) => {
              const { report, overdue, proposed, earlier } = view
              return (
                <li key={report.id} className={overdue ? 'overdue' : undefined}>
                  <span className="icon-badge accent">
                    <Flag aria-hidden="true" />
                  </span>
                  <div>
                    <strong>{t('adminReports.item', { id: report.id, from: report.reporterProfileId, to: report.targetProfileId })}</strong>
                    <span className="task-marks">
                      <Due at={report.dueAt} overdue={overdue} />
                      {earlier.length > 0 && <span className="badge warn">{t('adminReports.earlier', { count: earlier.length })}</span>}
                    </span>
                  </div>
                  <div className="task-more stack">
                    <dl className="facts">
                      <div>
                        <dt>{t('adm.reports.about')}</dt>
                        <dd>{t(`report.reasons.${report.reason}`)}</dd>
                      </div>
                      {report.text && (
                        <div>
                          <dt>{t('adm.reports.words')}</dt>
                          <dd>{report.text}</dd>
                        </div>
                      )}
                      {earlier.length > 0 && (
                        <div>
                          <dt>{t('adm.reports.earlierTitle')}</dt>
                          <dd>
                            <ul className="plain">
                              {earlier.map((penalty) => (
                                <li key={penalty.id}>
                                  {t(`inbox.kind.${penalty.kind}`)} · {dateText(penalty.createdAt)} ·{' '}
                                  {t(`report.reasons.${penalty.reason}`, { defaultValue: penalty.reason })}
                                  {penalty.appealStatus === 'CANCELLED' && ` · ${t('adm.reports.cancelled')}`}
                                </li>
                              ))}
                            </ul>
                          </dd>
                        </div>
                      )}
                      {proposed && (
                        <div>
                          <dt>{t('adminReports.proposed')}</dt>
                          <dd>
                            <span className={`badge ${kindTone[proposed]}`}>{t(`inbox.kind.${proposed}`)}</span>
                          </dd>
                        </div>
                      )}
                    </dl>
                    <Field
                      label={t('adminReports.note')}
                      name={`note-${report.id}`}
                      maxLength={500}
                      value={notes[report.id] ?? ''}
                      onChange={(e) => setNotes((all) => ({ ...all, [report.id]: e.target.value }))}
                    />
                    <div className="actions">
                      <button className="button small danger" type="button" disabled={busy} onClick={() => void resolve(view, true)}>
                        {t('adminReports.justified')}
                      </button>
                      <button className="button small" type="button" disabled={busy} onClick={() => void resolve(view, false)}>
                        {t('adminReports.rejected')}
                      </button>
                    </div>
                  </div>
                </li>
              )
            })}
          </ul>
        )}

        {chief && (
          <section className="stack" aria-labelledby="appeals-title">
            <h2 className="section-title" id="appeals-title">
              <Scale aria-hidden="true" />
              {t('adminReports.appeals')}
            </h2>
            <p className="note">{t('adm.reports.appealsLead')}</p>
            {appeals.length === 0 && <p className="note">{t('adminReports.appealsEmpty')}</p>}
            {appeals.length > 0 && (
              <ul className="tasks">
                {appeals.map((penalty) => (
                  <li key={penalty.id}>
                    <span className="icon-badge deep">
                      <Scale aria-hidden="true" />
                    </span>
                    <div>
                      <strong>{t('adminReports.appealItem', { id: penalty.id, profile: penalty.profileId })}</strong>
                      <span className="task-marks">
                        <span className={`badge ${kindTone[penalty.kind]}`}>{t(`inbox.kind.${penalty.kind}`)}</span>
                        <span className="badge">{t(`report.reasons.${penalty.reason}`, { defaultValue: penalty.reason })}</span>
                      </span>
                    </div>
                    <div className="task-more stack">
                      {penalty.appealText && (
                        <dl className="facts">
                          <div>
                            <dt>{t('adm.reports.appealWords')}</dt>
                            <dd>{penalty.appealText}</dd>
                          </div>
                        </dl>
                      )}
                      <div className="actions">
                        <button
                          className="button small deep"
                          type="button"
                          disabled={busy}
                          onClick={() => void send(`/api/admin/v1/penalties/${penalty.id}/decision`, { cancel: true })}
                        >
                          {t('adminReports.cancel')}
                        </button>
                        <button
                          className="button small"
                          type="button"
                          disabled={busy}
                          onClick={() => void send(`/api/admin/v1/penalties/${penalty.id}/decision`, { cancel: false })}
                        >
                          {t('adminReports.uphold')}
                        </button>
                      </div>
                    </div>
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
