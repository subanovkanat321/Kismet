import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useId,
  useRef,
  useState,
  type InputHTMLAttributes,
  type ReactNode,
} from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'
import { ArrowLeft, Eye, EyeOff, Info, Lock, RefreshCw } from 'lucide-react'
import { ApiError, type EditsState } from './api'
import { languageNames, languages, type Language } from './i18n'
import { ky } from './i18n/ky'
import { ru } from './i18n/ru'
import { ageKey, dateText, waitText } from './text'
import { setTheme, themes, useTheme } from './theme'

/**
 * Текст ошибки для человека: по коду с сервера, на выбранном языке. Берём прямо из словаря,
 * а не через t(): в кодах есть точки («auth.invalid»), которые i18next принял бы за вложенность.
 */
export function useErrorText() {
  const { i18n } = useTranslation()
  return (error: unknown): string => {
    const texts: Record<string, string> = (i18n.language === 'ky' ? ky : ru).errors
    if (!(error instanceof ApiError)) return texts.unknown
    const text = texts[error.code] ?? texts.unknown
    const language = i18n.language === 'ky' ? 'ky' : 'ru'
    return text
      .replace('{{wait}}', waitText(error.retryAfterSeconds ?? 0, language))
      .replace('{{date}}', error.availableAt ? dateText(new Date(error.availableAt), language, true) : '')
  }
}

/** Выполнить один раз при открытии экрана (обычно — загрузить данные). */
export function useOnMount(effect: () => void) {
  const first = useRef(effect)
  useEffect(() => {
    first.current()
  }, [])
}

/**
 * «Занято»: пока действие выполняется, повторное нажатие ничего не делает.
 * На медленной связи ответа нет несколько секунд, и человек нажимает кнопку ещё раз. Без этой
 * защиты запрос уходил дважды: две анкеты родственника, ошибка «уже отправлено» сразу после успеха.
 * busy — для disabled у кнопки; run(действие) запускает действие, если ничего не выполняется.
 * Действие само ловит свои ошибки и показывает их человеку.
 */
export function useBusy() {
  const [busy, setBusy] = useState(false)
  // Отметка в ref ставится сразу. Состояние busy экран узнаёт только при следующей отрисовке,
  // и второе нажатие могло бы её опередить
  const running = useRef(false)
  const run = useCallback(async (action: () => Promise<unknown>) => {
    if (running.current) return
    running.current = true
    setBusy(true)
    try {
      await action()
    } finally {
      running.current = false
      setBusy(false)
    }
  }, [])
  return [busy, run] as const
}

export function Field({ label, hint, ...input }: { label: string; hint?: string } & InputHTMLAttributes<HTMLInputElement>) {
  return (
    <label className="field">
      <span>{label}</span>
      <input {...input} />
      {hint && <small>{hint}</small>}
    </label>
  )
}

/** Поле пароля с кнопкой «показать»: на телефоне легко ошибиться, не видя букв. */
export function PasswordField({ label, hint, ...input }: { label: string; hint?: string } & InputHTMLAttributes<HTMLInputElement>) {
  const { t } = useTranslation()
  const id = useId()
  const [shown, setShown] = useState(false)
  return (
    <div className="field">
      <label htmlFor={id}>{label}</label>
      <span className="password">
        <input {...input} id={id} type={shown ? 'text' : 'password'} />
        <button
          type="button"
          aria-label={shown ? t('ui.hidePassword') : t('ui.showPassword')}
          aria-pressed={shown}
          onClick={() => setShown(!shown)}
        >
          {shown ? <EyeOff /> : <Eye />}
        </button>
      </span>
      {hint && <small>{hint}</small>}
    </div>
  )
}

export function Check({ label, ...input }: { label: ReactNode } & InputHTMLAttributes<HTMLInputElement>) {
  return (
    <label className="check">
      <input type="checkbox" {...input} />
      <span>{label}</span>
    </label>
  )
}

export function ErrorText({ children }: { children?: string }) {
  return children ? (
    <p className="error" role="alert">
      {children}
    </p>
  ) : null
}

/** Сообщение «получилось»: программа чтения с экрана произнесёт его сама. */
export function OkText({ children }: { children?: ReactNode }) {
  return children ? (
    <p className="ok" role="status">
      {children}
    </p>
  ) : null
}

/**
 * Пояснение о «днях изменений» одобренной анкеты: что будет после изменения, сколько таких
 * дней осталось и когда снова можно менять, если они кончились.
 */
export function EditsNote({ edits, where }: { edits: EditsState; where: 'profile' | 'test' }) {
  const { t } = useTranslation()
  const date = useDateText()
  if (edits.pending) {
    return (
      <p className="callout warn">
        <RefreshCw aria-hidden="true" />
        <span>{t('edits.pending')}</span>
      </p>
    )
  }
  if (edits.left === 0) {
    return (
      <p className="callout warn">
        <Lock aria-hidden="true" />
        <span>{t('edits.limit', { date: edits.availableAt ? date(edits.availableAt, true) : '' })}</span>
      </p>
    )
  }
  return (
    <p className="callout">
      <Info aria-hidden="true" />
      <span>{t(where === 'profile' ? 'edits.warnProfile' : 'edits.warnTest', { left: edits.left })}</span>
    </p>
  )
}

