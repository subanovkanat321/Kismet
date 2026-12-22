import type { CSSProperties, ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'
import { CircleCheck, type LucideIcon } from 'lucide-react'
import { countText } from '../text'

// Числа панели: плитка с одним числом, шкалы «сколько из скольких» и полосы по шагам.
// Правила оформления: число — обычным шрифтом, а не заголовочным; цвет полос один
// (#0e8f7e проверен на различимость и контраст с белой карточкой); каждое значение
// написано текстом рядом с полосой, поэтому его читает и программа чтения с экрана.

/** Число на выбранном языке: 1284 → «1 284», 12 900 → «12,9 тыс.». */
export function useCount() {
  const { i18n } = useTranslation()
  return (value: number) => countText(value, i18n.language === 'ky' ? 'ky' : 'ru')
}

/** Плитка: подпись, число и пометка о состоянии. С адресом (to) плитка — ссылка на раздел. */
export function StatTile(props: { to?: string; label: string; value: number | undefined; icon: LucideIcon; children?: ReactNode }) {
  const count = useCount()
  const Icon = props.icon
  const body = (
    <>
      <span className="stat-label">
        <Icon aria-hidden="true" />
        {props.label}
      </span>
      <strong className="stat-value">{props.value === undefined ? '—' : count(props.value)}</strong>
      {props.children}
    </>
  )
  return props.to ? (
    <Link className="stat" to={props.to}>
      {body}
    </Link>
  ) : (
    <div className="stat">{body}</div>
  )
}

export interface MeterRow {
  name: string
  value: number
  limit: number
  /** Подпись справа: «4 из 30». */
  figure: string
  /** Пометка, когда предел достигнут: «набрано». */
  reached?: string
}

/** Шкалы друг под другом: имя, полоса и число в каждой строке; полосы выровнены. */
export function MeterList({ label, rows }: { label: string; rows: MeterRow[] }) {
  return (
    <ul className="meters" aria-label={label}>
      {rows.map((row) => (
        <li key={row.name}>
          <span className="meter-name">{row.name}</span>
          <span className="meter" aria-hidden="true">
            <span style={{ width: `${Math.min(100, (row.value / Math.max(1, row.limit)) * 100)}%` }} />
          </span>
          <span className="meter-figure">
            {row.figure}
            {row.reached && row.value >= row.limit && (
              <span className="meter-reached">
                <CircleCheck aria-hidden="true" />
                {row.reached}
              </span>
            )}
          </span>
        </li>
      ))}
    </ul>
  )
}

export interface BarRow {
  name: string
  value: number
}

/**
 * Полосы по шагам (воронка): шаги идут по порядку, длина полосы — число, само число стоит
 * у конца полосы. Подсказка при наведении или фокусе с клавиатуры добавляет долю от первого шага.
 */
export function StepBars({ label, rows, tip }: { label: string; rows: BarRow[]; tip: (row: BarRow, index: number) => string }) {
  const count = useCount()
  const max = Math.max(1, ...rows.map((row) => row.value))
  return (
    <ol className="bars" aria-label={label}>
      {rows.map((row, index) => (
        <li key={row.name} tabIndex={0}>
          <span className="bar-name">{row.name}</span>
          <span className="bar-plot">
            <span className="bar" style={{ '--share': row.value / max } as CSSProperties} />
            <b>{count(row.value)}</b>
          </span>
          <span className="bar-tip" role="tooltip">
            {tip(row, index)}
          </span>
        </li>
      ))}
    </ol>
  )
}
