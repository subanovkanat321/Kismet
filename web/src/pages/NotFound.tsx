import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'
import { Compass } from 'lucide-react'

export default function NotFound() {
  const { t } = useTranslation()
  return (
    <div className="band">
      <div className="container narrow">
        <div className="empty">
          <Compass />
          <h1 style={{ fontSize: '2.2rem' }}>{t('ui.notFoundTitle')}</h1>
          <p>{t('ui.notFoundText')}</p>
          <Link className="button primary" to="/">
            {t('ui.toHome')}
          </Link>
        </div>
      </div>
    </div>
  )
}