/** Дни изменений кончились, а сегодняшний ещё не начат: менять то, что влияет на подбор, нельзя. */
export function editsLocked(edits: EditsState | null | undefined): boolean {
  return !!edits && !edits.pending && edits.left === 0
}

export function Loading() {
  const { t } = useTranslation()
  return (
    <p className="loading" role="status">
      <span className="spinner" aria-hidden="true" />
      {t('common.loading')}
    </p>
  )
}

// На кнопке — короткое название; полное показывается подсказкой
const shortNames: Record<Language, string> = { ru: 'Рус', ky: 'Кыр' }

export function LanguageSwitch() {
  const { t, i18n } = useTranslation()
  return (
    <div role="group" aria-label={t('language')} className="languages">
      {languages.map((language) => (
        <button
          key={language}
          type="button"
          lang={language}
          // Имя кнопки для программ чтения с экрана — то же, что видно глазом («Рус»): человек,
          // который управляет голосом, называет то, что видит. Полное название — в подсказке (title).
          title={languageNames[language]}
          aria-pressed={i18n.language === language}
          onClick={() => void i18n.changeLanguage(language)}
        >
          {shortNames[language]}
        </button>
      ))}
    </div>
  )
}

/**
 * Переключатель оформления: зелёное или розовое. Выбор хранится на устройстве (см. theme.ts).
 * compact — только кружки-образцы без подписей: для подвала и шапки панели менеджера.
 */
export function ThemeSwitch({ compact = false }: { compact?: boolean }) {
  const { t } = useTranslation()
  const theme = useTheme()
  return (
    <div role="group" aria-label={t('theme.title')} className={`theme-switch ${compact ? 'compact' : ''}`}>
      {themes.map((item) => (
        <button
          key={item}
          type="button"
          aria-pressed={theme === item}
          aria-label={compact ? t(`theme.${item}`) : undefined}
          title={compact ? t(`theme.${item}`) : undefined}
          onClick={() => setTheme(item)}
        >
          <i className={item} aria-hidden="true" />
          {!compact && t(`theme.${item}`)}
        </button>
      ))}
    </div>
  )
}

/** Словарь анкеты на выбранном языке — для ключей с точками и для списков вариантов. */
export function useProfileTexts() {
  const { i18n } = useTranslation()
  return (i18n.language === 'ky' ? ky : ru).profile
}

/** Дата так, как её пишут на выбранном языке. */
export function useDateText() {
  const { i18n } = useTranslation()
  return (iso: string, withTime = false) => dateText(new Date(iso), i18n.language === 'ky' ? 'ky' : 'ru', withTime)
}

/** Возраст словами на выбранном языке: «21 год», «22 года», «25 лет». */
export function useAgeText() {
  const { t } = useTranslation()
  return (age: number) => t(ageKey(age), { age })
}

/** Заголовок страницы кабинета: ссылка назад, название, пояснение и кнопки справа. */
export function PageHead(props: { title: string; lead?: ReactNode; back?: { to: string; label: string }; children?: ReactNode }) {
  return (
    <header className="page-head">
      {props.back && (
        <Link className="back-link" to={props.back.to}>
          <ArrowLeft />
          {props.back.label}
        </Link>
      )}
      <div className="row">
        <h1>{props.title}</h1>
        {props.children}
      </div>
      {props.lead && <p>{props.lead}</p>}
    </header>
  )
}

export function Empty({ icon, title, children }: { icon: ReactNode; title?: string; children?: ReactNode }) {
  return (
    <div className="empty">
      {icon}
      {title && <h3>{title}</h3>}
      {children && <p>{children}</p>}
    </div>
  )
}

/**
 * true, когда элемент хотя бы раз попал в окно браузера. Там, где браузер не умеет за этим
 * следить (старые браузеры, тесты), — сразу true: содержимое не должно остаться невидимым.
 */
export function useSeen<T extends Element>(rootMargin = '0px 0px -8% 0px') {
  const element = useRef<T>(null)
  const [seen, setSeen] = useState(typeof IntersectionObserver === 'undefined')

  useEffect(() => {
    const node = element.current
    if (!node || typeof IntersectionObserver === 'undefined') return
    const observer = new IntersectionObserver(
      (entries) => {
        if (entries.some((entry) => entry.isIntersecting)) {
          setSeen(true)
          observer.disconnect()
        }
      },
      { rootMargin },
    )
    observer.observe(node)
    return () => observer.disconnect()
  }, [rootMargin])

  return [element, seen] as const
}

/** Какую часть окружности занимает цветной кончик дуги в кольце. */
const RING_TIP = 0.07

/**
 * Кольцо с процентом совпадения. Дуга дорисовывается, когда кольцо попадает в окно; её кончик
 * окрашен цветом украшений. Само число не анимируется: его читает программа чтения с экрана.
 */
