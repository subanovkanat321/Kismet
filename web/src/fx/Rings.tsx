import { useEffect, useId, useRef } from 'react'
import { useTheme } from '../theme'
import { prefersCalm } from './motion'
import { FLY, PARADE, pitchAt, pose, SETTLED_AT, yawAt } from './ringsPose'

/*
 * Два сцепленных обручальных кольца, которые медленно вращаются. Это настоящий объём, а не
 * картинка: видеокарта для каждой точки холста считает, попадает ли луч взгляда в кольцо и что
 * в этой точке отражается (WebGL, приём «ray marching» — шаг по лучу на расстояние до ближайшей
 * поверхности). Библиотек нет: один небольшой шейдер ниже.
 *
 * У колец два вида. Обычный — небольшое украшение: пара просто вращается. Сцена (stage) — первый
 * экран главной: кольца прилетают издалека и сцепляются со вспышкой (раскадровка — в ringsPose.ts),
 * под ними лежит тень, а потом пара поворачивается вслед за указателем мыши и прокруткой страницы.
 *
 * Где WebGL нет или он не запустился, вместо холста показываются те же кольца, нарисованные
 * линиями (SVG): сайт от этого не ломается.
 */

const VERTEX = 'attribute vec2 aPos; void main() { gl_Position = vec4(aPos, 0.0, 1.0); }'

