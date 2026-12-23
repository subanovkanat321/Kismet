import type { CSSProperties } from 'react'
import { Trans, useTranslation } from 'react-i18next'
import { Link, Navigate, useLocation } from 'react-router-dom'
import {
  ArrowRight,
  Check,
  ClipboardList,
  FileHeart,
  Flag,
  Heart,
  HeartHandshake,
  ImageOff,
  KeyRound,
  Lock,
  MessageCircleOff,
  PhoneCall,
  PhoneOff,
  SearchX,
  ShieldCheck,
  Ticket,
  Trash2,
  Users,
} from 'lucide-react'
import { Ornament } from '../brand'
import { CountUp } from '../home/CountUp'
import { HeroScene } from '../home/HeroScene'
import { MatchDemo } from '../home/MatchDemo'
import { trackPointer } from '../home/motion'
import { Rings } from '../home/Rings'
import { SceneBackdrop } from '../scene'
import { useSession } from '../session'
import { Reveal } from '../ui'

// В таблицах лежат сами компоненты значков, а не готовые элементы: элемент в массиве требует key
const stepIcons = [KeyRound, ClipboardList, ShieldCheck, Users, HeartHandshake, PhoneCall]
const trust = ['questions', 'candidates', 'hours', 'chats'] as const
const principles = [
  ['chat', MessageCircleOff],
  ['feed', SearchX],
  ['photo', ImageOff],
  ['phone', PhoneOff],
] as const
const safety = [
  ['consent', FileHeart],
  ['health', Lock],
  ['report', Flag],
  ['erase', Trash2],
] as const

/** Порядковый номер плитки: по нему CSS считает задержку, и плитки появляются по очереди. */
const order = (index: number) => ({ '--i': index }) as CSSProperties

/** Главная страница. Все утверждения здесь — правила сервиса, которые выполняет программа. */
export default function Home() {
  const { t } = useTranslation()
  const { me } = useSession()
  // Сюда приводит удаление аккаунта: человек должен увидеть, что данные действительно стёрты
  const deleted = (useLocation().state as { deleted?: boolean } | null)?.deleted === true
  if (me?.role === 'PARTICIPANT' || me?.role === 'REPRESENTATIVE') return <Navigate to="/cabinet" replace />

  return (
    <>
      <section className="hero">
        <div className="container hero-grid">
          <div className="hero-text">
            {deleted && (
              <p className="flash" role="status">
                <Check />
                {t('settings.deleted')}
              </p>
            )}
            <p className="eyebrow hero-tag">
              <i aria-hidden="true">
                <Heart />
              </i>
              {t('tagline')}
            </p>
            <h1>
              <Trans i18nKey="landing.heroTitle" components={{ em: <em />, nb: <span className="nowrap" /> }} />
            </h1>
            <p className="hero-lead">{t('landing.heroLead')}</p>
            <div className="actions">
              <Link className="button primary large" to="/register">
                {t('home.register')}
                <ArrowRight />
              </Link>
              <Link className="hero-more" to="/#how">
                <i aria-hidden="true">
                  <ArrowRight />
                </i>
                {t('landing.howLink')}
              </Link>
            </div>
            <p className="hero-hint">
              <Ticket />
              {t('landing.inviteOnly')}
            </p>
          </div>
          <HeroScene />
        </div>
      </section>

      <section className="numbers" aria-label={t('tagline')}>
        <Reveal className="container">
          <dl className="numbers-grid">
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
        </Reveal>
      </section>

      <section className="band" id="how">
        <div className="container">
          <Reveal className="band-head wide">
            <p className="eyebrow">{t('landing.howEyebrow')}</p>
            <h2>{t('landing.howTitle')}</h2>
            <p>{t('landing.howLead')}</p>
          </Reveal>
          <Reveal className="stagger">
            <ol className="features three numbered" onPointerMove={trackPointer}>
              {stepIcons.map((Icon, index) => (
                // Пятый шаг — взаимный интерес — выделен: это главный момент пути
                <li key={index} className={index === 4 ? 'accent' : ''} style={order(index)} data-glow>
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
            <div className="features four" onPointerMove={trackPointer}>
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
        </div>
      </section>

      <section className="band">
        <div className="container split">
          <Reveal className="band-head">
            <p className="eyebrow">{t('landing.cardEyebrow')}</p>
            <h2>{t('landing.cardTitle')}</h2>
            <p>{t('landing.cardLead')}</p>
            <ul className="ticks">
              {[1, 2, 3].map((n) => (
                <li key={n}>
                  <Check />
                  {t(`landing.cardPoints.${n}`)}
                </li>
              ))}
            </ul>
          </Reveal>
          <Reveal className="rise">
            <MatchDemo />
          </Reveal>
        </div>
      </section>

      <section className="band soft">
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

      <section className="band" id="safety">
        <div className="container">
          <Reveal className="band-head wide">
            <p className="eyebrow">{t('landing.safetyEyebrow')}</p>
            <h2>{t('landing.safetyTitle')}</h2>
            <p>{t('landing.safetyLead')}</p>
          </Reveal>
          <Reveal className="stagger">
            <div className="features four" onPointerMove={trackPointer}>
              {safety.map(([key, Icon], index) => (
                <article key={key} style={order(index)} data-glow>
                  <span className="icon-badge">
                    <Icon />
                  </span>
                  <h3>{t(`landing.safety.${key}.title`)}</h3>
                  <p>{t(`landing.safety.${key}.text`)}</p>
                </article>
              ))}
            </div>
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
            {[1, 2, 3, 4, 5, 6].map((n) => (
              <details key={n}>
                <summary>{t(`landing.faq.${n}.q`)}</summary>
                <p>{t(`landing.faq.${n}.a`)}</p>
              </details>
            ))}
          </Reveal>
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
                <Link className="button light large" to="/register">
                  {t('home.register')}
                  <ArrowRight />
                </Link>
                <Link className="button glass large" to="/login">
                  {t('home.login')}
                </Link>
              </div>
            </div>
            <Rings />
          </Reveal>
        </div>
      </section>
    </>
  )
}
