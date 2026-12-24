import { useEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, NavLink, Outlet, useLocation } from 'react-router-dom'
import { LogoMark } from '../brand'
import { tabTitle } from '../i18n'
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

const SCREEN_CHANGED = 'kismet:screen'

/**
 * Экран сменился, а адрес остался прежним — об этом говорит сама страница (панель менеджера:
 * форма входа ↔ разделы). ScrollManager поступает как при переходе: ставит фокус на заголовок
 * нового экрана. Иначе фокус остался бы на исчезнувшей кнопке, то есть нигде, и человек с
 * клавиатурой или программой чтения с экрана оказался бы в начале страницы, не зная, что изменилось.
 */
export function screenChanged() {
  window.dispatchEvent(new Event(SCREEN_CHANGED))
}

/**
 * То же для страницы из нескольких экранов на одном адресе (форма → код из письма): говорит
 * о смене экрана каждый раз, когда меняется его имя. При первом показе страницы молчит.
 */
export function useScreen(screen: string) {
  const shown = useRef(screen)
  useEffect(() => {
    if (shown.current === screen) return
    shown.current = screen
    screenChanged()
  }, [screen])
}

/**
 * То, что при переходе на другую страницу делает браузер, а в одностраничном сайте не происходит
 * само, потому что страница на самом деле не загружается заново:
 *
 * - показываем страницу с начала, а по ссылке вида «/#faq» прокручиваем к нужному блоку;
 * - называем страницу во вкладке: «Правила — Kismet». Название берём из заголовка h1, поэтому
 *   новой странице ничего для этого делать не нужно. По нему страницу находят среди вкладок,
 *   в закладках и в истории;
 * - ставим фокус на заголовок h1 новой страницы. Иначе фокус остаётся на нажатой ссылке меню:
 *   программа чтения с экрана молчит, будто ничего не произошло, а клавиша Tab ведёт дальше по
 *   меню, а не по новой странице.
 *
 * Фокус не двигаем в трёх случаях: сайт только что открыли (браузер сам начинает с начала
 * страницы); ссылка ведёт к блоку («/#faq»); человек ещё ничего не нажимал — значит, перешёл
 * не он, а сайт сам увёл его, например на страницу входа.
 *
 * Экран может смениться и без смены адреса: в панели менеджера форма входа и разделы живут на
 * одном адресе. Название вкладки идёт за заголовком само; о фокусе панель просит через
 * screenChanged().
 */
export function ScrollManager() {
  const { pathname, hash } = useLocation()
  // t меняется вместе с языком: по нему эффект ниже узнаёт, что название страницы пора перечитать
  const { t } = useTranslation()
  // Страница, про фокус на которой уже решено. Вначале — та, с которой сайт открыли
  const settled = useRef(pathname)
  // Страница, чей заголовок ждёт фокуса, и то, на чём фокус стоял в момент перехода
  const awaiting = useRef<{ pathname: string; from: Element | null } | null>(null)
  const acted = useRef(false)

  useEffect(() => {
    const mark = () => {
      acted.current = true
    }
    // click приходит и от мыши, и от пальца, и от Enter на ссылке или кнопке
    window.addEventListener('click', mark, { capture: true, once: true })
    return () => window.removeEventListener('click', mark, { capture: true })
  }, [])

  useEffect(() => {
    if (hash) {
      document.getElementById(hash.slice(1))?.scrollIntoView?.()
    } else {
      window.scrollTo(0, 0)
    }
  }, [pathname, hash])

  useEffect(() => {
    if (settled.current !== pathname) {
      settled.current = pathname
      awaiting.current = acted.current && !hash ? { pathname, from: document.activeElement } : null
    }

    /**
     * Называет вкладку по заголовку страницы и, если после перехода это ещё не сделано, ставит на
     * него фокус. opening — страница только открывается: пока заголовка нет, во вкладке имя сайта.
     * Позже заголовок может на время пропасть (страница перечитывает данные) — название не трогаем.
     */
    const show = (opening: boolean) => {
      const heading = document.querySelector<HTMLElement>('main h1')
      if (!heading && !opening) return
      // data-title — название для вкладки там, где заголовок на экране для этого не годится
      // (приветствие с именем в кабинете). У главной названия нет: во вкладке имя сайта и девиз
      const name = pathname === '/' ? '' : (heading?.dataset.title ?? heading?.textContent ?? '').replace(/\s+/g, ' ').trim()
      const title = tabTitle(name)
      if (document.title !== title) document.title = title
      if (!heading) return

      const wanted = awaiting.current
      if (wanted?.pathname === pathname) {
        awaiting.current = null
        const active = document.activeElement
        // Пока страница загружалась, человек мог сам уйти фокусом в другое место, а страница —
        // поставить фокус в своё поле. Тогда не мешаем
        const free = !active || active === document.body || (active === wanted.from && !heading.closest('main')?.contains(active))
        if (free) {
          // tabindex="-1": на заголовок можно поставить фокус из кода, но клавишей Tab на него не попасть
          heading.tabIndex = -1
          // Без прокрутки: страница уже показана с начала
          heading.focus({ preventScroll: true })
        }
      }
    }

    show(true)
    // За страницей следим, пока она открыта, а не только до первого заголовка: заголовка может
    // ещё не быть (страница ждёт данные или свой код), он может измениться, когда данные пришли,
    // а экран — смениться без смены адреса
    const observer = new MutationObserver(() => show(false))
    observer.observe(document.body, { childList: true, subtree: true, characterData: true })
    // Экран сменился на том же адресе: как и при переходе, фокус ждёт заголовок нового экрана
    const swapped = () => {
      if (acted.current) awaiting.current = { pathname, from: document.activeElement }
      show(false)
    }
    window.addEventListener(SCREEN_CHANGED, swapped)
    return () => {
      observer.disconnect()
      window.removeEventListener(SCREEN_CHANGED, swapped)
    }
  }, [pathname, hash, t])

  return null
}

/** Шапка и подвал открытых страниц: главная, правила, вход, регистрация. */
export default function PublicLayout() {
  const { t } = useTranslation()
  const { pathname } = useLocation()
  const home = pathname === '/'
  const auth = ['/login', '/register', '/reset', '/invite'].includes(pathname) || pathname.startsWith('/claim/')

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
              <Link to="/rules">{t('layout.rules')}</Link>
            </li>
            <li>
              <Link to="/privacy">{t('layout.privacy')}</Link>
            </li>
            <li>
              <Link to="/help">{t('layout.help')}</Link>
            </li>
          </ul>
        </nav>
        <nav aria-label={t('layout.footerAccount')}>
          <h2>{t('layout.footerAccount')}</h2>
          <ul>
            <li>
              <Link to="/invite">{t('layout.footerInvite')}</Link>
            </li>
            <li>
              <Link to="/login">{t('home.login')}</Link>
            </li>
            <li>
              <Link to="/register">{t('layout.footerRegister')}</Link>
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