const FRAGMENT = `
precision highp float;

uniform vec2 uRes;     // размер холста в пикселях
uniform mat3 uRot;     // поворот пары колец
uniform vec3 uCenterA; // центр первого кольца
uniform vec3 uCenterB; // и второго
uniform vec3 uAxisA;   // ось первого кольца: куда «смотрит» его плоскость
uniform vec3 uAxisB;
uniform vec3 uMetalA;  // цвет металла первого кольца
uniform vec3 uMetalB;
uniform vec3 uGlow;    // цвет вспышки и тени
uniform float uFocus;  // «фокусное расстояние»: больше — крупнее
uniform float uBound;  // радиус шара, в котором лежат оба кольца
uniform float uFlash;  // сила вспышки, 0..1
uniform float uShadow; // сила тени под кольцами, 0..1
uniform float uFade;   // прозрачность всей картины, 0..1
uniform float uLift;   // сдвиг картины вверх: под кольцами остаётся место для тени

const float CAMERA = 6.0;  // расстояние от глаза до колец
const float RADIUS = 0.62; // радиус кольца
const vec2 BAND = vec2(0.02, 0.066); // половина толщины и половина ширины ободка (до скругления)
const float EDGE = 0.036;  // скругление края ободка

// Расстояние от точки до кольца: ободок со скруглёнными краями, свёрнутый вокруг оси
float ring(vec3 p, vec3 axis) {
  float h = dot(p, axis);
  float q = length(p - axis * h) - RADIUS;
  vec2 d = abs(vec2(q, h)) - BAND;
  return length(max(d, 0.0)) + min(max(d.x, d.y), 0.0) - EDGE;
}

float scene(vec3 p) {
  return min(ring(p - uCenterA, uAxisA), ring(p - uCenterB, uAxisB));
}

// Куда «смотрит» поверхность в точке: по четырём соседним замерам расстояния
vec3 normalAt(vec3 p) {
  const vec2 e = vec2(1.0, -1.0) * 0.0012;
  return normalize(
    e.xyy * scene(p + e.xyy) + e.yyx * scene(p + e.yyx) + e.yxy * scene(p + e.yxy) + e.xxx * scene(p + e.xxx)
  );
}

// Что отражается в металле: тёмный пол, светлый потолок и три светильника, как в фотостудии
vec3 studio(vec3 d) {
  vec3 c = mix(vec3(0.07, 0.06, 0.06), vec3(0.66, 0.64, 0.62), smoothstep(-0.5, 0.8, d.y));
  c += 2.6 * smoothstep(0.82, 0.97, dot(d, vec3(0.42, 0.78, 0.46)));
  c += 1.5 * smoothstep(0.88, 0.99, dot(d, vec3(-0.80, 0.24, 0.55)));
  c += 0.9 * smoothstep(0.93, 1.0, dot(d, vec3(0.18, -0.36, 0.92)));
  // Тёмная полоса у горизонта: на металле она даёт чёткую границу отражения
  c *= 1.0 - 0.6 * (1.0 - smoothstep(0.0, 0.16, abs(d.y + 0.1)));
  return c;
}

void main() {
  float side = min(uRes.x, uRes.y);
  vec2 uv = (gl_FragCoord.xy * 2.0 - uRes) / side - vec2(0.0, uLift);
  // У самого края холста картина плавно гаснет: ни кольцо на подлёте, ни луч вспышки
  // не обрываются по прямой линии
  vec2 edge = abs(gl_FragCoord.xy * 2.0 - uRes) / uRes;
  float inside = uFade * (1.0 - smoothstep(0.94, 1.0, max(edge.x, edge.y)));

  // Подложка: мягкая тень под кольцами и свет вспышки. Их размеры идут за размером колец
  vec2 w = uv * 5.0 / uFocus;
  vec2 s = (w - vec2(0.0, -0.86)) / vec2(0.95, 0.085);
  float shade = uShadow * 0.3 * exp(-dot(s, s) * 1.6);
  float r2 = dot(w, w);
  float halo = uFlash * (0.85 * exp(-r2 * 5.0) + 0.5 * exp(-r2 * 38.0));
  // Лучи: тонкие вдоль горизонтали и вертикали, чуть слабее — по диагоналям
  vec2 g = vec2(w.x + w.y, w.x - w.y) * 0.7071;
  float rays = exp(-abs(w.y) * 46.0) * exp(-abs(w.x) * 2.2) + exp(-abs(w.x) * 46.0) * exp(-abs(w.y) * 3.0)
             + 0.5 * (exp(-abs(g.y) * 60.0) * exp(-abs(g.x) * 4.0) + exp(-abs(g.x) * 60.0) * exp(-abs(g.y) * 4.0));
  float light = clamp(halo + uFlash * rays * 0.9, 0.0, 1.0);
  vec3 lightColor = mix(uGlow, vec3(1.0), smoothstep(0.35, 1.0, light));
  // Свет поверх тени. Цвет уже умножен на прозрачность: так холст складывается со страницей
  vec4 base = vec4(uGlow * 0.3 * shade, shade);
  base = vec4(lightColor * light, light) + base * (1.0 - light);

  vec3 eye = vec3(0.0, 0.0, CAMERA);
  vec3 ray = normalize(vec3(uv, -uFocus));

  // Оба кольца целиком лежат в шаре радиуса uBound: луч мимо шара дальше не считаем
  float b = dot(eye, ray);
  float disc = b * b - (dot(eye, eye) - uBound * uBound);
  if (disc < 0.0) {
    gl_FragColor = base * inside;
    return;
  }
  float root = sqrt(disc);
  // На подлёте шар большой, и глаз оказывается внутри него — тогда идём от самого глаза
  float t = max(-b - root, 0.0);
  float tEnd = -b + root;

  // Вращаем не кольца, а луч: так расстояние до колец считается без лишних умножений
  vec3 o = uRot * eye;
  vec3 dir = uRot * ray;

  float nearest = 1000.0;
  float tNearest = t;
  bool hit = false;
  for (int i = 0; i < 80; i++) {
    float d = scene(o + dir * t);
    if (d < nearest) {
      nearest = d;
      tNearest = t;
    }
    if (d < 0.0008) {
      hit = true;
      break;
    }
    t += d;
    if (t > tEnd) break;
  }

  // Сглаживание края: луч, прошедший вплотную к кольцу, закрашивается частично
  float pixel = 2.0 / side * tNearest / uFocus;
  float alpha = hit ? 1.0 : 1.0 - smoothstep(0.0, pixel * 1.5, nearest);
  if (alpha < 0.004) {
    gl_FragColor = base * inside;
    return;
  }

  vec3 p = o + dir * (hit ? t : tNearest);
  float dA = ring(p - uCenterA, uAxisA);
  float dB = ring(p - uCenterB, uAxisB);
  vec3 metal = dA < dB ? uMetalA : uMetalB;
  // Обратно в координаты зрителя: кольца вращаются, а свет стоит на месте
  vec3 n = normalAt(p) * uRot;
  float facing = max(dot(n, -ray), 0.0);
  // Металл на скользящих углах отражает почти всё, в лоб — окрашивает отражение своим цветом
  vec3 fresnel = metal + (1.0 - metal) * pow(1.0 - facing, 5.0);
  vec3 col = studio(reflect(ray, n)) * fresnel + metal * 0.07;
  // Там, где кольца близко друг к другу, одно затеняет другое
  col *= 0.6 + 0.4 * smoothstep(0.0, 0.22, max(dA, dB));
  col = 1.0 - exp(-col * 1.5);
  // Сжатие яркости выше приглушает цвет — возвращаем металлу насыщенность
  col = max(mix(vec3(dot(col, vec3(0.299, 0.587, 0.114))), col, 1.45), 0.0);
  col = pow(col, vec3(0.4545));
  // Во вспышке металл «пересвечен»: кольца на мгновение тонут в свете
  col = mix(col, vec3(1.0), clamp(light * 1.15, 0.0, 1.0));
  gl_FragColor = (vec4(col * alpha, alpha) + base * (1.0 - alpha)) * inside;
}
`

