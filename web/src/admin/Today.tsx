import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { CircleCheck, ClipboardCheck, Flag, Hourglass, PhoneCall, Scale, TriangleAlert, UserRoundCheck, UserRoundPlus } from 'lucide-react'
import { api } from '../api'
import { weekdayText } from '../text'
import { PageHead, useLanguage, useOnMount } from '../ui'
import { MeterList, StatTile, StepBars, useCount, type BarRow } from './charts'
import { useAdmin } from './context'

/** Первая страница панели: что нужно сделать сейчас и как идут дела (только числа, без анкет). */
export default function Today() {
  const { t } = useTranslation()
  const language = useLanguage()
  const { chief, work } = useAdmin()
  const count = useCount()
  const [metrics, setMetrics] = useState<Record<string, number>>()

  useOnMount(() => {
    api
      .get<Record<string, number>>('/api/admin/v1/metrics')
      .then(setMetrics)
      .catch(() => undefined)
  })

  // Дату берём один раз при открытии страницы: отрисовка не должна зависеть от часов
  const [now] = useState(() => new Date())
  const today = weekdayText(now, language)

  // Пометка под числом. overdue задан только там, где у дела есть срок: просроченные — красная
  // пометка со значком, все в срок — зелёная. Где срока нет, под числом пусто.
  function state(total: number | undefined, overdue?: number) {
    if (total === undefined) return null
    if (total === 0) return <span className="stat-note">{t('adm.today.none')}</span>
    if (overdue === undefined) return null
    if (overdue > 0) {
      return (
        <span className="stat-note late">
          <TriangleAlert aria-hidden="true" />
          {t('adm.today.overdue', { count: overdue })}
        </span>
      )
    }
    return (
      <span className="stat-note in-time">
        <CircleCheck aria-hidden="true" />
        {t('adm.today.onTime')}
      </span>
    )
  }

  const steps = (names: string[]): BarRow[] =>
    names.map((name) => ({ name: t(`adm.today.steps.${name}`), value: metrics?.[name] ?? 0 }))
  const share = (percent: number) => t('adm.today.share', { percent })
  const profileSteps = steps(['profiles', 'submitted', 'approved'])
  const pairSteps = steps(['pairs', 'introduced', 'met', 'engaged'])
  const needed = metrics?.gateNeeded ?? 0
  const men = metrics?.approvedMen ?? 0
  const women = metrics?.approvedWomen ?? 0

  return (
    <>
      <PageHead title={t('adm.nav.today')} lead={`${today}. ${t('adm.today.lead')}`} />

      <section aria-labelledby="work-title">
        <h2 className="section-title" id="work-title">
          {t('adm.today.work')}
        </h2>
        <div className="stats">
          <StatTile to="/admin/reviews" label={t('adm.today.reviews')} value={work?.reviews} icon={ClipboardCheck}>
            {state(work?.reviews, work?.reviewsOverdue)}
          </StatTile>
          <StatTile to="/admin/pairs" label={t('adm.today.calls')} value={work?.calls} icon={PhoneCall}>
            {state(work?.calls, work?.callsOverdue)}
          </StatTile>
          <StatTile to="/admin/reports" label={t('adm.today.reports')} value={work?.reports} icon={Flag}>
            {state(work?.reports, work?.reportsOverdue)}
          </StatTile>
          {chief && (
            <StatTile to="/admin/reports" label={t('adm.today.appeals')} value={work?.appeals} icon={Scale}>
              {state(work?.appeals)}
            </StatTile>
          )}
          <StatTile to="/admin/reviews" label={t('adm.today.claims')} value={work?.claims} icon={UserRoundCheck}>
            {state(work?.claims)}
          </StatTile>
          <StatTile to="/admin/invites" label={t('adm.requests.title')} value={work?.requests} icon={UserRoundPlus}>
            {state(work?.requests)}
          </StatTile>
        </div>
      </section>

      {metrics && (
        <div className="panels">
          {/* Порог приходит с сервера; без него шкалу «сколько из скольких» рисовать не из чего */}
          {needed > 0 && (
          <section className="card stack" aria-labelledby="gate-title">
            <h2 className="section-title" id="gate-title">
              <Hourglass aria-hidden="true" />
              {t('adm.today.gateTitle')}
            </h2>
            <p className="note">
              {men >= needed && women >= needed ? t('adm.today.gateOpen') : t('adm.today.gateClosed', { needed })}
            </p>
            <MeterList
              label={t('adm.today.gateTitle')}
              rows={[
                { name: t('adm.today.men'), value: men, limit: needed, figure: t('adm.today.of', { count: men, needed }), reached: t('adm.today.enough') },
                { name: t('adm.today.women'), value: women, limit: needed, figure: t('adm.today.of', { count: women, needed }), reached: t('adm.today.enough') },
              ]}
            />
          </section>
          )}

          <section className="card stack" aria-labelledby="reports-title">
            <h2 className="section-title" id="reports-title">
              <Flag aria-hidden="true" />
              {t('adm.today.reportsTitle')}
            </h2>
            <dl className="figures">
              <div>
                <dt>{t('adm.today.reportsOpen')}</dt>
                <dd>{count(metrics.reportsOpen ?? 0)}</dd>
              </div>
              <div>
                <dt>{t('adm.today.reportsAll')}</dt>
                <dd>{count(metrics.reports ?? 0)}</dd>
              </div>
            </dl>
          </section>

          <section className="card stack" aria-labelledby="profiles-title">
            <h2 className="section-title" id="profiles-title">
              {t('adm.today.profilesTitle')}
            </h2>
            <p className="note">{t('adm.today.allTime')}</p>
            <StepBars label={t('adm.today.profilesTitle')} rows={profileSteps} first={t('adm.today.first')} share={share} />
          </section>

          <section className="card stack" aria-labelledby="pairs-title">
            <h2 className="section-title" id="pairs-title">
              {t('adm.today.pairsTitle')}
            </h2>
            <p className="note">{t('adm.today.allTime')}</p>
            <StepBars label={t('adm.today.pairsTitle')} rows={pairSteps} first={t('adm.today.first')} share={share} />
          </section>
        </div>
      )}
    </>
  )
}
