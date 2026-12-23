import { useEffect, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, NavLink, Outlet, useLocation } from 'react-router-dom'
import { LogoMark } from '../brand'
import { useSession } from '../session'
import { LanguageSwitch, ThemeSwitch } from '../ui'

// Год в подвале считаем один раз при загрузке: вызывать Date при каждой отрисовке незачем
const year = new Date().getFullYear()

/** true, когда страницу прокрутили вниз: под шапкой появляется тень. */
function useScrolled(threshold = 8) {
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
  const home = pathname === '/'
  const auth = ['/login', '/register', '/reset'].includes(pathname) || pathname.startsWith('/claim/')

  return (
    <>
      <a className="skip-link" href="#main">
        {t('ui.skip')}
      </a>
      <SiteHeader home={home} plain={auth} />
      <main id="main">
        <Outlet />
      </main>
      {!auth && <SiteFooter />}
    </>
  )
}

/**
 * Шапка. На широком экране разделы и кнопки входа стоят в строке; на телефоне они убраны в меню,
 * которое открывает кнопка с тремя чертами. На страницах входа (plain) остаются только знак и язык.
 */
function SiteHeader({ home, plain }: { home: boolean; plain: boolean }) {
  const { t } = useTranslation()
  const { me } = useSession()
  const scrolled = useScrolled()
  const [open, setOpen] = useState(false)
  const staff = me?.role === 'MANAGER' || me?.role === 'CHIEF_MANAGER'
  const close = () => setOpen(false)

  // Открытое меню закрывается клавишей Esc
  useEffect(() => {
    if (!open) return
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setOpen(false)
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [open])

  const sections = (
    <>
      <Link to="/#how" onClick={close}>
        {t('layout.how')}
      </Link>
      <Link to="/#principles" onClick={close}>
        {t('layout.principles')}
      </Link>
      <Link to="/#faq" onClick={close}>
        {t('layout.faq')}
      </Link>
      {/* NavLink сам ставит aria-current="page" — по нему ссылка выделена на странице правил */}
      <NavLink to="/rules" onClick={close}>
        {t('layout.rules')}
      </NavLink>
    </>
  )

  const account = (size: string) =>
    me?.role ? (
      <Link className={`button primary ${size}`} to={staff ? '/admin' : '/cabinet'} onClick={close}>
        {staff ? t('admin.title') : t('layout.cabinet')}
      </Link>
    ) : (
      <>
        <Link className={`button ${size}`} to="/login" onClick={close}>
          {t('home.login')}
        </Link>
        <Link className={`button primary ${size}`} to="/register" onClick={close}>
          {t('home.register')}
        </Link>
      </>
    )

  const look = [home && !scrolled ? 'flat' : '', scrolled ? 'scrolled' : '', home ? 'progress' : ''].join(' ')

  return (
    <header className={`site-header ${look}`}>
      <div className="container bar">
        <Link className="brand" to="/" onClick={close}>
          <LogoMark />
          {t('appName')}
        </Link>
        {!plain && (
          <nav className="site-nav" aria-label={t('layout.mainNav')}>
            {sections}
          </nav>
        )}
        <LanguageSwitch />
        {!plain && <div className="header-actions">{account('small')}</div>}
        {!plain && (
          <button
            className="menu-button"
            type="button"
            aria-label={t('layout.menu')}
            aria-expanded={open}
            aria-controls="site-menu"
            onClick={() => setOpen(!open)}
          >
            <i aria-hidden="true" />
          </button>
        )}
      </div>
      {!plain && open && (
        <nav id="site-menu" className="site-menu" aria-label={t('layout.mainNav')}>
          {sections}
          <div className="actions">{account('')}</div>
        </nav>
      )}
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
          <div className="footer-theme">
            <span>{t('theme.title')}</span>
            <ThemeSwitch compact />
          </div>
        </div>
        <nav aria-label={t('layout.footerService')}>
          <h2>{t('layout.footerService')}</h2>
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
          <h2>{t('layout.footerAccount')}</h2>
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