function compile(gl: WebGLRenderingContext, type: number, source: string): WebGLShader | null {
  const shader = gl.createShader(type)
  if (!shader) return null
  gl.shaderSource(shader, source)
  gl.compileShader(shader)
  if (gl.getShaderParameter(shader, gl.COMPILE_STATUS)) return shader
  gl.deleteShader(shader)
  return null
}

/**
 * Программа из двух шейдеров. null — собрать не вышло; всё, что успели создать, удалено.
 * Шейдеру нужна высокая точность чисел: расстояния до колец он сравнивает с тысячными долями.
 * Где её нет (очень старые телефоны), вместо колец получился бы шум — там показываем рисунок.
 */
function build(gl: WebGLRenderingContext) {
  if (!gl.getShaderPrecisionFormat(gl.FRAGMENT_SHADER, gl.HIGH_FLOAT)?.precision) return null
  const vertex = compile(gl, gl.VERTEX_SHADER, VERTEX)
  const fragment = compile(gl, gl.FRAGMENT_SHADER, FRAGMENT)
  const program = gl.createProgram()
  if (vertex && fragment && program) {
    gl.attachShader(program, vertex)
    gl.attachShader(program, fragment)
    gl.linkProgram(program)
    if (gl.getProgramParameter(program, gl.LINK_STATUS)) return { program, vertex, fragment }
  }
  gl.deleteProgram(program)
  gl.deleteShader(vertex)
  gl.deleteShader(fragment)
  return null
}

/**
 * Вернуть видеокарте холст. Браузер держит лишь несколько таких холстов сразу и, когда их
 * становится слишком много, гасит самые старые — не дожидаясь, пока память освободится сама.
 */
function release(gl: WebGLRenderingContext) {
  if (!gl.isContextLost()) gl.getExtension('WEBGL_lose_context')?.loseContext()
}

type Color = [number, number, number]

/** Цвет из переменной оформления вида «1 0.8 0.42» (доли красного, зелёного, синего). */
function color(style: CSSStyleDeclaration, name: string, fallback: Color): Color {
  const parts = style.getPropertyValue(name).trim().split(/\s+/).map(Number)
  return parts.length === 3 && parts.every((part) => Number.isFinite(part)) ? (parts as Color) : fallback
}

