import { StrictMode } from 'react'
import { act, cleanup, render } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { pose, SETTLED_AT } from './ringsPose'

// Кольца рисует видеокарта, а в тестовой среде её нет. Здесь вместо неё заглушка, которая
// записывает, что у неё просили. Проверяется не картинка (её смотрят в браузере), а «жизнь» сцены:
// запуск, пауза за экраном, остановка на слабом устройстве, уход со страницы, возврат холста.

type Call = [name: string, args: unknown[]]

interface Card {
  /** Высокая точность чисел в шейдере есть. */
  precise: boolean
  /** Шейдер этого вида не собирается; 'ALL' — ни один. */
  broken?: 'VERTEX_SHADER' | 'FRAGMENT_SHADER' | 'ALL'
  /** Видеокарта сама отобрала холст. */
  gone: boolean
  calls: Call[]
  lost: number
}

let card: Card
/** Холсты, которые уже возвращены видеокарте. Как в браузере, это насовсем: на таком холсте больше ничего не собрать. */
let released: WeakSet<HTMLCanvasElement>
/** Заглушка WebGL: любое имя заглавными буквами — константа, любое другое — функция. */
function fakeContext(canvas: HTMLCanvasElement) {
  const dead = () => card.gone || released.has(canvas)
  const answers: Record<string, (...args: unknown[]) => unknown> = {
    getShaderPrecisionFormat: () => ({ precision: card.precise ? 23 : 0 }),
    createShader: (type) => ({ shader: type }),
    createProgram: () => ({ program: true }),
    createBuffer: () => ({}),
    getShaderParameter: (shader) => !dead() && card.broken !== 'ALL' && card.broken !== (shader as { shader: string }).shader,
    getProgramParameter: () => true,
    getAttribLocation: () => 0,
    getUniformLocation: (_program, name) => name,
    isContextLost: dead,
    getExtension: (name) =>
      name === 'WEBGL_lose_context'
        ? {
            loseContext: () => {
              card.lost += 1
              released.add(canvas)
            },
          }
        : null,
  }
  return new Proxy(
    {},
    {
      get: (_target, name: string) =>
        name === name.toUpperCase()
          ? name
          : (...args: unknown[]) => {
              card.calls.push([name, args])
              return answers[name]?.(...args)
            },
    },
  )
}

/** Наблюдатель «виден ли холст»: тест сам говорит, когда кольца на экране. */
class Watcher {
  static last: Watcher | undefined
  disconnected = false
  private readonly notify: (entries: { isIntersecting: boolean }[]) => void

  constructor(notify: (entries: { isIntersecting: boolean }[]) => void) {
    this.notify = notify
    Watcher.last = this
  }

  observe() {}

  disconnect() {
    this.disconnected = true
  }

  show(visible: boolean) {
    this.notify([{ isIntersecting: visible }])
  }
}

// Кадры анимации: тест выдаёт их сам, по одному, с нужным временем
let pending: ((now: number) => void) | undefined
let cancelled = 0
let clock = 0
/** Отрисовать следующий кадр через ms миллисекунд после прошлого. false — кадра никто не ждал. */
function frame(ms = 16) {
  const draw = pending
  if (!draw) return false
  pending = undefined
  clock += ms
  draw(clock)
  return true
}

const drawn = () => card.calls.filter(([name]) => name === 'drawArrays').length
/** Последнее значение, переданное в шейдер под этим именем. */
const sent = (name: string) => card.calls.filter(([call, args]) => call.startsWith('uniform') && args[0] === name).at(-1)?.[1].at(-1)

let calm = false
vi.stubGlobal('WebGLRenderingContext', class {})
vi.stubGlobal('IntersectionObserver', Watcher)
// Модуль колец при загрузке проверяет, есть ли WebGL: подключаем его после заглушек
const { Rings } = await import('./Rings')
const { setTheme } = await import('../theme')

