import { useTranslation } from 'react-i18next'
import { ChevronRight, MapPin, Scale, ShieldCheck } from 'lucide-react'
import { Ornament } from '../brand'

const items = [
  ['contact', 3],
  ['pressure', 2],
  ['fake', 1],
] as const

/** Правила сервиса и меры за нарушения — те же, что применяет менеджер в своей панели. */
export default function Rules() {
  const { t } = useTranslation()
  return (
    <div className="band">
      <article className="container narrow prose">
        <header className="band-head">
          {/* data-title — название для вкладки браузера: без него вышло бы «Правила Kismet — Kismet» */}
          <h1 data-title={t('layout.rules')}>{t('rules.title')}</h1>
          <Ornament />
          <p>{t('rules.lead')}</p>
        </header>

        <h2>{t('rules.whoTitle')}</h2>
        <ul>
          {[1, 2, 3].map((n) => (
            <li key={n}>{t(`rules.who.${n}`)}</li>
          ))}
        </ul>

        <h2>{t('rules.forbiddenTitle')}</h2>
        <p className="note">{t('rules.forbiddenLead')}</p>
        <ul className="ladder" style={{ paddingLeft: 0 }}>
          {items.map(([key, count]) => (
            <li key={key}>
              <strong>{t(`rules.items.${key}.title`)}</strong>
              <span className="path">
                {Array.from({ length: count }, (_, index) => (
                  <span key={index} className="row" style={{ gap: '0.4rem' }}>
                    {index > 0 && <ChevronRight aria-hidden="true" />}
                    <span className={`badge ${index === count - 1 ? 'danger' : 'warn'}`}>
                      {t(`rules.items.${key}.steps.${index + 1}`)}
                    </span>
                  </span>
                ))}
              </span>
            </li>
          ))}
        </ul>

        <h2>{t('rules.appealTitle')}</h2>
        <p className="callout">
          <Scale aria-hidden="true" />
          <span>{t('rules.appeal')}</span>
        </p>

        <h2>{t('rules.meetTitle')}</h2>
        <div className="callout accent">
          <MapPin aria-hidden="true" />
          <ul style={{ paddingLeft: '1.1rem' }}>
            {[1, 2, 3].map((n) => (
              <li key={n}>{t(`rules.meet.${n}`)}</li>
            ))}
          </ul>
        </div>

        <h2>{t('rules.dataTitle')}</h2>
        <p className="callout">
          <ShieldCheck aria-hidden="true" />
          <span>{t('rules.data')}</span>
        </p>
      </article>
    </div>
  )
}