/** Цвета колец в текущем оформлении: два металла и свет вспышки (он же цвет тени). */
function palette(node: Element): Color[] {
  const style = getComputedStyle(node)
  return [
    color(style, '--scene-metal', [1, 0.76, 0.34]),
    color(style, '--scene-metal-2', [0.93, 0.94, 0.95]),
    color(style, '--scene-glow', [0.86, 0.62, 0.2]),
  ]
}

/** Матрица поворота: вокруг вертикальной оси (yaw), затем наклон к зрителю (pitch). */
function rotation(yaw: number, pitch: number): Float32Array {
  const cy = Math.cos(yaw)
  const sy = Math.sin(yaw)
  const cp = Math.cos(pitch)
  const sp = Math.sin(pitch)
  return new Float32Array([cy, 0, sy, sy * sp, cp, -cy * sp, -sy * cp, sp, cy * cp])
}

const clamp = (value: number, min: number, max: number) => Math.min(max, Math.max(min, value))
const easeOut = (part: number) => 1 - Math.pow(1 - clamp(part, 0, 1), 3)

/** Кадр дольше этого — «медленный»: видеокарта не успевает. */
const SLOW_FRAME_S = 0.04
/** Столько медленных кадров подряд — и чёткость картины снижается на ступень. */
const SLOW_FRAMES = 10
/** Ниже этой доли чёткость не опускаем: кольца стали бы мутными. */
const MIN_QUALITY = 0.5
/** Столько «непригодных» кадров подряд уже на самой низкой чёткости — и анимация останавливается. */
const GIVE_UP_FRAMES = 30
/**
 * Кадр дольше этого (меньше 11 в секунду) — непригодный. Порог мягче, чем у «медленного»: телефон
 * в режиме энергосбережения рисует 15–30 кадров в секунду, и это всё ещё движение, а не повод замереть.
 */
const STUCK_FRAME_S = 0.09
/** Первые доли секунды кадры не считаем: страница ещё загружается, и тормозит не видеокарта. */
const WARM_UP_S = 0.6
/** За сколько секунд металл перекрашивается при смене оформления и сколько длится оборот в её честь. */
const RECOLOR_S = 0.5
const KICK_S = 1.1

// Выход колец играет один раз за загрузку сайта: вернулся человек на главную из другого раздела —
// кольца уже на месте. Отметка ставится, когда выход действительно пошёл, а не при создании сцены
let entranceSeen = false

interface Controls {
  stop: () => void
  /** Оформление сменилось: перекрасить металл (на сцене — с оборотом колец). */
  recolor: () => void
}

/**
 * Запускает отрисовку колец на холсте. Возвращает управление или null, если WebGL не запустился
 * (старое устройство, отключён в настройках, не собрался шейдер).
 */
