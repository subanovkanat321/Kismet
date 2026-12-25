import type { CSSProperties } from 'react'
import { Trans, useTranslation } from 'react-i18next'
import { Link, Navigate, useLocation } from 'react-router-dom'
import {
  ArrowRight,
  Check,
  ClipboardList,
  Heart,
  HeartHandshake,
  ImageOff,
  MessageCircleOff,
  PhoneOff,
  SearchX,
  ShieldCheck,
  Ticket,
  Users,
} from 'lucide-react'
import { Ornament } from '../brand'
import { CountUp } from '../fx/CountUp'
import { trackPointer, useMedia } from '../fx/motion'
import { Rings } from '../fx/Rings'
import { MatchDemo } from '../home/MatchDemo'
import { SceneBackdrop } from '../scene'
import { useSession } from '../session'
import { Reveal, ThemeSwitch } from '../ui'

// В таблицах лежат сами компоненты значков, а не готовые элементы: элемент в массиве требует key
const stepIcons = [Ticket, ClipboardList, Users, HeartHandshake]
const trust = ['questions', 'candidates', 'chats'] as const
const principles = [
  ['chat', MessageCircleOff],
  ['feed', SearchX],
  ['photo', ImageOff],
  ['phone', PhoneOff],
] as const

/** Порядковый номер плитки: по нему CSS считает задержку, и плитки появляются по очереди. */
const order = (index: number) => ({ '--i': index }) as CSSProperties

/**
 * Главная страница. Все утверждения здесь — правила сервиса, которые выполняет программа.
 *
 * Страница короткая: первый экран с кольцами, четыре шага, пример карточки, принципы, блок для
 * родных, четыре вопроса и призыв. Подробности — в разделах «Ваши данные» и «Помощь».
 */
