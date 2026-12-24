/*
 * Раскадровка колец на первом экране: где каждое кольцо и как повёрнуто в каждый момент.
 * Здесь только арифметика, без видеокарты, — поэтому её проверяют обычные тесты (ringsPose.test.ts).
 *
 * Выход колец — три части:
 *   1. Подлёт. Кольца издалека, кувыркаясь, идут навстречу и останавливаются почти вплотную.
 *   2. Рывок. Они резко сходятся. В середине рывка ободки проходят друг сквозь друга — так
 *      кольца оказываются продетыми одно в другое. Именно на это мгновение приходится вспышка:
 *      свет закрывает то, чего у настоящих колец не бывает.
 *   3. Пружина. Кольца чуть проскакивают место сцепки и возвращаются.
 * Дальше пара просто медленно вращается.
 */

type Vec3 = [number, number, number]

/** Половина расстояния между центрами сцепленных колец. */
export const LINK = 0.42
/** Радиус кольца (тот же, что в шейдере). */
const RADIUS = 0.62
/** Оси сцепленных колец: плоскости почти перпендикулярны. */
export const AXIS_A: Vec3 = [0, 0.9394, 0.3429]
export const AXIS_B: Vec3 = [0, -0.2474, 0.9689]

/** Сколько секунд длится подлёт. */
export const FLY = 0.94
/** Сколько секунд длится рывок. */
export const SNAP = 0.22
/** Зазор между ободками в начале пути, в конце подлёта и в дальней точке «проскока». */
const FAR = 2.4
const NEAR = 0.44
const OVER = -0.05
/**
 * Зазор, при котором ободки встречаются. Кольца лежат вдоль одной прямой, поэтому это видно
 * из чисел: ободок левого кольца доходит до точки −LINK − зазор + RADIUS, ободок правого — до
 * LINK + зазор − RADIUS; они совпадают, когда зазор равен RADIUS − LINK.
 */
export const TOUCH = RADIUS - LINK
/** Какую долю рывка кольца идут до встречи ободков (рывок разгоняется: путь растёт как квадрат времени). */
const TOUCH_PART = Math.sqrt((NEAR - TOUCH) / (NEAR - OVER))
/** Секунда, на которой ободки встречаются. */
export const TOUCH_AT = FLY + SNAP * TOUCH_PART
/** Вспышка разгорается заранее и достигает полной силы сразу после встречи ободков. */
const FLASH_RISE = 0.06
export const FLASH_PEAK_AT = TOUCH_AT + 0.01
/** Секунда, после которой кольца стоят на месте и только вращаются. */
export const SETTLED_AT = FLY + SNAP + 1.2

/** Угол, под которым пара колец видна в момент сцепки, и скорость её вращения потом (радиан в секунду). */
const YAW = 2.3
const TURN_SPEED = 0.42
/** Сколько секунд вращения «отмотано» у неподвижного кадра: под этим углом пара смотрится лучше всего. */
export const PARADE = 0.65

const clamp01 = (value: number) => Math.min(1, Math.max(0, value))

/** Поворот вектора вокруг оси (формула Родрига). */
function turn(v: Vec3, axis: Vec3, angle: number): Vec3 {
  const c = Math.cos(angle)
  const s = Math.sin(angle)
  const dot = v[0] * axis[0] + v[1] * axis[1] + v[2] * axis[2]
  const cross: Vec3 = [axis[1] * v[2] - axis[2] * v[1], axis[2] * v[0] - axis[0] * v[2], axis[0] * v[1] - axis[1] * v[0]]
  return [0, 1, 2].map((i) => v[i] * c + cross[i] * s + axis[i] * dot * (1 - c)) as Vec3
}

export interface Pose {
  centerA: Vec3
  centerB: Vec3
  axisA: Vec3
  axisB: Vec3
  /** Зазор сверх сцепки: 0 — кольца на месте. */
  gap: number
  /** Сила вспышки, 0…1. */
  flash: number
  /** Сила тени под кольцами, 0…1. */
  shadow: number
  /** Прозрачность колец, 0…1: в первые мгновения они проявляются. */
  fade: number
  /** Увеличение: после сцепки пара на миг «вздрагивает». */
  zoom: number
  /** Радиус шара вокруг начала координат, в котором лежат оба кольца. */
  bound: number
  /** На сколько пара ещё не довернулась до своего угла (радианы). */
  yawLag: number
}

/** Положение колец на секунде t от начала выхода. После SETTLED_AT — всегда одно и то же. */
export function pose(t: number): Pose {
  // Сколько пути осталось в подлёте: 1 — только вылетели, 0 — подлетели. Замедляется к концу
  const left = t < FLY ? Math.pow(1 - clamp01(t / FLY), 3) : 0

  let gap: number
  if (t < FLY) {
    gap = NEAR + (FAR - NEAR) * left
  } else if (t < FLY + SNAP) {
    const part = (t - FLY) / SNAP
    gap = NEAR + (OVER - NEAR) * part * part
  } else if (t < SETTLED_AT) {
    const since = t - FLY - SNAP
    gap = OVER * Math.exp(-7 * since) * Math.cos(16 * since)
  } else {
    gap = 0
  }

  // Пока летят — кувыркаются; к концу подлёта каждое кольцо приходит ровно в своё положение
  const spin = 5.2 * left
  // Левое кольцо идёт из глубины и сверху, правое — ближе и снизу: не зеркально, а как два разных пути
  const lift = 0.5 * left
  // «0 − x», а не «−x»: у стоящих на месте колец координаты — обычные нули, без знака
  const centerA: Vec3 = [-(LINK + gap), lift, 0 - 8 * left]
  const centerB: Vec3 = [LINK + gap, 0 - lift, 0 - 4 * left]

  const sinceFlash = t - (FLASH_PEAK_AT - FLASH_RISE)
  const flash =
    sinceFlash <= 0 || t >= SETTLED_AT + 1
      ? 0
      : sinceFlash < FLASH_RISE
        ? sinceFlash / FLASH_RISE
        : Math.exp(-(sinceFlash - FLASH_RISE) * 3.2)

  const sinceLink = t - FLY - SNAP
  const zoom = sinceLink > 0 && t < SETTLED_AT ? 1 + 0.08 * Math.exp(-5 * sinceLink) * Math.sin(12 * sinceLink) : 1

  return {
    centerA,
    centerB,
    axisA: turn(AXIS_A, [0, 0, 1], spin),
    axisB: turn(AXIS_B, [0, 1, 0], -1.3 * spin),
    gap,
    flash,
    shadow: clamp01((t - 0.6) / 0.7),
    fade: clamp01(t / 0.3),
    zoom,
    bound: Math.max(Math.hypot(...centerA), Math.hypot(...centerB)) + RADIUS + 0.14,
    yawLag: 0.9 * left,
  }
}

/** Угол пары колец вокруг вертикали: turned — сколько секунд она уже вращается после сцепки. */
export function yawAt(pose: Pose, turned: number): number {
  return YAW + TURN_SPEED * turned - pose.yawLag
}

/** Наклон пары к зрителю: слегка «дышит». */
export function pitchAt(turned: number): number {
  return 0.5 + Math.sin(turned * 0.55) * 0.1
}