function startRings(canvas: HTMLCanvasElement, stage: boolean): Controls | null {
  const gl = canvas.getContext('webgl', { alpha: true, antialias: false, powerPreference: stage ? 'default' : 'low-power' })
  if (!gl) return null
  const built = build(gl)
  if (!built) {
    release(gl)
    return null
  }
  const { program, vertex, fragment } = built
  gl.useProgram(program)

  // Один треугольник, накрывающий весь холст: шейдер выполнится для каждой его точки
  const buffer = gl.createBuffer()
  gl.bindBuffer(gl.ARRAY_BUFFER, buffer)
  gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW)
  const position = gl.getAttribLocation(program, 'aPos')
  gl.enableVertexAttribArray(position)
  gl.vertexAttribPointer(position, 2, gl.FLOAT, false, 0, 0)

  const at = (name: string) => gl.getUniformLocation(program, name)
  const uniform = {
    res: at('uRes'),
    rot: at('uRot'),
    centerA: at('uCenterA'),
    centerB: at('uCenterB'),
    axisA: at('uAxisA'),
    axisB: at('uAxisB'),
    metalA: at('uMetalA'),
    metalB: at('uMetalB'),
    glow: at('uGlow'),
    focus: at('uFocus'),
    bound: at('uBound'),
    flash: at('uFlash'),
    shadow: at('uShadow'),
    fade: at('uFade'),
    lift: at('uLift'),
  }

  const calm = prefersCalm()
  const mouse = stage && !calm && matchMedia('(hover: hover) and (pointer: fine)').matches
  // На телефоне чёткость ниже: экран мельче, а считать приходится на слабой видеокарте
  const sharpness = matchMedia('(pointer: coarse)').matches ? 1.5 : 2
  // Доля от этой чёткости: падает, если видеокарта не успевает
  let quality = 1
  let slowFrames = 0
  let stuckFrames = 0
  // Сколько секунд кольца уже рисуются
  let ran = 0
  // Неподвижный показ: один кадр со сцепленными кольцами, перерисовка только по делу (сменили
  // оформление, изменился размер окна). Так рисуем тем, кто просил «меньше движения», — и там, где
  // видеокарта анимацию не тянет
  let still = calm

  // Выход играем на сцене, один раз, и только если человек не просил «меньше движения».
  // Иначе кольца сразу стоят сцепленными под «парадным» углом
  const entrance = stage && !calm && !entranceSeen
  let clock = entrance ? 0 : SETTLED_AT
  let turned = entrance ? 0 : PARADE

  let frame = 0
  let last = 0
  let visible = false
  let stopped = false

  // Цвета: какие сейчас на экране, к каким идём и когда начали
  let shown = palette(canvas)
  let from = shown
  let to = shown
  let recolorAt = -1
  let kickAt = -1

  // Указатель мыши относительно середины сцены, от −1 до 1: куда хотим повернуть и где сейчас
  let pointer = { x: 0, y: 0 }
  let lean = { x: 0, y: 0 }

  const draw = (now: number) => {
    frame = 0
    if (stopped) return
    const seconds = now / 1000
    const step = last ? Math.min(0.1, seconds - last) : 0
    last = seconds
    if (!still) {
      clock += step
      ran += step
      if (clock > FLY) turned += step
      if (entrance && clock > 0.3) entranceSeen = true
      slowFrames = ran > WARM_UP_S && step > SLOW_FRAME_S ? slowFrames + 1 : 0
      if (quality > MIN_QUALITY) {
        // Несколько медленных кадров подряд — рисуем мельче: плавность важнее чёткости
        if (slowFrames >= SLOW_FRAMES) {
          quality -= 0.25
          slowFrames = 0
        }
      } else if ((stuckFrames = step > STUCK_FRAME_S ? stuckFrames + 1 : 0) >= GIVE_UP_FRAMES) {
        // Мельче уже некуда, а видеокарта всё равно не успевает: слабый телефон или WebGL без
        // ускорения. Дёргающаяся картинка хуже неподвижной, и телефон она греет зря. Кольца встают
        // сцепленными и дальше не движутся
        still = true
        clock = SETTLED_AT
        turned = PARADE
      }
    }

    const ratio = Math.min(window.devicePixelRatio || 1, sharpness) * quality
    const width = Math.max(1, Math.round(canvas.clientWidth * ratio))
    const height = Math.max(1, Math.round(canvas.clientHeight * ratio))
    if (canvas.width !== width || canvas.height !== height) {
      canvas.width = width
      canvas.height = height
      gl.viewport(0, 0, width, height)
    }

    if (recolorAt >= 0) {
      const part = still ? 1 : clamp((seconds - recolorAt) / RECOLOR_S, 0, 1)
      shown = from.map((start, i) => start.map((value, c) => value + (to[i][c] - value) * part) as Color)
      if (part === 1) recolorAt = -1
    }
    // Оборот в честь нового оформления: полный круг, так что в конце пара стоит там же.
    // В неподвижном показе оборота нет
    let kick = 0
    if (kickAt >= 0) {
      const part = (seconds - kickAt) / KICK_S
      if (part < 1 && !still) kick = 2 * Math.PI * easeOut(part)
      else kickAt = -1
    }
    // Наклон догоняет указатель плавно; скорость считается от времени, а не от числа кадров
    const ease = 1 - Math.exp(-step / 0.18)
    lean = { x: lean.x + (pointer.x - lean.x) * ease, y: lean.y + (pointer.y - lean.y) * ease }

    const now_ = pose(clock)
    // На сцене пара ещё и поворачивается вместе с прокруткой страницы: на телефоне это заметно под пальцем
    const moving = stage && !still
    const yaw = yawAt(now_, turned) + kick + (moving ? lean.x * 0.5 + window.scrollY * 0.004 : 0)
    const pitch = clamp(pitchAt(turned) + (moving ? lean.y * 0.25 : 0), 0.2, 0.9)

    gl.uniform2f(uniform.res, width, height)
    gl.uniformMatrix3fv(uniform.rot, false, rotation(yaw, pitch))
    gl.uniform3fv(uniform.centerA, now_.centerA)
    gl.uniform3fv(uniform.centerB, now_.centerB)
    gl.uniform3fv(uniform.axisA, now_.axisA)
    gl.uniform3fv(uniform.axisB, now_.axisB)
    gl.uniform3fv(uniform.metalA, shown[0])
    gl.uniform3fv(uniform.metalB, shown[1])
    gl.uniform3fv(uniform.glow, shown[2])
    gl.uniform1f(uniform.focus, (stage ? 4.4 : 7.2) * now_.zoom)
    gl.uniform1f(uniform.bound, now_.bound)
    gl.uniform1f(uniform.flash, stage ? now_.flash : 0)
    gl.uniform1f(uniform.shadow, stage ? now_.shadow : 0)
    gl.uniform1f(uniform.fade, now_.fade)
    gl.uniform1f(uniform.lift, stage ? 0.1 : 0)
    gl.drawArrays(gl.TRIANGLES, 0, 3)
    if (!still && visible && !document.hidden) frame = requestAnimationFrame(draw)
  }

  // Рисуем, только пока кольца видны: за экраном и в свёрнутой вкладке видеокарта отдыхает
  const wake = () => {
    if (frame || stopped) return
    last = 0
    slowFrames = 0
    stuckFrames = 0
    frame = requestAnimationFrame(draw)
  }
  const onMove = (event: PointerEvent) => {
    if (event.pointerType !== 'mouse') return
    const box = canvas.getBoundingClientRect()
    // Считаем от середины сцены; половина окна в сторону — полный наклон
    pointer = {
      x: clamp((event.clientX - (box.left + box.width / 2)) / (window.innerWidth / 2), -1, 1),
      y: clamp((event.clientY - (box.top + box.height / 2)) / (window.innerHeight / 2), -1, 1),
    }
  }
  const onLeave = () => {
    pointer = { x: 0, y: 0 }
  }
  const observer = new IntersectionObserver((entries) => {
    const now = entries[entries.length - 1].isIntersecting
    if (now === visible) return
    visible = now
    if (visible) wake()
    if (!mouse) return
    // Мышь слушаем, только пока сцена на экране: под ней длинная страница
    if (visible) window.addEventListener('pointermove', onMove, { passive: true })
    else window.removeEventListener('pointermove', onMove)
  })
  observer.observe(canvas)
  document.addEventListener('visibilitychange', wake)
  // Размер холста пересчитывается в каждом кадре — после смены размера окна нужен новый кадр
  window.addEventListener('resize', wake)
  if (mouse) document.documentElement.addEventListener('pointerleave', onLeave)
  wake()

  return {
    recolor: () => {
      const next = palette(canvas)
      if (next.every((item, i) => item.every((value, c) => value === to[i][c]))) return
      from = shown
      to = next
      recolorAt = performance.now() / 1000
      if (stage) kickAt = recolorAt
      wake()
    },
    stop: () => {
      // Остановку могут вызвать дважды: при потере холста и при уходе со страницы
      if (stopped) return
      stopped = true
      cancelAnimationFrame(frame)
      observer.disconnect()
      document.removeEventListener('visibilitychange', wake)
      window.removeEventListener('resize', wake)
      window.removeEventListener('pointermove', onMove)
      document.documentElement.removeEventListener('pointerleave', onLeave)
      gl.deleteBuffer(buffer)
      gl.deleteProgram(program)
      gl.deleteShader(vertex)
      gl.deleteShader(fragment)
      release(gl)
    },
  }
}

