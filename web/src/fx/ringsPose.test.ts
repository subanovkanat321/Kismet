import { expect, test } from 'vitest'
import { AXIS_A, AXIS_B, FLASH_PEAK_AT, FLY, LINK, pitchAt, pose, SETTLED_AT, SNAP, TOUCH, TOUCH_AT, yawAt } from './ringsPose'

const FRAME = 1 / 60

test('кольца начинают далеко друг от друга и невидимыми, а заканчивают сцепленными и на своих местах', () => {
  const start = pose(0)
  expect(start.fade).toBe(0)
  expect(start.centerB[0] - start.centerA[0]).toBeGreaterThan(5)
  // Издалека: оба кольца в глубине сцены, левое дальше правого
  expect(start.centerA[2]).toBeLessThan(start.centerB[2])
  expect(start.centerB[2]).toBeLessThan(-3)
  expect(start.flash).toBe(0)
  expect(start.shadow).toBe(0)

  for (const t of [SETTLED_AT, SETTLED_AT + 5, 1e6]) {
    const rest = pose(t)
    expect(rest.centerA).toEqual([-LINK, 0, 0])
    expect(rest.centerB).toEqual([LINK, 0, 0])
    expect(rest.axisA).toEqual(AXIS_A)
    expect(rest.axisB).toEqual(AXIS_B)
    expect(rest.gap).toBe(0)
    expect(rest.zoom).toBe(1)
    expect(rest.fade).toBe(1)
    expect(rest.shadow).toBe(1)
    expect(rest.yawLag).toBe(0)
  }
  // Вспышка к этому времени погасла и больше не возвращается
  expect(pose(SETTLED_AT).flash).toBeLessThan(0.03)
  expect(pose(SETTLED_AT + 1).flash).toBe(0)
})

test('вспышка приходится на мгновение, когда ободки проходят друг сквозь друга', () => {
  // Ободки встречаются при зазоре TOUCH — и именно на секунде TOUCH_AT
  expect(pose(TOUCH_AT).gap).toBeCloseTo(TOUCH, 6)
  // Встреча — внутри рывка, а не раньше и не позже
  expect(TOUCH_AT).toBeGreaterThan(FLY)
  expect(TOUCH_AT).toBeLessThan(FLY + SNAP)

  // Пока ободки пересекаются (зазор от 0.28 до 0.12), свет уже яркий
  const crossing = []
  for (let t = FLY; t < FLY + SNAP; t += FRAME / 4) {
    const { gap, flash } = pose(t)
    if (gap < TOUCH + 0.08 && gap > TOUCH - 0.08) crossing.push(flash)
  }
  expect(crossing.length).toBeGreaterThan(4)
  expect(Math.min(...crossing)).toBeGreaterThan(0.3)
  // В саму встречу — почти в полную силу, пик — сразу за ней
  expect(pose(TOUCH_AT).flash).toBeGreaterThan(0.8)
  expect(pose(FLASH_PEAK_AT).flash).toBeCloseTo(1, 6)
  expect(FLASH_PEAK_AT - TOUCH_AT).toBeLessThan(2 * FRAME)

  // До рывка вспышки нет вовсе: кольца ещё только подлетают
  for (let t = 0; t <= FLY; t += FRAME) expect(pose(t).flash).toBe(0)
  // После пика свет только гаснет
  let last = 1
  for (let t = FLASH_PEAK_AT + FRAME; t < SETTLED_AT; t += FRAME) {
    const { flash } = pose(t)
    expect(flash).toBeLessThan(last)
    last = flash
  }
})

test('подлёт — навстречу и без остановок раньше времени; после сцепки кольца не расходятся', () => {
  let last = pose(0).gap
  for (let t = FRAME; t < FLY + SNAP; t += FRAME) {
    const { gap } = pose(t)
    expect(gap).toBeLessThan(last)
    last = gap
  }
  // В конце подлёта ободки ещё не касаются: пересечение целиком приходится на рывок
  expect(pose(FLY).gap).toBeGreaterThan(TOUCH + 0.1)
  // Пружина: проскочили сцепку, но ободки больше не пересекаются и далеко не расходятся
  for (let t = FLY + SNAP; t < SETTLED_AT + 1; t += FRAME) {
    const { gap } = pose(t)
    expect(Math.abs(gap)).toBeLessThanOrEqual(0.0501)
  }
})

test('движение плавное: между соседними кадрами нет скачков — ни в положении, ни в повороте, ни в размере', () => {
  let before = pose(0)
  let yawBefore = yawAt(before, 0)
  for (let t = FRAME; t < SETTLED_AT + 0.5; t += FRAME) {
    const now = pose(t)
    const turned = Math.max(0, t - FLY)
    const yaw = yawAt(now, turned)
    for (const key of ['centerA', 'centerB', 'axisA', 'axisB'] as const) {
      const step = Math.hypot(...now[key].map((value, i) => value - before[key][i]))
      // Самое быстрое место — начало подлёта: кольцо проходит из глубины не больше 0.45 за кадр
      expect(step, `${key} на ${t.toFixed(3)} с`).toBeLessThan(0.45)
    }
    expect(Math.abs(now.zoom - before.zoom)).toBeLessThan(0.02)
    expect(Math.abs(now.fade - before.fade)).toBeLessThan(0.06)
    expect(Math.abs(yaw - yawBefore)).toBeLessThan(0.06)
    // Оси остаются единичными: иначе кольцо на экране сплющится
    expect(Math.hypot(...now.axisA)).toBeCloseTo(1, 3)
    expect(Math.hypot(...now.axisB)).toBeCloseTo(1, 3)
    before = now
    yawBefore = yaw
  }
  // На стыках частей положение сходится: конец подлёта = начало рывка, конец рывка = начало пружины
  for (const joint of [FLY, FLY + SNAP, SETTLED_AT]) {
    expect(Math.abs(pose(joint - 1e-6).gap - pose(joint + 1e-6).gap)).toBeLessThan(1e-3)
    expect(Math.abs(pose(joint - 1e-6).zoom - pose(joint + 1e-6).zoom)).toBeLessThan(1e-3)
  }
})

test('оба кольца всегда внутри шара, по которому видеокарта отсекает пустые лучи', () => {
  for (let t = 0; t < SETTLED_AT + 1; t += FRAME) {
    const { centerA, centerB, bound } = pose(t)
    // Радиус кольца 0.62 и половина ширины ободка с запасом
    expect(bound).toBeGreaterThanOrEqual(Math.hypot(...centerA) + 0.75)
    expect(bound).toBeGreaterThanOrEqual(Math.hypot(...centerB) + 0.75)
  }
  expect(pose(SETTLED_AT).bound).toBeLessThan(1.25)
})

test('после сцепки пара вращается с постоянной скоростью и слегка покачивается', () => {
  const rest = pose(SETTLED_AT)
  expect(yawAt(rest, 10) - yawAt(rest, 0)).toBeCloseTo(4.2, 6)
  for (let turned = 0; turned < 30; turned += 0.5) {
    expect(pitchAt(turned)).toBeGreaterThanOrEqual(0.4)
    expect(pitchAt(turned)).toBeLessThanOrEqual(0.6)
  }
})
