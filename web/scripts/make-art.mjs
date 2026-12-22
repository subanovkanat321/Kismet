// Рисует картинку для главной страницы: рассвет над горами, юрта, ели.
// Картинка не фото, а чертёж (SVG): она весит мало, не требует лицензий и держит цвета сайта.
// Запуск: node scripts/make-art.mjs — файл src/assets/hero.svg создаётся заново, всегда одинаковый.
import { writeFileSync } from 'node:fs'

const W = 1600
// Нижние 60 единиц — ровная земля: на главной её перекрывает блок с числами
const H = 960

// Свой генератор случайных чисел с зерном: при каждом запуске горы получаются теми же.
function random(seed) {
  let state = seed >>> 0
  return () => {
    state = (state + 0x6d2b79f5) >>> 0
    let t = state
    t = Math.imul(t ^ (t >>> 15), t | 1)
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61)
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
}

// Плавный шум: случайные высоты в узлах, между ними — сглаженный переход.
function noise(seed) {
  const next = random(seed)
  const values = Array.from({ length: 512 }, () => next())
  return (x) => {
    const i = Math.floor(x)
    const f = x - i
    const smooth = f * f * (3 - 2 * f)
    const a = values[((i % 512) + 512) % 512]
    const b = values[(((i + 1) % 512) + 512) % 512]
    return a + (b - a) * smooth
  }
}

/** Линия хребта. sharp = 1 — острые альпийские пики, 0 — пологие холмы. */
function ridge({ seed, base, height, scale, sharp, step = 8 }) {
  const layers = [noise(seed), noise(seed + 11), noise(seed + 23), noise(seed + 37)]
  const points = []
  for (let x = -step; x <= W + step; x += step) {
    let value = 0
    let weight = 0
    layers.forEach((layer, octave) => {
      const amplitude = 1 / 2 ** octave
      let n = layer((x / W) * scale * 2 ** octave + octave * 17.3)
      // «Гребневой» шум: складка в середине даёт острый пик
      const peak = 1 - Math.abs(n * 2 - 1)
      n = n * (1 - sharp) + peak * sharp
      value += n * amplitude
      weight += amplitude
    })
    points.push([W - x, base - (value / weight) * height])
  }
  // Сцена зеркальная: высокий массив слева, под текстом; солнце и юрта — справа
  return points.reverse()
}

const line = (points) => points.map(([x, y]) => `${x.toFixed(1)},${y.toFixed(1)}`).join(' L')
const area = (points) => `M${line(points)} L${W + 10},${H + 10} L-10,${H + 10} Z`

/** Снег: полоса под линией хребта там, где хребет выше границы снега. */
function snow(points, snowline, seed) {
  const next = random(seed)
  const caps = []
  let run = []
  const flush = () => {
    if (run.length > 2) {
      const lower = run
        .map(([x, y], index) => {
          const edge = Math.min(index, run.length - 1 - index) / (run.length / 2)
          const depth = (snowline - y) * (0.35 + next() * 0.45) * Math.min(1, edge * 2.2)
          return [x + (next() - 0.5) * 6, y + depth]
        })
        .reverse()
      caps.push(`M${line(run)} L${line(lower)} Z`)
    }
    run = []
  }
  for (const point of points) {
    if (point[1] < snowline) run.push(point)
    else flush()
  }
  flush()
  return caps.join(' ')
}

/** Ель: узкий силуэт из трёх ярусов. */
function spruce(x, y, size) {
  const w = size * 0.34
  return (
    `M${x},${y - size} L${x + w * 0.45},${y - size * 0.62} L${x + w * 0.2},${y - size * 0.62} ` +
    `L${x + w * 0.75},${y - size * 0.3} L${x + w * 0.35},${y - size * 0.3} L${x + w},${y} ` +
    `L${x - w},${y} L${x - w * 0.35},${y - size * 0.3} L${x - w * 0.75},${y - size * 0.3} ` +
    `L${x - w * 0.2},${y - size * 0.62} L${x - w * 0.45},${y - size * 0.62} Z`
  )
}

