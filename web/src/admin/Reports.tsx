import { useCallback, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { api, type Penalty } from '../api'
import { ErrorText, Field, useDateText, useErrorText, useOnMount } from '../ui'

interface ReportView {
  report: { id: number; reporterProfileId: number; targetProfileId: number; reason: string; text: string | null; dueAt: string }
  overdue: boolean
  proposed: Penalty['kind'] | null
  earlier: Penalty[]
}

/** Жалобы (срок 24 часа) и обжалования мер. Меру по лестнице подсказывает сервер, решает человек. */
export default function Reports({ chief }: { chief: boolean }) {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const dateText = useDateText()
  const [reports, setReports] = useState<ReportView[]>([])
  const [appeals, setAppeals] = useState<Penalty[]>([])
  const [note, setNote] = useState('')
  const [error, setError] = useState<string>()

  const load = useCallback(async () => {
    try {
      setReports(await api.get<ReportView[]>('/api/admin/v1/reports'))
      if (chief) setAppeals(await api.get<Penalty[]>('/api/admin/v1/appeals'))
    } catch (e) {
      setError(errorText(e))
    }
  }, [chief, errorText])

  useOnMount(() => void load())

  async function send(url: string, body: unknown) {
    setError(undefined)
    try {
      await api.post(url, body)
      setNote('')
      await load()
    } catch (e) {
      setError(errorText(e))
    }
  }

  return (
    <section>
      <h3>{t('adminReports.title')}</h3>
      {reports.length === 0 && <p className="note">{t('adminReports.empty')}</p>}
      <ul className="list">
        {reports.map(({ report, overdue, proposed, earlier }) => (
          <li key={report.id}>
            <strong>{t('adminReports.item', { id: report.id, from: report.reporterProfileId, to: report.targetProfileId })}</strong>
            <span>{t(`report.reasons.${report.reason}`)}</span>
            {report.text && <span>{report.text}</span>}
            <span className={overdue ? 'error' : undefined}>
              {overdue ? t('adminPairs.overdue') : t('adminPairs.due', { date: dateText(report.dueAt, true) })}
            </span>
            <small>
              {proposed && `${t('adminReports.proposed')}: ${t(`inbox.kind.${proposed}`)}`}
              {earlier.length > 0 && ` · ${t('adminReports.earlier', { count: earlier.length })}`}
            </small>
            <Field label={t('adminReports.note')} name={`note-${report.id}`} maxLength={500} value={note} onChange={(e) => setNote(e.target.value)} />
            <span className="actions">
              <button
                className="button small"
                type="button"
                onClick={() => void send(`/api/admin/v1/reports/${report.id}/resolve`, { justified: true, note })}
              >
                {t('adminReports.justified')}
              </button>
              <button
                className="button small"
                type="button"
                onClick={() => void send(`/api/admin/v1/reports/${report.id}/resolve`, { justified: false, note })}
              >
                {t('adminReports.rejected')}
              </button>
            </span>
          </li>
        ))}
      </ul>
      {chief && (
        <>
          <h3>{t('adminReports.appeals')}</h3>
          {appeals.length === 0 && <p className="note">{t('adminReports.appealsEmpty')}</p>}
          <ul className="list">
            {appeals.map((penalty) => (
              <li key={penalty.id}>
                <strong>{t('adminReports.appealItem', { id: penalty.id, profile: penalty.profileId })}</strong>
                <span>
                  {t(`inbox.kind.${penalty.kind}`)} · {t(`report.reasons.${penalty.reason}`, { defaultValue: penalty.reason })}
                </span>
                <span>{penalty.appealText}</span>
                <span className="actions">
                  <button
                    className="button small"
                    type="button"
                    onClick={() => void send(`/api/admin/v1/penalties/${penalty.id}/decision`, { cancel: true })}
                  >
                    {t('adminReports.cancel')}
                  </button>
                  <button
                    className="button small"
                    type="button"
                    onClick={() => void send(`/api/admin/v1/penalties/${penalty.id}/decision`, { cancel: false })}
                  >
                    {t('adminReports.uphold')}
                  </button>
                </span>
              </li>
            ))}
          </ul>
        </>
      )}
      <ErrorText>{error}</ErrorText>
    </section>
  )
}