export default function Home() {
  const { t } = useTranslation()
  const { me } = useSession()
  // Сюда приводит удаление аккаунта: человек должен увидеть, что данные действительно стёрты
  const deleted = (useLocation().state as { deleted?: boolean } | null)?.deleted === true
  // Вторые кольца — в призыве внизу — создаём только на широком экране: на телефоне они уже были
  // наверху, а второй холст WebGL там лишь занимал бы память и удлинял страницу
  const wide = useMedia('(min-width: 56rem)')
  // Первый экран в две колонки: текст слева, кольца справа. На телефоне кольца стоят над текстом
  const twoColumns = useMedia('(min-width: 62rem)')
  if (me?.role === 'PARTICIPANT' || me?.role === 'REPRESENTATIVE') return <Navigate to="/cabinet" replace />

  // Сцена: два кольца прилетают и сцепляются. Рядом — выбор оформления: кольца сразу
  // перекрашиваются, и человек видит, что сайт можно сделать «своим»
  const stage = (
    <div className="hero-stage" key="stage">
      <span className="hero-aura" aria-hidden="true" />
      <Rings stage />
      <div className="hero-theme">
        <span aria-hidden="true">{t('theme.title')}</span>
        <ThemeSwitch compact />
      </div>
    </div>
  )

  return (
    <>
      <section className="hero">
        <div className="container hero-grid">
          {deleted && (
            <p className="flash" role="status">
              <Check />
              {t('settings.deleted')}
            </p>
          )}
          {/* Порядок на странице — тот же, что на экране: на телефоне сцена идёт до текста. Раньше её
              поднимал наверх CSS, и клавиша Tab доходила до выбора оформления уже после кнопок под
              заголовком — прыжок вверх по экрану. Ключи нужны, чтобы при повороте телефона React
              переставил блоки, а не создал кольца заново */}
          {!twoColumns && stage}
          <div className="hero-text" key="text">
            <p className="eyebrow hero-tag">
              <i aria-hidden="true">
                <Heart />
              </i>
              {t('tagline')}
            </p>
            <h1>
              <Trans i18nKey="landing.heroTitle" components={{ em: <em /> }} />
            </h1>
            <p className="hero-lead">{t('landing.heroLead')}</p>
            <div className="actions">
              <Link className="button primary large" to="/invite">
                {t('landing.ask')}
                <ArrowRight />
              </Link>
              <Link className="button large" to="/register">
                {t('landing.haveCode')}
              </Link>
            </div>
            <p className="hero-hint">
              <Ticket />
              {t('landing.inviteOnly')}
            </p>
          </div>

          {twoColumns && stage}

          <dl className="hero-facts">
            {trust.map((key) => {
              const value = Number(t(`landing.trust.${key}.value`))
              return (
                <div key={key}>
                  <dt>
                    {/* «0 чатов» отсчитывается вниз: до нуля тоже можно дойти красиво */}
                    <CountUp value={value} from={value === 0 ? 9 : 0} />
                    <small>{t(`landing.trust.${key}.unit`)}</small>
                  </dt>
                  <dd>{t(`landing.trust.${key}.text`)}</dd>
                </div>
              )
            })}
          </dl>
        </div>
      </section>

      <section className="band" id="how">
        <div className="container">
          <Reveal className="band-head wide">
            <p className="eyebrow">{t('landing.howEyebrow')}</p>
            <h2>{t('landing.howTitle')}</h2>
            <p>{t('landing.howLead')}</p>
          </Reveal>
          <Reveal className="stagger">
            <ol className="features four numbered compact" onPointerMove={trackPointer}>
              {stepIcons.map((Icon, index) => (
                // Последний шаг — взаимный интерес и телефон — выделен: это главный момент пути
                <li key={index} className={index === stepIcons.length - 1 ? 'accent' : ''} style={order(index)} data-glow>
                  <span className="feature-no" aria-hidden="true">
                    0{index + 1}
                  </span>
                  <span className="icon-badge">
                    <Icon />
                  </span>
                  <h3>{t(`landing.steps.${index + 1}.title`)}</h3>
                  <p>{t(`landing.steps.${index + 1}.text`)}</p>
                </li>
              ))}
            </ol>
          </Reveal>

          <div className="split demo-row">
            <Reveal className="band-head">
              <h3 className="demo-title">{t('landing.demoTitle')}</h3>
              <p>{t('landing.demoNote')}</p>
            </Reveal>
            <Reveal className="rise">
              <MatchDemo />
            </Reveal>
          </div>
        </div>
      </section>

      <section className="band soft" id="principles">
        <div className="container">
          <Reveal className="band-head wide">
            <p className="eyebrow">{t('landing.principlesEyebrow')}</p>
            <h2>{t('landing.principlesTitle')}</h2>
            <p>{t('landing.principlesLead')}</p>
          </Reveal>
          <Reveal className="stagger">
            <div className="features four compact" onPointerMove={trackPointer}>
              {principles.map(([key, Icon], index) => (
                <article key={key} style={order(index)} data-glow>
                  <span className="icon-badge">
                    <Icon />
                  </span>
                  <h3>{t(`landing.principles.${key}.title`)}</h3>
                  <p>{t(`landing.principles.${key}.text`)}</p>
                </article>
              ))}
            </div>
          </Reveal>
          {/* Всё о данных — на отдельной странице: здесь только дорога к ней */}
          <Reveal>
            <Link className="data-link" to="/privacy">
              <span className="icon-badge">
                <ShieldCheck />
              </span>
              <strong>{t('landing.dataTitle')}</strong>
              <small>{t('landing.dataText')}</small>
              <em>
                <span>{t('landing.dataLink')}</span>
                <ArrowRight />
              </em>
            </Link>
          </Reveal>
        </div>
      </section>

      <section className="band">
        <div className="container">
          <Reveal className="kin on-dark">
            <div className="kin-text">
              <p className="eyebrow">{t('landing.kinEyebrow')}</p>
              <h2>{t('landing.kinTitle')}</h2>
              <p>{t('landing.kinLead')}</p>
            </div>
            <ul className="kin-points">
              {[1, 2, 3].map((n) => (
                <li key={n} style={order(n - 1)}>
                  <span>
                    <Check />
                  </span>
                  {t(`landing.kinPoints.${n}`)}
                </li>
              ))}
            </ul>
          </Reveal>
        </div>
      </section>

      <section className="band soft" id="faq">
        <div className="container narrow">
          <Reveal className="band-head center">
            <p className="eyebrow">{t('landing.faqEyebrow')}</p>
            <h2>{t('landing.faqTitle')}</h2>
            <Ornament />
          </Reveal>
          <Reveal className="faq">
            {[1, 2, 3, 4].map((n) => (
              <details key={n}>
                <summary>{t(`landing.faq.${n}.q`)}</summary>
                <p>{t(`landing.faq.${n}.a`)}</p>
              </details>
            ))}
          </Reveal>
          <p className="faq-more">
            <Link className="button" to="/help">
              {t('landing.faqMore')}
              <ArrowRight />
            </Link>
          </p>
        </div>
      </section>

      <section className="band cta-band">
        <div className="container">
          <Reveal className="cta on-dark rise">
            <SceneBackdrop wide />
            <div className="cta-text">
              <h2>{t('landing.ctaTitle')}</h2>
              <p>{t('landing.ctaLead')}</p>
              <div className="actions">
                <Link className="button light large" to="/invite">
                  {t('landing.ask')}
                  <ArrowRight />
                </Link>
                <Link className="button glass large" to="/login">
                  {t('home.login')}
                </Link>
              </div>
            </div>
            {wide && <Rings />}
          </Reveal>
        </div>
      </section>
    </>
  )
}