const heightAt = (points, x) => {
  const index = points.findIndex(([px]) => px >= x)
  return points[Math.max(0, index)][1]
}

const far = ridge({ seed: 7, base: 640, height: 400, scale: 5.2, sharp: 0.92 })
const middle = ridge({ seed: 31, base: 700, height: 300, scale: 4.1, sharp: 0.7 })
const near = ridge({ seed: 53, base: 780, height: 210, scale: 3.1, sharp: 0.35 })
const hills = ridge({ seed: 71, base: 850, height: 150, scale: 2.2, sharp: 0.05 })
const ground = ridge({ seed: 97, base: 905, height: 110, scale: 1.4, sharp: 0 })

const starRandom = random(5)
const stars = Array.from({ length: 70 }, () => {
  const x = starRandom() * W
  const y = starRandom() * 250
  const r = 0.6 + starRandom() * 1.3
  return `<circle cx="${x.toFixed(0)}" cy="${y.toFixed(0)}" r="${r.toFixed(1)}" opacity="${(0.25 + starRandom() * 0.55).toFixed(2)}"/>`
}).join('')

const treeRandom = random(19)
const forest = (points, from, to, count, min, max) =>
  Array.from({ length: count }, () => {
    const x = from + treeRandom() * (to - from)
    return spruce(x, heightAt(points, x) + 6, min + treeRandom() * (max - min))
  }).join(' ')

// Юрта стоит на ближнем холме справа; в двери — тёплый свет.
const yurtX = 1040
const yurtY = heightAt(ground, yurtX) + 14
const yurt = `
  <ellipse cx="${yurtX}" cy="${yurtY + 4}" rx="150" ry="16" fill="#f0a24f" opacity="0.14"/>
  <g transform="translate(${yurtX} ${yurtY}) scale(0.9)">
    <path d="M-118,0 L-118,-62 Q-112,-78 -96,-86 Q-52,-128 -16,-136 L-16,-146 L16,-146 L16,-136 Q52,-128 96,-86 Q112,-78 118,-62 L118,0 Z" fill="#0c1c1b"/>
    <path d="M-118,-62 Q0,-44 118,-62" fill="none" stroke="#e3c78d" stroke-width="2.5" opacity="0.55"/>
    <path d="M-104,-74 Q0,-58 104,-74" fill="none" stroke="#e3c78d" stroke-width="1.5" opacity="0.35"/>
    <path d="M-22,0 L-22,-52 Q0,-60 22,-52 L22,0 Z" fill="url(#door)"/>
    <path d="M0,-146 q-10,-34 6,-58 q14,-22 0,-48" fill="none" stroke="#f6e9da" stroke-width="5" stroke-linecap="round" opacity="0.16"/>
  </g>`

// Солнце с линиями тюндюка — верхнего круга юрты, знака дома.
// Солнце встаёт в седловине дальнего хребта: ищем самое низкое место между двумя вершинами.
const saddle = far.filter(([x]) => x > 700 && x < 1100).reduce((low, point) => (point[1] > low[1] ? point : low))
const sunR = 104
const sunX = saddle[0]
const sunY = saddle[1] - sunR * 0.62
const tunduk = [-0.42, 0, 0.42]
  .map((offset) => {
    const bow = offset * sunR * 0.75
    const x = offset * sunR * 1.1
    const reach = Math.sqrt(1 - (offset * 1.1) ** 2) * sunR
    return (
      `<path d="M${sunX + x},${sunY - reach} Q${sunX + x + bow},${sunY} ${sunX + x},${sunY + reach}"/>` +
      `<path d="M${sunX - reach},${sunY + x} Q${sunX},${sunY + x + bow} ${sunX + reach},${sunY + x}"/>`
    )
  })
  .join('')

