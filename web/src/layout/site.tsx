import { useEffect, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, NavLink, Outlet, useLocation } from 'react-router-dom'
import { LogoMark } from '../brand'
import { useSession } from '../session'
import { LanguageSwitch } from '../ui'

// Год в подвале считаем один раз при загрузке: вызывать Date при каждой отрисовке незачем
const year = new Date().getFullYear()

/** true, когда страницу прокрутили вниз: шапка над картинкой становится непрозрачной. */
function useScrolled(threshold = 24) {
  const [scrolled, setScrolled] = useState(false)
  useEffect(() => {
    const onScroll = () => setScrolled(window.scrollY > threshold)
    onScroll()
    window.addEventListener('scroll', onScroll, { passive: true })
    return () => window.removeEventListener('scroll', onScroll)
  }, [threshold])
  return scrolled
}

/**
 * При переходе на другую страницу показываем её с начала, а по ссылке вида «/#faq» —
 * прокручиваем к нужному блоку. Сам браузер этого в одностраничном сайте не делает.
 */
export function ScrollManager() {
  const { pathname, hash } = useLocation()
  useEffect(() => {
    if (hash) {
      document.getElementById(hash.slice(1))?.scrollIntoView?.()
    } else {
      window.scrollTo(0, 0)
    }
  }, [pathname, hash])
  return null
}

/** Шапка и подвал открытых страниц: главная, правила, вход, регистрация. */
export default function PublicLayout() {
  const { t } = useTranslation()
  const { pathname } = useLocation()
  const scrolled = useScrolled()
  const home = pathname === '/'
  const auth = ['/login', '/register', '/reset'].includes(pathname) || pathname.startsWith('/claim/')

  return (
    <>
      <a className="skip-link" href="#main">
        {t('ui.skip')}
      </a>
      <SiteHeader floating={home} over={home && !scrolled} plain={auth} />
      <main id="main">
        <Outlet />
      </main>
      {!auth && <SiteFooter />}
    </>
  )
}

function SiteHeader({ floating, over, plain }: { floating: boolean; over: boolean; plain: boolean }) {
  const { t } = useTranslation()
  const { me } = useSession()
  const staff = me?.role === 'MANAGER' || me?.role === 'CHIEF_MANAGER'

  return (
    <header className={`site-header ${floating ? 'floating' : ''} ${over ? 'over' : ''}`}>
      <div className="container bar">
        <Link className="brand" to="/">
          <LogoMark />
          {t('appName')}
        </Link>
        {!plain && (
          <nav className="site-nav" aria-label={t('layout.mainNav')}>
            <Link to="/#how">{t('layout.how')}</Link>
            <Link to="/#principles">{t('layout.principles')}</Link>
            <Link to="/#faq">{t('layout.faq')}</Link>
            {/* NavLink сам ставит aria-current="page" — по нему ссылка выделена на странице правил */}
            <NavLink to="/rules">{t('layout.rules')}</NavLink>
          </nav>
        )}
        <LanguageSwitch />
        {!plain &&
          (me?.role ? (
            <Link className="button primary small" to={staff ? '/admin' : '/cabinet'}>
              {staff ? t('admin.title') : t('layout.cabinet')}
            </Link>
          ) : (
            <Link className="button small" to="/login">
              {t('home.login')}
            </Link>
          ))}
      </div>
    </header>
  )
}

function SiteFooter() {
  const { t } = useTranslation()
  return (
    <footer className="site-footer on-dark">
      <div className="container footer-grid">
        <div className="footer-about">
          <Link className="brand" to="/">
            <LogoMark />
            {t('appName')}
          </Link>
          <p>{t('layout.footerAbout')}</p>
        </div>
        <nav aria-label={t('layout.footerService')}>
          <h3>{t('layout.footerService')}</h3>
          <ul>
            <li>
              <Link to="/#how">{t('layout.how')}</Link>
            </li>
            <li>
              <Link to="/#principles">{t('layout.principles')}</Link>
            </li>
            <li>
              <Link to="/#safety">{t('layout.safety')}</Link>
            </li>
            <li>
              <Link to="/rules">{t('layout.rules')}</Link>
            </li>
          </ul>
        </nav>
        <nav aria-label={t('layout.footerAccount')}>
          <h3>{t('layout.footerAccount')}</h3>
          <ul>
            <li>
              <Link to="/login">{t('home.login')}</Link>
            </li>
            <li>
              <Link to="/register">{t('home.register')}</Link>
            </li>
            <li>
              <Link to="/admin">{t('layout.forManagers')}</Link>
            </li>
          </ul>
        </nav>
      </div>
      <div className="container footer-bottom">
        <span>{t('layout.rights', { year })}</span>
        <strong>{t('home.fictional')}</strong>
      </div>
    </footer>
  )
}