beforeEach(() => {
  card = { precise: true, gone: false, calls: [], lost: 0 }
  released = new WeakSet()
  pending = undefined
  cancelled = 0
  clock = 1000
  calm = false
  Watcher.last = undefined
  vi.stubGlobal('requestAnimationFrame', (draw: (now: number) => void) => {
    pending = draw
    return 1
  })
  vi.stubGlobal('cancelAnimationFrame', () => {
    cancelled += 1
    pending = undefined
  })
  vi.stubGlobal('matchMedia', (query: string) => ({
    matches: calm && query.includes('reduced-motion'),
    addEventListener: () => undefined,
    removeEventListener: () => undefined,
  }))
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockImplementation(function (this: HTMLCanvasElement) {
    return fakeContext(this) as never
  })
  // Время страницы и время кадров — одни часы, как в браузере
  vi.spyOn(performance, 'now').mockImplementation(() => clock)
  // У холста в тестовой среде нет размера — задаём, чтобы видеть, как меняется чёткость
  vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockReturnValue(400)
  vi.spyOn(HTMLElement.prototype, 'clientHeight', 'get').mockReturnValue(300)
})

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  setTheme('emerald')
})

function show() {
  const view = render(<Rings stage />)
  const wrap = view.container.querySelector('.rings') as HTMLElement
  const canvas = view.container.querySelector('canvas') as HTMLCanvasElement
  return { ...view, wrap, canvas }
}

test('кольца рисуются, пока они на экране; за экраном видеокарта отдыхает', () => {
  const { wrap } = show()
  expect(wrap.classList.contains('flat')).toBe(false)
  // Первый кадр — сразу, чтобы холст не был пустым; дальше ждём, пока кольца покажутся на экране
  expect(frame()).toBe(true)
  expect(drawn()).toBe(1)
  expect(frame()).toBe(false)

  Watcher.last?.show(true)
  for (let i = 0; i < 5; i++) expect(frame()).toBe(true)
  expect(drawn()).toBe(6)

  Watcher.last?.show(false)
  // Кадр, который уже был заказан, рисуется, а следующего никто не просит
  expect(frame()).toBe(true)
  expect(frame()).toBe(false)

  Watcher.last?.show(true)
  expect(frame()).toBe(true)
})

test('уход со страницы: кадр отменён, наблюдатель снят, холст возвращён видеокарте', () => {
  const view = show()
  Watcher.last?.show(true)
  frame()
  const watcher = Watcher.last

  view.unmount()

  expect(cancelled).toBe(1)
  expect(pending).toBeUndefined()
  expect(watcher?.disconnected).toBe(true)
  expect(card.calls.map(([name]) => name)).toEqual(expect.arrayContaining(['deleteBuffer', 'deleteProgram', 'deleteShader']))
  // Без этого каждый показ главной оставлял бы за собой занятый холст
  expect(card.lost).toBe(1)
})

// В режиме разработки (npm run dev) React нарочно выполняет каждый эффект дважды: запуск, остановка,
// снова запуск. Остановка возвращает холст видеокарте — и на том же холсте второй запуск не удался бы
test('сцену запустили, остановили и запустили снова: кольца рисуются на новом холсте', () => {
  const view = render(
    <StrictMode>
      <Rings stage />
    </StrictMode>,
  )
  const wrap = view.container.querySelector('.rings') as HTMLElement

  // Первый холст возвращён видеокарте и убран со страницы; на его месте второй
  expect(card.lost).toBe(1)
  expect(wrap.querySelectorAll('canvas')).toHaveLength(1)
  expect(wrap.classList.contains('flat')).toBe(false)
  Watcher.last?.show(true)
  const before = drawn()
  expect(frame()).toBe(true)
  expect(frame()).toBe(true)
  expect(drawn()).toBe(before + 2)

  view.unmount()
  expect(card.lost).toBe(2)
})

