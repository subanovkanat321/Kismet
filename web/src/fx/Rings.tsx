import { useEffect, useId, useRef } from 'react'
import { useTheme } from '../theme'
import { prefersCalm } from './motion'

/*
 * Два сцепленных обручальных кольца, которые медленно вращаются. Это настоящий объём, а не
 * картинка: видеокарта для каждой точки холста считает, попадает ли луч взгляда в кольцо и что
 * в этой точке отражается (WebGL, приём «ray marching» — шаг по лучу на расстояние до ближайшей
 * поверхности). Библиотек нет: один небольшой шейдер ниже.
 *
 * Где WebGL нет или он не запустился, вместо холста показываются те же кольца, нарисованные
 * линиями (SVG): сайт от этого не ломается.
 */

const VERTEX = 'attribute vec2 aPos; void main() { gl_Position = vec4(aPos, 0.0, 1.0); }'

const FRAGMENT = `
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif

uniform vec2 uRes;    // размер холста в пикселях
uniform mat3 uRot;    // поворот пары колец
uniform vec3 uMetalA; // цвет металла первого кольца
uniform vec3 uMetalB; // и второго

const float CAMERA = 6.0;  // расстояние от глаза до колец
const float FOCUS = 7.2;   // «фокусное расстояние»: больше — крупнее
const float RADIUS = 0.62; // радиус кольца
const vec2 BAND = vec2(0.02, 0.066); // половина толщины и половина ширины ободка (до скругления)
const float EDGE = 0.036;  // скругление края ободка

// Кольца продеты одно в другое: центры разнесены по оси X, плоскости почти перпендикулярны
const vec3 CENTER_A = vec3(-0.42, 0.0, 0.0);
const vec3 CENTER_B = vec3(0.42, 0.0, 0.0);
const vec3 AXIS_A = vec3(0.0, 0.9394, 0.3429);
const vec3 AXIS_B = vec3(0.0, -0.2474, 0.9689);

// Расстояние от точки до кольца: ободок со скруглёнными краями, свёрнутый вокруг оси
float ring(vec3 p, vec3 axis) {
  float h = dot(p, axis);
  float q = length(p - axis * h) - RADIUS;
  vec2 d = abs(vec2(q, h)) - BAND;
  return length(max(d, 0.0)) + min(max(d.x, d.y), 0.0) - EDGE;
}

float scene(vec3 p) {
  return min(ring(p - CENTER_A, AXIS_A), ring(p - CENTER_B, AXIS_B));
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
  c *= 1.0 - 0.6 * smoothstep(0.16, 0.0, abs(d.y + 0.1));
  return c;
}

void main() {
  float side = min(uRes.x, uRes.y);
  vec2 uv = (gl_FragCoord.xy * 2.0 - uRes) / side;
  vec3 eye = vec3(0.0, 0.0, CAMERA);
  vec3 ray = normalize(vec3(uv, -FOCUS));

  // Оба кольца целиком лежат в шаре радиуса 1.2: луч мимо шара дальше не считаем
  float b = dot(eye, ray);
  float disc = b * b - (dot(eye, eye) - 1.44);
  if (disc < 0.0) {
    gl_FragColor = vec4(0.0);
    return;
  }
  float root = sqrt(disc);
  float t = -b - root;
  float tEnd = -b + root;

  // Вращаем не кольца, а луч: так расстояние до колец считается без лишних умножений
  vec3 o = uRot * eye;
  vec3 dir = uRot * ray;

  float nearest = 1000.0;
  float tNearest = t;
  bool hit = false;
  for (int i = 0; i < 72; i++) {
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
  float pixel = 2.0 / side * tNearest / FOCUS;
  float alpha = hit ? 1.0 : 1.0 - smoothstep(0.0, pixel * 1.5, nearest);
  if (alpha < 0.004) {
    gl_FragColor = vec4(0.0);
    return;
  }

  vec3 p = o + dir * (hit ? t : tNearest);
  vec3 metal = ring(p - CENTER_A, AXIS_A) < ring(p - CENTER_B, AXIS_B) ? uMetalA : uMetalB;
  // Обратно в координаты зрителя: кольца вращаются, а свет стоит на месте
  vec3 n = normalAt(p) * uRot;
  float facing = max(dot(n, -ray), 0.0);
  // Металл на скользящих углах отражает почти всё, в лоб — окрашивает отражение своим цветом
  vec3 fresnel = metal + (1.0 - metal) * pow(1.0 - facing, 5.0);
  vec3 col = studio(reflect(ray, n)) * fresnel + metal * 0.07;
  col = 1.0 - exp(-col * 1.5);
  // Сжатие яркости выше приглушает цвет — возвращаем металлу насыщенность
  col = max(mix(vec3(dot(col, vec3(0.299, 0.587, 0.114))), col, 1.45), 0.0);
  col = pow(col, vec3(0.4545));
  gl_FragColor = vec4(col * alpha, alpha);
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

/** Цвет металла из переменной оформления вида «1 0.8 0.42» (доли красного, зелёного, синего). */
function metal(node: Element, name: string, fallback: number[]): number[] {
  const parts = getComputedStyle(node).getPropertyValue(name).trim().split(/\s+/).map(Number)
  return parts.length === 3 && parts.every((part) => Number.isFinite(part)) ? parts : fallback
}

/** Матрица поворота: вокруг вертикальной оси (yaw), затем наклон к зрителю (pitch). */
function rotation(yaw: number, pitch: number): Float32Array {
  const cy = Math.cos(yaw)
  const sy = Math.sin(yaw)
  const cp = Math.cos(pitch)
  const sp = Math.sin(pitch)
  return new Float32Array([cy, 0, sy, sy * sp, cp, -cy * sp, -sy * cp, sp, cy * cp])
}

/**
 * Запускает отрисовку колец на холсте. Возвращает функцию остановки или null, если WebGL
 * не запустился (старое устройство, отключён в настройках, не собрался шейдер).
 */
function startRings(canvas: HTMLCanvasElement): (() => void) | null {
  const gl = canvas.getContext('webgl', { alpha: true, antialias: false, powerPreference: 'low-power' })
  if (!gl) return null
  const vertex = compile(gl, gl.VERTEX_SHADER, VERTEX)
  const fragment = compile(gl, gl.FRAGMENT_SHADER, FRAGMENT)
  const program = gl.createProgram()
  if (!vertex || !fragment || !program) return null
  gl.attachShader(program, vertex)
  gl.attachShader(program, fragment)
  gl.linkProgram(program)
  if (!gl.getProgramParameter(program, gl.LINK_STATUS)) return null
  gl.useProgram(program)

  // Один треугольник, накрывающий весь холст: шейдер выполнится для каждой его точки
  const buffer = gl.createBuffer()
  gl.bindBuffer(gl.ARRAY_BUFFER, buffer)
  gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW)
  const position = gl.getAttribLocation(program, 'aPos')
  gl.enableVertexAttribArray(position)
  gl.vertexAttribPointer(position, 2, gl.FLOAT, false, 0, 0)

  const uRes = gl.getUniformLocation(program, 'uRes')
  const uRot = gl.getUniformLocation(program, 'uRot')
  gl.uniform3fv(gl.getUniformLocation(program, 'uMetalA'), metal(canvas, '--scene-metal', [1, 0.76, 0.34]))
  gl.uniform3fv(gl.getUniformLocation(program, 'uMetalB'), metal(canvas, '--scene-metal-2', [0.93, 0.94, 0.95]))

  const calm = prefersCalm()
  // На телефоне чёткость ниже: экран мельче, а считать приходится на слабой видеокарте
  const sharpness = matchMedia('(pointer: coarse)').matches ? 1.5 : 2
  let frame = 0
  let last = 0
  // Начальный угол подобран так, чтобы неподвижный кадр («меньше движения») смотрелся хорошо
  let time = 2.3
  let visible = false
  let stopped = false

  const draw = (now: number) => {
    frame = 0
    if (stopped) return
    if (last && !calm) time += Math.min(0.05, (now - last) / 1000)
    last = now
    const ratio = Math.min(window.devicePixelRatio || 1, sharpness)
    const width = Math.max(1, Math.round(canvas.clientWidth * ratio))
    const height = Math.max(1, Math.round(canvas.clientHeight * ratio))
    if (canvas.width !== width || canvas.height !== height) {
      canvas.width = width
      canvas.height = height
      gl.viewport(0, 0, width, height)
    }
    gl.uniform2f(uRes, width, height)
    gl.uniformMatrix3fv(uRot, false, rotation(time * 0.42, 0.5 + Math.sin(time * 0.55) * 0.1))
    gl.drawArrays(gl.TRIANGLES, 0, 3)
    if (!calm && visible && !document.hidden) frame = requestAnimationFrame(draw)
  }

  // Рисуем, только пока кольца видны: за экраном и в свёрнутой вкладке видеокарта отдыхает
  const wake = () => {
    if (frame || stopped) return
    last = 0
    frame = requestAnimationFrame(draw)
  }
  const observer = new IntersectionObserver((entries) => {
    visible = entries[entries.length - 1].isIntersecting
    if (visible) wake()
  })
  observer.observe(canvas)
  document.addEventListener('visibilitychange', wake)
  window.addEventListener('resize', wake)
  wake()

  return () => {
    // Остановку могут вызвать дважды: при потере холста и при уходе со страницы
    if (stopped) return
    stopped = true
    cancelAnimationFrame(frame)
    observer.disconnect()
    document.removeEventListener('visibilitychange', wake)
    window.removeEventListener('resize', wake)
    gl.deleteBuffer(buffer)
    gl.deleteProgram(program)
    gl.deleteShader(vertex)
    gl.deleteShader(fragment)
  }
}

// В тестах и в очень старых браузерах WebGL нет совсем — холст даже не создаём
const hasWebGL = typeof WebGLRenderingContext !== 'undefined' && typeof IntersectionObserver !== 'undefined'

/** Сцепленные кольца: вращающиеся объёмные (WebGL) или, если не вышло, нарисованные линиями. */
export function Rings({ className = '' }: { className?: string }) {
  const wrap = useRef<HTMLSpanElement>(null)
  const canvas = useRef<HTMLCanvasElement>(null)
  // Цвет металла зависит от оформления: при его смене кольца запускаются заново
  const theme = useTheme()
  // Имя для заливок в рисунке: своё у каждого экземпляра, только из букв и цифр
  const id = `rings${useId().replace(/[^a-zA-Z0-9]/g, '')}`

  useEffect(() => {
    const holder = wrap.current
    const node = canvas.current
    if (!holder || !node) return
    const stop = startRings(node)
    if (!stop) {
      // Не запустилось — показываем нарисованные кольца (правило .rings.flat в scene.css)
      holder.classList.add('flat')
      return
    }
    // Видеокарта может «потерять» холст (например, после сна ноутбука) — тогда тоже рисунок,
    // а отрисовку останавливаем: рисовать больше некуда
    const onLost = () => {
      holder.classList.add('flat')
      stop()
    }
    node.addEventListener('webglcontextlost', onLost)
    return () => {
      node.removeEventListener('webglcontextlost', onLost)
      stop()
    }
  }, [theme])

  return (
    <span ref={wrap} className={`rings ${hasWebGL ? '' : 'flat'} ${className}`} aria-hidden="true">
      {hasWebGL && <canvas ref={canvas} />}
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
