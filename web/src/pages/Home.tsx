import { useTranslation } from 'react-i18next'
import { Link, Navigate } from 'react-router-dom'
import { useSession } from '../session'

export default function Home() {
  const { t } = useTranslation()
  const { me } = useSession()
  if (me?.role === 'PARTICIPANT' || me?.role === 'REPRESENTATIVE') return <Navigate to="/cabinet" replace />

  return (
    <>
      <p className="tagline">{t('tagline')}</p>
      <p>{t('home.lead')}</p>
      <p>{t('home.noChat')}</p>
      <div className="actions">
        <Link className="button primary" to="/register">
          {t('home.register')}
        </Link>
        <Link className="button" to="/login">
          {t('home.login')}
        </Link>
      </div>
      <p className="note">{t('home.fictional')}</p>
    </>
  )
}