// В очень старых браузерах WebGL нет совсем — холст даже не создаём
const hasWebGL = typeof WebGLRenderingContext !== 'undefined' && typeof IntersectionObserver !== 'undefined'

/**
 * Сцепленные кольца: вращающиеся объёмные (WebGL) или, если не вышло, нарисованные линиями.
 * stage — сцена первого экрана: кольца прилетают и сцепляются со вспышкой, под ними тень.
 */
export function Rings({ className = '', stage = false }: { className?: string; stage?: boolean }) {
  const wrap = useRef<HTMLSpanElement>(null)
  const controls = useRef<Controls | null>(null)
  // Цвет металла зависит от оформления: при его смене кольца перекрашиваются
  const theme = useTheme()
  // Имя для заливок в рисунке: своё у каждого экземпляра, только из букв и цифр
  const id = `rings${useId().replace(/[^a-zA-Z0-9]/g, '')}`

  useEffect(() => {
    const holder = wrap.current
    if (!holder || !hasWebGL) return
    // Холст создаётся здесь, а не в разметке. Остановка сцены возвращает холст видеокарте насовсем:
    // второй раз на нём ничего не запустить. А запускается сцена не один раз: в режиме разработки
    // React (StrictMode) нарочно выполняет каждый эффект дважды — и колец там не было бы вовсе
    const node = document.createElement('canvas')
    holder.prepend(node)
    const rings = startRings(node, stage)
    if (!rings) {
      // Не запустилось — показываем нарисованные кольца (правило .rings.flat в scene.css)
      node.remove()
      holder.classList.add('flat')
      return () => holder.classList.remove('flat')
    }
    controls.current = rings
    // Видеокарта может «потерять» холст (например, после сна ноутбука) — тогда тоже рисунок,
    // а отрисовку останавливаем: рисовать больше некуда
    const onLost = () => {
      holder.classList.add('flat')
      rings.stop()
    }
    node.addEventListener('webglcontextlost', onLost)
    return () => {
      controls.current = null
      node.removeEventListener('webglcontextlost', onLost)
      rings.stop()
      node.remove()
      holder.classList.remove('flat')
    }
  }, [stage])

  // При первой отрисовке цвета уже верные, и вызов ничего не делает; дальше — при смене оформления
  useEffect(() => controls.current?.recolor(), [theme])

  return (
    <span ref={wrap} className={`rings ${hasWebGL ? '' : 'flat'} ${className}`} aria-hidden="true">
      <svg className="rings-flat" viewBox="0 0 150 100" fill="none" strokeWidth="9">
        <defs>
          {/* Цвета заливок заданы в scene.css: они берутся из оформления */}
          <linearGradient id={`${id}a`} className="metal-a" x1="0" y1="0" x2="1" y2="1">
            <stop offset="0" className="lit" />
            <stop offset="0.5" className="shade" />
            <stop offset="1" className="lit" />
          </linearGradient>
          <linearGradient id={`${id}b`} className="metal-b" x1="0" y1="1" x2="1" y2="0">
            <stop offset="0" className="lit" />
            <stop offset="0.5" className="shade" />
            <stop offset="1" className="lit" />
          </linearGradient>
        </defs>
        <circle cx="56" cy="50" r="34" stroke={`url(#${id}a)`} />
        <circle cx="94" cy="50" r="34" stroke={`url(#${id}b)`} />
        {/* Дуга первого кольца поверх второго: кольца выглядят продетыми друг в друга */}
        <path d="M80.04 74.04A34 34 0 0 1 58.96 83.87" stroke={`url(#${id}a)`} strokeLinecap="round" />
      </svg>
    </span>
  )
}
