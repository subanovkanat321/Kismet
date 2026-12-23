import type { ReactNode } from 'react'
import { Ornament } from '../brand'
import { SceneBackdrop } from '../scene'

/** Страница входа или регистрации: слева форма, справа (на широком экране) картина с мыслью сервиса. */
export function AuthShell(props: { title: string; lead?: ReactNode; quote: string; children: ReactNode }) {
  return (
    <div className="auth">
      <section className="auth-form">
        <div>
          <header className="stack tight">
            <h1>{props.title}</h1>
            {props.lead && <p className="lead">{props.lead}</p>}
          </header>
          {props.children}
        </div>
      </section>
      <aside className="auth-art on-dark">
        <SceneBackdrop />
        <blockquote>
          <Ornament />
          <p>{props.quote}</p>
        </blockquote>
      </aside>
    </div>
  )
}