export function Ring({ percent, size = 88, label }: { percent: number; size?: number; label: string }) {
  const [element, seen] = useSeen<HTMLSpanElement>('0px')
  const radius = 42
  const length = 2 * Math.PI * radius
  const drawn = seen ? Math.max(0, Math.min(100, percent)) / 100 : 0
  const tip = Math.min(RING_TIP, drawn)
  return (
    <span ref={element} className="ring" style={{ '--ring-size': `${size}px` } as never} role="img" aria-label={label}>
      <svg viewBox="0 0 100 100" aria-hidden="true">
        <circle className="track" cx="50" cy="50" r={radius} fill="none" strokeWidth="8" />
        <circle
          className="value"
          cx="50"
          cy="50"
          r={radius}
          fill="none"
          strokeWidth="8"
          strokeDasharray={length}
          strokeDashoffset={length * (1 - drawn)}
        />
        {/* Кончик дуги: короткий штрих, сдвинутый к её концу */}
        <circle
          className="tip"
          cx="50"
          cy="50"
          r={radius}
          fill="none"
          strokeWidth="8"
          strokeDasharray={`${length * tip} ${length}`}
          strokeDashoffset={-length * (drawn - tip)}
          opacity={drawn > 0 ? 1 : 0}
        />
      </svg>
      <b aria-hidden="true">
        {percent}
        <small>%</small>
      </b>
    </span>
  )
}

/**
 * Блок плавно появляется, когда до него долистали. delay — задержка в миллисекундах: соседние
 * блоки появляются по очереди. Вид появления задаёт класс (например, rise — «встаёт» из глубины).
 * Без JavaScript-наблюдателя или при выключенных анимациях блок просто виден.
 */
export function Reveal({ children, className = '', delay = 0 }: { children: ReactNode; className?: string; delay?: number }) {
  const [element, seen] = useSeen<HTMLDivElement>()
  return (
    <div
      ref={element}
      className={`reveal ${seen ? 'shown' : ''} ${className}`}
      style={delay ? ({ '--delay': `${delay}ms` } as never) : undefined}
    >
      {children}
    </div>
  )
}

// ── Окна ────────────────────────────────────────────────────────────────────

/**
 * Окно поверх страницы на встроенном элементе <dialog>: браузер сам запирает в нём клавиатуру,
 * закрывает по Esc и возвращает фокус туда, где он был.
 */
export function Modal({ title, onClose, children }: { title: string; onClose: () => void; children: ReactNode }) {
  const dialog = useRef<HTMLDialogElement>(null)

  useEffect(() => {
    const node = dialog.current
    if (!node || node.open) return
    // В старых браузерах и в тестах showModal может не быть — тогда окно просто открыто
    if (typeof node.showModal === 'function') node.showModal()
    else node.setAttribute('open', '')
  }, [])

  return (
    <dialog
      ref={dialog}
      className="modal"
      aria-labelledby="modal-title"
      onCancel={(event) => {
        event.preventDefault()
        onClose()
      }}
      onClick={(event) => {
        // Щелчок по затемнению вокруг окна
        if (event.target === event.currentTarget) onClose()
      }}
    >
      <div className="modal-body">
        <h2 id="modal-title">{title}</h2>
        {children}
      </div>
    </dialog>
  )
}

interface ConfirmOptions {
  title: string
  text?: string
  confirmLabel: string
  danger?: boolean
}

const ConfirmContext = createContext<(options: ConfirmOptions) => Promise<boolean>>(() => Promise.resolve(false))

/**
 * Вопрос «вы уверены?» своим окном вместо window.confirm: окно браузера нельзя оформить,
 * перевести кнопки на киргизский и сделать опасную кнопку заметной.
 * Использование: if (!(await confirm({ title, confirmLabel }))) return
 */
export function ConfirmProvider({ children }: { children: ReactNode }) {
  const { t } = useTranslation()
  const [options, setOptions] = useState<ConfirmOptions>()
  const answer = useRef<((ok: boolean) => void) | undefined>(undefined)

  const confirm = useCallback(
    (next: ConfirmOptions) =>
      new Promise<boolean>((resolve) => {
        answer.current = resolve
        setOptions(next)
      }),
    [],
  )

  function finish(ok: boolean) {
    setOptions(undefined)
    answer.current?.(ok)
    answer.current = undefined
  }

  return (
    <ConfirmContext.Provider value={confirm}>
      {children}
      {options && (
        <Modal title={options.title} onClose={() => finish(false)}>
          {options.text && <p>{options.text}</p>}
          <div className="modal-actions">
            {/* «Отмена» первая: на неё встаёт фокус, случайный Enter ничего не удалит */}
            <button className="button" type="button" onClick={() => finish(false)}>
              {t('ui.cancel')}
            </button>
            <button className={`button ${options.danger ? 'danger' : 'primary'}`} type="button" onClick={() => finish(true)}>
              {options.confirmLabel}
            </button>
          </div>
        </Modal>
      )}
    </ConfirmContext.Provider>
  )
}

export function useConfirm() {
  return useContext(ConfirmContext)
}
