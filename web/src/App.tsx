import { useTranslation } from 'react-i18next'
import { languageNames, languages } from './i18n'

export default function App() {
  const { t, i18n } = useTranslation()

  return (
    <main className="page">
      <h1>{t('appName')}</h1>
      <p className="tagline">{t('tagline')}</p>
      <p>{t('inDevelopment')}</p>
      <nav aria-label={t('language')} className="languages">
        {languages.map((language) => (
          <button
            key={language}
            type="button"
            aria-pressed={i18n.language === language}
            onClick={() => void i18n.changeLanguage(language)}
          >
            {languageNames[language]}
          </button>
        ))}
      </nav>
    </main>
  )
}