test('видеокарта потеряла холст, а потом сцену запустили заново: рисунок сменяется кольцами', () => {
  const view = show()
  card.gone = true
  view.canvas.dispatchEvent(new Event('webglcontextlost'))
  expect(view.wrap.classList.contains('flat')).toBe(true)

  // Видеокарта вернулась (ноутбук проснулся), и сцена запускается снова — с другим видом
  card.gone = false
  view.rerender(<Rings />)

  expect(view.wrap.classList.contains('flat')).toBe(false)
  const canvases = view.wrap.querySelectorAll('canvas')
  expect(canvases).toHaveLength(1)
  expect(canvases[0]).not.toBe(view.canvas)
  expect(frame()).toBe(true)
})

test('кольца не запустились, а потом сцену запустили заново: рисунок сменяется кольцами', () => {
  card.precise = false
  const view = show()
  expect(view.wrap.classList.contains('flat')).toBe(true)
  // Холст, на котором ничего не вышло, на странице не остаётся
  expect(view.wrap.querySelector('canvas')).toBeNull()

  card.precise = true
  view.rerender(<Rings />)

  expect(view.wrap.classList.contains('flat')).toBe(false)
  expect(view.wrap.querySelectorAll('canvas')).toHaveLength(1)
})

test('видеокарта не успевает: сначала падает чёткость, потом анимация останавливается, кольца стоят сцепленными', () => {
  // Цвет металла кольца берут из оформления страницы: в розовом он другой
  vi.spyOn(window, 'getComputedStyle').mockImplementation(
    () => ({ getPropertyValue: (name: string) => (document.documentElement.dataset.theme === 'rose' && name === '--scene-metal' ? '0.9 0.5 0.6' : '') }) as CSSStyleDeclaration,
  )
  // Под каким углом кольца стоят у того, кто просил меньше движения: под ним они смотрятся лучше всего
  calm = true
  const quiet = show()
  frame()
  const parade = sent('uRot')
  quiet.unmount()
  calm = false
  card.calls = []
  card.lost = 0

  const { canvas } = show()
  Watcher.last?.show(true)
  // Загрузка страницы: первые доли секунды медленные кадры не в счёт
  for (let i = 0; i < 12; i++) frame(50)
  expect(canvas.width).toBe(400)

  for (let i = 0; i < 10; i++) frame(50)
  frame(50)
  expect(canvas.width).toBe(300)
  for (let i = 0; i < 10; i++) frame(50)
  expect(canvas.width).toBe(200)

  // Мельче уже некуда. 20 кадров в секунду (телефон в энергосбережении) — всё ещё движение: не замираем
  for (let i = 0; i < 100; i++) expect(frame(50)).toBe(true)
  // А меньше 11 кадров в секунду три секунды подряд — это уже не анимация, и её больше нет
  let more = 0
  while (more < 200 && frame(100)) more += 1
  expect(more).toBeGreaterThanOrEqual(30)
  expect(more).toBeLessThan(40)
  expect(pending).toBeUndefined()
  expect(canvas.width).toBe(200)
  // Последний кадр — кольца на своих местах, вспышки нет: как у тех, кто просил меньше движения
  const rest = pose(SETTLED_AT)
  expect(sent('uCenterA')).toEqual(rest.centerA)
  expect(sent('uCenterB')).toEqual(rest.centerB)
  expect(sent('uFade')).toBe(1)
  // И под тем же углом: не под тем, на котором их застала остановка
  expect(sent('uRot')).toEqual(parade)

  // Оформление сменили, страницу прокрутили: кольца перекрашиваются одним кадром и не поворачиваются
  vi.spyOn(window, 'scrollY', 'get').mockReturnValue(400)
  const before = drawn()
  act(() => setTheme('rose'))
  expect(frame()).toBe(true)
  expect(drawn()).toBe(before + 1)
  // Новый цвет — сразу, без плавного перехода: перехода без анимации не бывает
  expect(sent('uMetalA')).toEqual([0.9, 0.5, 0.6])
  expect(sent('uRot')).toEqual(parade)
  expect(frame()).toBe(false)

  // Через полсекунды изменился размер окна: кадр перерисован, кольца стоят под тем же углом
  clock += 500
  act(() => void window.dispatchEvent(new Event('resize')))
  expect(frame()).toBe(true)
  expect(sent('uRot')).toEqual(parade)
  expect(frame()).toBe(false)
})

