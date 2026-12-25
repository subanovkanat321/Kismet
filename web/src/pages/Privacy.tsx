import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'
import { Construction, Eye, Mail } from 'lucide-react'
import { Ornament } from '../brand'

const ask = [1, 2, 3, 4, 5, 6] as const
const see = ['candidates', 'mutual', 'manager', 'others'] as const
const keep = ['profile', 'selfie', 'claim', 'request', 'code', 'session', 'backup', 'journal'] as const
const remove = [1, 2, 3] as const

/**
 * «Ваши данные» простыми словами: что спрашиваем, кто видит, сколько хранится, как удалить.
 * Каждая строка сверена с кодом сервера: сроки — те, по которым он на самом деле стирает.
 * Меняется правило в коде — меняется и строка здесь (правило проекта: сайт не обещает того,
 * чего код не делает).
 */
export default function Privacy() {
  const { t } = useTranslation()
  return (
    <div className="band">
      <article className="container narrow prose">
        <header className="band-head">
          <h1 data-title={t('privacy.tab')}>{t('privacy.title')}</h1>
          <Ornament />
          <p>{t('privacy.lead')}</p>
        </header>

        <p className="callout warn">
          <Construction aria-hidden="true" />
          <span>{t('privacy.draft')}</span>
        </p>

        <h2>{t('privacy.askTitle')}</h2>
        <ul>
          {ask.map((n) => (
            <li key={n}>{t(`privacy.ask.${n}`)}</li>
          ))}
        </ul>

        <h2>{t('privacy.seeTitle')}</h2>
        <dl className="facts-list">
          {see.map((key) => (
            <div key={key}>
              <dt>{t(`privacy.see.${key}.who`)}</dt>
              <dd>{t(`privacy.see.${key}.what`)}</dd>
            </div>
          ))}
        </dl>
        <p className="callout">
          <Eye aria-hidden="true" />
          <span>{t('privacy.seeNote')}</span>
        </p>
        <p className="callout">
          <Mail aria-hidden="true" />
          <span>{t('privacy.mailNote')}</span>
        </p>

        <h2>{t('privacy.keepTitle')}</h2>
        <dl className="facts-list terms">
          {keep.map((key) => (
            <div key={key}>
              <dt>{t(`privacy.keep.${key}.what`)}</dt>
              <dd>{t(`privacy.keep.${key}.term`)}</dd>
            </div>
          ))}
        </dl>

        <h2>{t('privacy.deleteTitle')}</h2>
        <ul>
          {remove.map((n) => (
            <li key={n}>{t(`privacy.delete.${n}`)}</li>
          ))}
        </ul>
        <p className="note">{t('privacy.remains')}</p>

        <p>
          {t('privacy.helpLink')} <Link to="/help">{t('layout.help')}</Link>
        </p>
      </article>
    </div>
  )
}