const svg = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${W} ${H}" preserveAspectRatio="xMidYMax slice" role="img" aria-hidden="true">
  <defs>
    <linearGradient id="sky" x1="0" y1="0" x2="0" y2="1">
      <stop offset="0" stop-color="#0b201f"/>
      <stop offset="0.2" stop-color="#143835"/>
      <stop offset="0.36" stop-color="#3a3947"/>
      <stop offset="0.47" stop-color="#8a5650"/>
      <stop offset="0.56" stop-color="#d59a66"/>
      <stop offset="0.66" stop-color="#f4d9a6"/>
    </linearGradient>
    <radialGradient id="halo" cx="0.5" cy="0.5" r="0.5">
      <stop offset="0" stop-color="#ffe9b8" stop-opacity="0.85"/>
      <stop offset="0.3" stop-color="#f6c98a" stop-opacity="0.4"/>
      <stop offset="1" stop-color="#e9a56b" stop-opacity="0"/>
    </radialGradient>
    <radialGradient id="sun" cx="0.5" cy="0.45" r="0.6">
      <stop offset="0" stop-color="#fff3d4"/>
      <stop offset="1" stop-color="#f0bd6c"/>
    </radialGradient>
    <linearGradient id="far" x1="0" y1="0" x2="0" y2="1">
      <stop offset="0" stop-color="#7d6278"/>
      <stop offset="1" stop-color="#c79a86"/>
    </linearGradient>
    <linearGradient id="middle" x1="0" y1="0" x2="0" y2="1">
      <stop offset="0" stop-color="#553048"/>
      <stop offset="1" stop-color="#8b5a5e"/>
    </linearGradient>
    <linearGradient id="near" x1="0" y1="0" x2="0" y2="1">
      <stop offset="0" stop-color="#2f2338"/>
      <stop offset="1" stop-color="#4d3344"/>
    </linearGradient>
    <linearGradient id="hills" x1="0" y1="0" x2="0" y2="1">
      <stop offset="0" stop-color="#16302e"/>
      <stop offset="1" stop-color="#1f403c"/>
    </linearGradient>
    <linearGradient id="mist" x1="0" y1="0" x2="0" y2="1">
      <stop offset="0" stop-color="#f6dcc0" stop-opacity="0"/>
      <stop offset="0.7" stop-color="#f6dcc0" stop-opacity="0.22"/>
      <stop offset="1" stop-color="#f6dcc0" stop-opacity="0"/>
    </linearGradient>
    <linearGradient id="door" x1="0" y1="0" x2="0" y2="1">
      <stop offset="0" stop-color="#ffd98a"/>
      <stop offset="1" stop-color="#e2893f"/>
    </linearGradient>
  </defs>
  <rect width="${W}" height="${H}" fill="url(#sky)"/>
  <g fill="#fff6e0">${stars}</g>
  <circle cx="${sunX}" cy="${sunY}" r="${sunR * 2.7}" fill="url(#halo)"/>
  <circle cx="${sunX}" cy="${sunY}" r="${sunR}" fill="url(#sun)"/>
  <g fill="none" stroke="#c98d3f" stroke-width="3" opacity="0.45" stroke-linecap="round">${tunduk}</g>
  <path d="${area(far)}" fill="url(#far)"/>
  <path d="${snow(far, 470, 3)}" fill="#fbeedd" opacity="0.92"/>
  <path d="${area(middle)}" fill="url(#middle)"/>
  <path d="${snow(middle, 500, 9)}" fill="#f3d9c4" opacity="0.5"/>
  <rect y="500" width="${W}" height="240" fill="url(#mist)"/>
  <path d="${area(near)}" fill="url(#near)"/>
  <path d="${area(hills)}" fill="url(#hills)"/>
  <path d="${forest(hills, 0, 380, 18, 34, 74)} ${forest(hills, 1200, 1600, 24, 34, 74)}" fill="#122a28"/>
  <path d="${area(ground)}" fill="#0c1c1b"/>
  <path d="${forest(ground, 10, 300, 9, 60, 120)} ${forest(ground, 1290, 1590, 11, 60, 124)}" fill="#0c1c1b"/>
  ${yurt}
</svg>
`

writeFileSync(new URL('../src/assets/hero.svg', import.meta.url), svg)
console.log('hero.svg', (svg.length / 1024).toFixed(1), 'КБ')
