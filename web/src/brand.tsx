// Знаки сайта: логотип, орнамент, заглушка фото. Нарисованы кодом (SVG), поэтому чёткие на любом
// экране и перекрашиваются вместе с оформлением (см. tokens.css).
import { UserRound } from 'lucide-react'

/**
 * Логотип — два сцепленных кольца: знак пары и брака. Первое кольцо цвета темы, второе —
 * цвета украшений. Короткая дуга первого кольца нарисована поверх второго, поэтому кольца
 * выглядят продетыми друг в друга, а не просто наложенными. size — высота знака.
 */
export function LogoMark({ size = 24 }: { size?: number }) {
  return (
    <svg
      className="logo-mark"
      width={Math.round((size * 28) / 22)}
      height={size}
      viewBox="2 5 28 22"
      fill="none"
      strokeWidth="2.6"
      strokeLinecap="round"
      aria-hidden="true"
    >
      <g className="ring-a">
        <circle cx="12.5" cy="16" r="8.2" />
      </g>
      <g className="ring-b">
        <circle cx="19.5" cy="16" r="8.2" />
      </g>
      <g className="ring-a">
        <path d="M18.3 21.8A8.2 8.2 0 0 1 13.2 24.17" />
      </g>
    </svg>
  )
}

/**
 * Разделитель. В зелёном оформлении — узор «кочкор мүйүз» (бараний рог), главный узор киргизских
 * ковров; в розовом — два кольца на тонкой линии. Какой из двух показать, решает CSS.
 */
export function Ornament({ className = '' }: { className?: string }) {
  const horn =
    'M112 20h13c7 0 11-4 11-8.5 0-3.6-2.7-6-5.8-6-2.9 0-5 2.1-5 4.7 0 2.1 1.6 3.6 3.5 3.6' +
    'M125 20c7 0 11 4 11 8.5 0 3.6-2.7 6-5.8 6-2.9 0-5-2.1-5-4.7 0-2.1 1.6-3.6 3.5-3.6M142 20h52'
  return (
    <svg className={`ornament ${className}`} viewBox="0 0 200 40" aria-hidden="true">
      <g className="orn-horn">
        <path d="M100 11l9 9-9 9-9-9z" fill="currentColor" />
        <g fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
          <path d={horn} />
          <path d={horn} transform="matrix(-1 0 0 1 200 0)" />
        </g>
      </g>
      <g className="orn-rings" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round">
        <path d="M8 20h72M120 20h72" />
        <circle cx="94.5" cy="20" r="8" />
        <circle cx="105.5" cy="20" r="8" />
      </g>
    </svg>
  )
}

/** Вместо фото у кандидата: фото откроется только при взаимном интересе. */
export function AvatarMark({ size = 64 }: { size?: number }) {
  return (
    <span className="avatar" style={{ width: size, height: size }} aria-hidden="true">
      <UserRound size={Math.round(size * 0.5)} strokeWidth={1.9} />
    </span>
  )
}