test('пока кольца движутся, смена оформления — плавная и с оборотом', () => {
  vi.spyOn(window, 'getComputedStyle').mockImplementation(
    () => ({ getPropertyValue: (name: string) => (document.documentElement.dataset.theme === 'rose' && name === '--scene-metal' ? '0.9 0.5 0.6' : '') }) as CSSStyleDeclaration,
  )
  show()
  Watcher.last?.show(true)
  for (let i = 0; i < 20; i++) frame()
  const before = sent('uRot')

  act(() => setTheme('rose'))
  for (let i = 0; i < 6; i++) frame()

  // Через шесть кадров цвет ещё в пути, а пара повёрнута заметно сильнее, чем от обычного вращения
  const metal = sent('uMetalA') as number[]
  expect(metal).not.toEqual([0.9, 0.5, 0.6])
  expect(Math.abs((sent('uRot') as Float32Array)[0] - (before as Float32Array)[0])).toBeGreaterThan(0.2)
})

test('быстрая видеокарта: чёткость не падает, анимация идёт', () => {
  const { canvas } = show()
  Watcher.last?.show(true)

  for (let i = 0; i < 300; i++) expect(frame(16)).toBe(true)

  expect(canvas.width).toBe(400)
})

test('отдельные медленные кадры чёткость не снижают: считаются только идущие подряд', () => {
  const { canvas } = show()
  Watcher.last?.show(true)
  for (let i = 0; i < 12; i++) frame(50)

  for (let i = 0; i < 40; i++) {
    for (let slow = 0; slow < 9; slow++) frame(50)
    frame(16)
  }

  expect(canvas.width).toBe(400)
})

test('человек просил меньше движения: один неподвижный кадр со сцепленными кольцами', () => {
  calm = true
  show()
  Watcher.last?.show(true)

  expect(frame()).toBe(true)
  expect(frame()).toBe(false)
  expect(sent('uCenterA')).toEqual(pose(SETTLED_AT).centerA)
  expect(sent('uFlash')).toBeLessThan(0.03)
})

test('шейдеру не хватает точности чисел: вместо холста рисунок, холст возвращён', () => {
  card.precise = false
  const { wrap } = show()

  expect(wrap.classList.contains('flat')).toBe(true)
  expect(pending).toBeUndefined()
  expect(card.lost).toBe(1)
  expect(card.calls.some(([name]) => name === 'createShader')).toBe(false)
})

test.each(['FRAGMENT_SHADER', 'VERTEX_SHADER', 'ALL'] as const)('шейдер не собрался (%s): вместо холста рисунок, созданное удалено, холст возвращён', (broken) => {
  card.broken = broken
  const { wrap } = show()

  expect(wrap.classList.contains('flat')).toBe(true)
  expect(pending).toBeUndefined()
  // Удалено всё, что успели создать: программа и оба шейдера — в том числе тот, что собрался
  const deleted = card.calls.filter(([name]) => name === 'deleteShader').map(([, args]) => (args[0] as { shader: string } | null)?.shader)
  expect(deleted).toEqual(expect.arrayContaining(['VERTEX_SHADER', 'FRAGMENT_SHADER']))
  expect(card.calls.filter(([name, args]) => name === 'deleteProgram' && args[0])).toHaveLength(1)
  expect(card.lost).toBe(1)
})

test('видеокарта потеряла холст: показан рисунок, отрисовка остановлена', () => {
  const { wrap, canvas } = show()
  Watcher.last?.show(true)
  frame()

  card.gone = true
  canvas.dispatchEvent(new Event('webglcontextlost'))

  expect(wrap.classList.contains('flat')).toBe(true)
  expect(cancelled).toBe(1)
  expect(frame()).toBe(false)
  // Холст уже отобран: возвращать его второй раз нельзя
  expect(card.lost).toBe(0)
})
