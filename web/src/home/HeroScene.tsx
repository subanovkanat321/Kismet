import { useTranslation } from 'react-i18next'
import { Bell, Check, EyeOff, Heart, HeartHandshake, House, PhoneCall, Settings, ShieldCheck, Users, X } from 'lucide-react'
import { AvatarMark } from '../brand'
import { useTilt } from '../fx/motion'
import { Rings } from '../fx/Rings'
import { Mountains } from '../scene'
import { useTheme } from '../theme'
import { Ring } from '../ui'

/**
 * Картина справа от заголовка. У каждого оформления своя: в зелёном — панель с горами, в розовом —
 * телефон с экраном кабинета. Обе объёмные: слои лежат на разной глубине и сдвигаются, когда
 * сцена поворачивается за указателем мыши (см. useTilt и styles/scene.css).
 *
 * Это иллюстрация: всё, что на ней написано, есть в тексте страницы ниже. Поэтому от программ
 * чтения с экрана она скрыта (aria-hidden), а «кнопки» внутри — обычные надписи, не кнопки.
 */
export function HeroScene() {
  return useTheme() === 'rose' ? <PhoneScene /> : <PeaksScene />
}

/**
 * Верх карточки кандидата: значок вместо фото, номер анкеты, пара фактов и процент совпадения.
 * compact — для экрана телефона на картине: там всё мельче.
 */
function CardHead({ id, facts, percent, compact = false }: { id: number; facts: string; percent: number; compact?: boolean }) {
  const { t } = useTranslation()
  return (
    <div className="scene-head">
      <AvatarMark size={compact ? 40 : 46} />
      <div>
        <b>{t('match.number', { id })}</b>
        <small>{facts}</small>
      </div>
      <Ring percent={percent} size={compact ? 48 : 54} label={t('match.percent', { percent })} />
    </div>
  )
}

function Checks({ count }: { count: number }) {
  const { t } = useTranslation()
  return (
    <ul className="scene-checks">
      {Array.from({ length: count }, (_, index) => (
        <li key={index}>
          <Check />
          {t(`landing.sampleSimilar.${index + 1}`)}
        </li>
      ))}
    </ul>
  )
}

/** Зелёное оформление: панель с небом, светилом и горами, поверх — карточка и две подписи. */
function PeaksScene() {
  const { t } = useTranslation()
  const scene = useTilt<HTMLDivElement>()
  return (
    <div ref={scene} className="scene peaks" aria-hidden="true">
      <div className="scene-tilt">
        <div className="scene-panel">
          <span className="scene-band" />
          <span className="scene-sun" />
          <Mountains />
        </div>
        <p className="scene-chip top">
          <EyeOff />
          {t('landing.scene.hidden')}
        </p>
        <div className="scene-card">
          <CardHead id={128} facts={t('landing.scene.facts')} percent={87} />
          <strong className="scene-label">{t('match.similar')}</strong>
          <Checks count={3} />
          <div className="scene-actions">
            <span className="yes">
              <Heart />
              {t('match.interest')}
            </span>
            <span className="no">
              <i>{t('match.decline')}</i>
              <X />
            </span>
          </div>
        </div>
        <p className="scene-chip bottom">
          <PhoneCall />
          {t('landing.scene.manager')}
        </p>
        <Rings />
      </div>
    </div>
  )
}

const tabs = [
  [House, 'layout.cabinet'],
  [Users, 'nav.candidates'],
  [HeartHandshake, 'nav.pairs'],
  [Bell, 'nav.inbox'],
  [Settings, 'layout.settings'],
] as const

const events = [
  [ShieldCheck, 'checked', 'ok'],
  [HeartHandshake, 'mutual', 'hot'],
  [PhoneCall, 'call', 'hot'],
] as const

/** Розовое оформление: телефон с экраном «Кандидаты» и три события пути, парящие перед ним. */
function PhoneScene() {
  const { t } = useTranslation()
  const scene = useTilt<HTMLDivElement>()
  return (
    <div ref={scene} className="scene phone-stage" aria-hidden="true">
      <span className="scene-glow" />
      <span className="scene-dots" />
      <div className="scene-tilt">
        <span className="scene-rail" />
        <div className="phone">
          <div className="phone-screen">
            <div className="phone-status">
              <b>9:41</b>
              <i />
              <span />
            </div>
            <div className="phone-title">
              <b>{t('nav.candidates')}</b>
              <span>{t('landing.scene.upTo')}</span>
            </div>
            <div className="phone-feed">
              <div className="scene-card">
                <CardHead id={128} facts={t('landing.scene.facts')} percent={87} compact />
                <strong className="scene-label">{t('match.similar')}</strong>
                <Checks count={2} />
                <strong className="scene-label">{t('landing.scene.talk')}</strong>
                <ul className="scene-tags">
                  <li>{t('landing.sampleTalk.1')}</li>
                  <li>{t('landing.sampleTalk.2')}</li>
                </ul>
                <div className="scene-actions">
                  <span className="yes">
                    <Heart />
                    {t('match.interest')}
                  </span>
                  <span className="no round">
                    <X />
                  </span>
                </div>
              </div>
              <div className="scene-card">
                <CardHead id={204} facts={t('landing.scene.facts2')} percent={81} compact />
              </div>
            </div>
            <div className="phone-tabs">
              {tabs.map(([Icon, key], index) => (
                <span key={key} className={index === 1 ? 'on' : ''}>
                  <Icon />
                  <i>{t(key)}</i>
                </span>
              ))}
            </div>
          </div>
        </div>
        {events.map(([Icon, key, tone], index) => (
          <div key={key} className={`scene-float f${index + 1} ${tone}`}>
            <span>
              <Icon />
            </span>
            <div>
              <b>{t(`landing.scene.${key}`)}</b>
              <small>{t(`landing.scene.${key}Note`)}</small>
            </div>
          </div>
        ))}
        <Rings />
      </div>
    </div>
  )
}
