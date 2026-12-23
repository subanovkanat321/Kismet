import { Trans, useTranslation } from 'react-i18next'
import { Link, Navigate, useLocation } from 'react-router-dom'
import {
  ArrowRight,
  Check,
  ClipboardList,
  FileHeart,
  Flag,
  HeartHandshake,
  ImageOff,
  KeyRound,
  Lock,
  MessageCircleOff,
  PhoneCall,
  PhoneOff,
  SearchX,
  ShieldCheck,
  Trash2,
  Users,
} from 'lucide-react'
import heroArt from '../assets/hero.svg'
import { AvatarMark, Ornament } from '../brand'
import { useSession } from '../session'
import { Reveal, Ring } from '../ui'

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

/** Главная страница. Все утверждения здесь — правила сервиса, которые выполняет программа. */
export default function Home() {
  const { t } = useTranslation()
  const { me } = useSession()
  // Сюда приводит удаление аккаунта: человек должен увидеть, что данные действительно стёрты
  const deleted = (useLocation().state as { deleted?: boolean } | null)?.deleted === true
  if (me?.role === 'PARTICIPANT' || me?.role === 'REPRESENTATIVE') return <Navigate to="/cabinet" replace />

  return (
    <>
      <section className="hero on-dark">
        <img className="hero-art" src={heroArt} alt="" />
        <div className="container hero-body">
          {deleted && (
            <p className="flash" role="status">
              <Check />
              {t('settings.deleted')}
            </p>
          )}
          <p className="eyebrow light">{t('tagline')}</p>
          <h1>
            <Trans i18nKey="landing.heroTitle" components={{ em: <em /> }} />
          </h1>
          <p className="hero-lead">{t('landing.heroLead')}</p>
          <div className="actions">
            <Link className="button light large" to="/register">
              {t('home.register')}
              <ArrowRight />
            </Link>
            <Link className="button glass large" to="/#how">
              {t('landing.howLink')}
            </Link>
          </div>
          <p className="hero-hint">
            <KeyRound />
            {t('landing.inviteOnly')}
          </p>
        </div>
      </section>

      <section className="trust" aria-label={t('tagline')}>
        <div className="container">
          <dl>
            {trust.map((key) => (
              <div key={key}>
                <dt>
                  {t(`landing.trust.${key}.value`)}
                  <small>{t(`landing.trust.${key}.unit`)}</small>
                </dt>
                <dd>{t(`landing.trust.${key}.text`)}</dd>
              </div>
            ))}
          </dl>
        </div>
      </section>

      <section className="band" id="how">
        <div className="container">
          <Reveal className="band-head center">
            <p className="eyebrow">{t('landing.howEyebrow')}</p>
            <h2 className="center">{t('landing.howTitle')}</h2>
            <Ornament />
            <p className="center">{t('landing.howLead')}</p>
          </Reveal>
          <ol className="how">
            {stepIcons.map((Icon, index) => (
              <li key={index}>
                <span className="icon-badge">
                  <Icon />
                </span>
                <h3>{t(`landing.steps.${index + 1}.title`)}</h3>
                <p>{t(`landing.steps.${index + 1}.text`)}</p>
              </li>
            ))}
          </ol>
        </div>
      </section>

      <section className="band dark on-dark" id="principles">
        <div className="container">
          <Reveal className="band-head">
            <p className="eyebrow">{t('landing.principlesEyebrow')}</p>
            <h2>{t('landing.principlesTitle')}</h2>
            <p>{t('landing.principlesLead')}</p>
          </Reveal>
          <div className="principles">
            {principles.map(([key, Icon]) => (
              <article key={key}>
                <span className="icon-badge">
                  <Icon />
                </span>
                <h3>{t(`landing.principles.${key}.title`)}</h3>
                <p>{t(`landing.principles.${key}.text`)}</p>
              </article>
            ))}
          </div>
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
          <Reveal>
            <SampleCard />
          </Reveal>
        </div>
      </section>

      <section className="band soft">
        <div className="container">
          <Reveal className="kin on-dark">
            <p className="eyebrow">{t('landing.kinEyebrow')}</p>
            <h2>{t('landing.kinTitle')}</h2>
            <p>{t('landing.kinLead')}</p>
            <ul className="ticks">
              {[1, 2, 3].map((n) => (
                <li key={n}>
                  <Check />
                  {t(`landing.kinPoints.${n}`)}
                </li>
              ))}
            </ul>
          </Reveal>
        </div>
      </section>

      <section className="band" id="safety">
        <div className="container">
          <Reveal className="band-head">
            <p className="eyebrow">{t('landing.safetyEyebrow')}</p>
            <h2>{t('landing.safetyTitle')}</h2>
            <p>{t('landing.safetyLead')}</p>
          </Reveal>
          <div className="cards four">
            {safety.map(([key, Icon]) => (
              <article key={key}>
                <span className="icon-badge deep">
                  <Icon />
                </span>
                <h3>{t(`landing.safety.${key}.title`)}</h3>
                <p>{t(`landing.safety.${key}.text`)}</p>
              </article>
            ))}
          </div>
        </div>
      </section>

      <section className="band soft" id="faq">
        <div className="container narrow">
          <Reveal className="band-head center">
            <p className="eyebrow">{t('landing.faqEyebrow')}</p>
            <h2 className="center">{t('landing.faqTitle')}</h2>
            <Ornament />
          </Reveal>
          <div className="faq">
            {[1, 2, 3, 4, 5, 6].map((n) => (
              <details key={n}>
                <summary>{t(`landing.faq.${n}.q`)}</summary>
                <p>{t(`landing.faq.${n}.a`)}</p>
              </details>
            ))}
          </div>
        </div>
      </section>

      <section className="cta on-dark">
        <img src={heroArt} alt="" loading="lazy" />
        <div className="container">
          <Ornament />
          <h2>{t('landing.ctaTitle')}</h2>
          <p>{t('landing.ctaLead')}</p>
          <div className="actions">
            <Link className="button light large" to="/register">
              {t('home.register')}
            </Link>
            <Link className="button glass large" to="/login">
              {t('home.login')}
            </Link>
          </div>
        </div>
      </section>
    </>
  )
}

/** Пример карточки совпадения. Данные придуманы и подписаны как пример. */
function SampleCard() {
  const { t } = useTranslation()
  const groups = [
    ['match.similar', 'landing.sampleSimilar'],
    ['match.different', 'landing.sampleDifferent'],
    ['match.talkAbout', 'landing.sampleTalk'],
  ] as const
  return (
    <div className="sample">
      <span className="badge warn sample-tag">{t('landing.sampleTag')}</span>
      <article className="card">
        <div className="candidate-head">
          <AvatarMark />
          <div>
            <h3>{t('match.number', { id: 128 })}</h3>
            <p className="note">{t('landing.sampleFacts')}</p>
          </div>
          <Ring percent={87} label={t('match.percent', { percent: 87 })} />
        </div>
        <div className="match">
          {groups.map(([title, items]) => (
            <div key={title}>
              <h4>{t(title)}</h4>
              <ul>
                {[1, 2, 3].map((n) => (
                  <li key={n}>{t(`${items}.${n}`)}</li>
                ))}
              </ul>
            </div>
          ))}
        </div>
      </article>
    </div>
  )
}
