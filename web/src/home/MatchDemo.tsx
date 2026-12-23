import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Check, Eye, Lock, PhoneCall, Stamp, UserRound } from 'lucide-react'
import { AvatarMark } from '../brand'
import { Ring } from '../ui'

const groups = [
  ['match.similar', 'landing.sampleSimilar'],
  ['match.different', 'landing.sampleDifferent'],
  ['match.talkAbout', 'landing.sampleTalk'],
] as const

// Номер анкеты смотрящего, повторённый по всему «фото», — так помечены настоящие фото на сайте
const WATERMARK = Array(40).fill('№ 412').join(' · ')

const opened = [
  [Eye, 'nameNote'],
  [Stamp, 'watermark'],
  [Lock, 'phone'],
  [PhoneCall, 'call'],
] as const

/**
 * Пример карточки совпадения, которую можно перевернуть: с одной стороны — что человек видит
 * о кандидате сразу (номер, процент, темы), с другой — что открывается после взаимного интереса
 * (имя и фото с номером смотрящего; телефон всё ещё закрыт). Данные придуманы и подписаны как пример.
 *
 * Переворот — поворот карточки в объёме (CSS, см. landing.css). Сторона, которая сейчас сзади,
 * выключена целиком (inert): на неё не попадает ни клавиатура, ни программа чтения с экрана.
 */
export function MatchDemo() {
  const { t } = useTranslation()
  const [after, setAfter] = useState(false)

  return (
    <div className="demo">
      <div className="demo-top">
        <div className="segmented" role="group" aria-label={t('landing.flip.label')}>
          <button type="button" aria-pressed={!after} onClick={() => setAfter(false)}>
            {t('landing.flip.before')}
          </button>
          <button type="button" aria-pressed={after} onClick={() => setAfter(true)}>
            {t('landing.flip.after')}
          </button>
        </div>
        <span className="badge warn">{t('landing.sampleTag')}</span>
      </div>

      <div className={`flip ${after ? 'turned' : ''}`}>
        <div className="flip-turn">
          <article className="card flip-face" inert={after}>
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

          <article className="card flip-face back" inert={!after}>
            <div className="opened-head">
              {/* Вместо фото — рисунок: настоящих людей на сайте нет. Поверх — номер анкеты смотрящего */}
              <div className="opened-photo" aria-hidden="true">
                <UserRound />
                <span>{WATERMARK}</span>
              </div>
              <div>
                <span className="badge ok">
                  <Check />
                  {t('landing.scene.mutual')}
                </span>
                <h3>{t('landing.flip.name')}</h3>
                <p className="note">{t('landing.sampleFacts')}</p>
              </div>
            </div>
            <ul className="opened-list">
              {opened.map(([Icon, key]) => (
                <li key={key}>
                  <span>
                    <Icon />
                  </span>
                  {t(`landing.flip.${key}`)}
                </li>
              ))}
            </ul>
          </article>
        </div>
      </div>
    </div>
  )
}
