// Знаки сайта: логотип и орнамент. Нарисованы кодом (SVG), поэтому чёткие на любом экране.

/**
 * Логотип — тюндюк: круг в вершине юрты, через который в дом идёт свет. У киргизов это знак
 * дома и семьи. Цвет берётся у родителя (currentColor).
 */
export function LogoMark({ size = 30 }: { size?: number }) {
  return (
    <svg className="logo-mark" width={size} height={size} viewBox="0 0 48 48" aria-hidden="true">
      <circle cx="24" cy="24" r="21" fill="none" stroke="currentColor" strokeWidth="2.8" />
      <g fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round">
        <path d="M24 3.5v41M15.5 5.2Q9.5 24 15.5 42.8M32.5 5.2Q38.5 24 32.5 42.8" />
        <path d="M3.5 24h41M5.2 15.5Q24 9.5 42.8 15.5M5.2 32.5Q24 38.5 42.8 32.5" />
      </g>
    </svg>
  )
}

/** Разделитель с узором «кочкор мүйүз» (бараний рог) — главным узором киргизских ковров. */
export function Ornament({ className = '' }: { className?: string }) {
  const horn =
    'M112 20h13c7 0 11-4 11-8.5 0-3.6-2.7-6-5.8-6-2.9 0-5 2.1-5 4.7 0 2.1 1.6 3.6 3.5 3.6' +
    'M125 20c7 0 11 4 11 8.5 0 3.6-2.7 6-5.8 6-2.9 0-5-2.1-5-4.7 0-2.1 1.6-3.6 3.5-3.6M142 20h52'
  return (
    <svg className={`ornament ${className}`} viewBox="0 0 200 40" aria-hidden="true">
      <path d="M100 11l9 9-9 9-9-9z" fill="currentColor" />
      <g fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
        <path d={horn} />
        <path d={horn} transform="matrix(-1 0 0 1 200 0)" />
      </g>
    </svg>
  )
}

/** Вместо фото у кандидата: фото откроется только при взаимном интересе. */
export function AvatarMark({ size = 64 }: { size?: number }) {
  return (
    <span className="avatar" style={{ width: size, height: size }} aria-hidden="true">
      <LogoMark size={Math.round(size * 0.56)} />
    </span>
  )
}
