// Картина сайта: небо, светило и три гряды гор. Нарисована кодом — без фотографий и чужих
// картинок. Цвета берутся из оформления: в зелёном это горы на рассвете, в розовом — на закате.

/** Три гряды гор со снежными вершинами. Каждая гряда — свой слой, чтобы их можно было двигать порознь. */
export function Mountains({ className = '' }: { className?: string }) {
  return (
    <svg className={`mountains ${className}`} viewBox="0 0 580 270" preserveAspectRatio="xMidYMax slice" aria-hidden="true">
      <g className="far">
        <path d="M0 270V150l58-52 44 34 78-96 62 78 46-40 70 70 64-82 70 74 88-56v190z" />
        <path
          className="snow"
          d="M180 36l20 25-11-4-9 12-8-11-12 4zM288 74l15 15-8-2-7 8-6-7-9 2zM422 62l18 20-10-3-8 10-7-9-11 3z"
        />
      </g>
      <path className="mid" d="M0 270v-70l96-58 70 44 86-66 84 70 78-48 90 62 76-40v106z" />
      <path className="near" d="M0 270v-34l120-44 110 36 120-50 110 44 120-30v78z" />
    </svg>
  )
}

/** Фон тёмного блока: небо, светило с ореолом и горы внизу. Текст кладётся поверх. */
export function SceneBackdrop() {
  return (
    <div className="backdrop" aria-hidden="true">
      <span className="backdrop-orb" />
      <Mountains />
    </div>
  )
}
