import type { ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'
import { Ornament } from '../brand'

/** Разделы и число вопросов в каждом; к некоторым ответам есть ссылка «что сделать». */
const groups = [
  ['login', 4],
  ['profile', 4],
  ['people', 3],
  ['data', 2],
] as const

/**
 * «Помощь»: короткие ответы на вопросы, с которыми человек иначе остался бы один, — нет кода,
 * не пришло письмо, не видно кандидатов. Ответы говорят только то, что сайт на самом деле делает.
 */
export default function Help() {
  const { t } = useTranslation()

  // Ссылка «что сделать» под ответом: оставить заявку, сменить пароль
  const action: Record<string, ReactNode> = {
    'login.1': <Link to="/invite">{t('help.askCode')}</Link>,
    'login.3': <Link to="/reset">{t('help.reset')}</Link>,
  }

  return (
    <div className="band">
      <article className="container narrow prose">
        <header className="band-head">
          <h1>{t('help.title')}</h1>
          <Ornament />
          <p>{t('help.lead')}</p>
        </header>

        {groups.map(([group, count]) => (
          <section key={group} aria-labelledby={`help-${group}`}>
            <h2 id={`help-${group}`}>{t(`help.${group}.title`)}</h2>
            <div className="faq">
              {Array.from({ length: count }, (_, index) => index + 1).map((n) => (
                <details key={n}>
                  <summary>{t(`help.${group}.${n}.q`)}</summary>
                  <p>{t(`help.${group}.${n}.a`)}</p>
                  {action[`${group}.${n}`] && <p>{action[`${group}.${n}`]}</p>}
                </details>
              ))}
            </div>
          </section>
        ))}

        <p>
          {t('help.more')} <Link to="/privacy">{t('layout.privacy')}</Link>
        </p>
      </article>
    </div>
  )
}
