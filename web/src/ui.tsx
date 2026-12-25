import {
  Component,
  createContext,
  useCallback,
  useContext,
  useEffect,
  useId,
  useLayoutEffect,
  useRef,
  useState,
  type ComponentType,
  type InputHTMLAttributes,
  type ReactNode,
} from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useParams } from 'react-router-dom'
import { ArrowLeft, Eye, EyeOff, Info, Lock, RefreshCw } from 'lucide-react'
import { ApiError, type EditsState } from './api'
import { languageNames, languages, messages, shownLanguage, switchLanguage, type Language } from './i18n'
import { renewFailedPages } from './lazyPage'
import { ageKey, dateText, waitText } from './text'
import { setTheme, themes, useTheme } from './theme'

/**
 * Текст ошибки для человека: по коду с сервера, на выбранном языке. Берём прямо из словаря,
 * а не через t(): в кодах есть точки («auth.invalid»), которые i18next принял бы за вложенность.
 *
 * Пока язык не сменился, хук возвращает одну и ту же функцию (useCallback). Страницы ставят её
 * в зависимости своей загрузки: useCallback(load, [errorText]). Новая функция при каждой
 * отрисовке делала новой и загрузку — эффект, который от неё зависит, запускался бы снова и снова.
 */
export function useErrorText() {
  const language = useLanguage()
  return useCallback(
    (error: unknown): string => {
      const texts: Record<string, string> = messages(language).errors
      if (!(error instanceof ApiError)) return texts.unknown
      const text = texts[error.code] ?? texts.unknown
      return text
        .replace('{{wait}}', waitText(error.retryAfterSeconds ?? 0, language))
        .replace('{{date}}', error.availableAt ? dateText(new Date(error.availableAt), language, true) : '')
    },
    [language],
  )
}

/** Выполнить один раз при открытии экрана (обычно — загрузить данные). */
export function useOnMount(effect: () => void) {
  const first = useRef(effect)
  useEffect(() => {
    first.current()
  }, [])
}

/**
 * Страница, которая вся зависит от номера в адресе (/profile/5). Если номер сменился, а страница
 * осталась той же (с /profile/5 сразу на /profile/6), React оставил бы её как есть: с данными
 * пятой анкеты под адресом шестой, и первое же изменение сохранило бы их в шестую. key велит
 * создать страницу заново: прежняя, уходя, досохранит своё по своему адресу, новая загрузит своё.
 * Сейчас таких переходов на сайте нет; это защита на случай, когда они появятся.
 */
export function ById({ page: Page }: { page: ComponentType }) {
  const { id } = useParams()
  return <Page key={id} />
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
  // Что было в фокусе, когда действие началось, и что на этой кнопке было написано
  const pressed = useRef<{ element: HTMLElement; label: string | null } | null>(null)
  const run = useCallback(async (action: () => Promise<unknown>) => {
    if (running.current) return
    running.current = true
    const active = document.activeElement
    pressed.current = active instanceof HTMLElement && active !== document.body ? { element: active, label: active.textContent } : null
    setBusy(true)
    try {
      await action()
    } finally {
      running.current = false
      setBusy(false)
    }
  }, [])
  // Пока запрос идёт, кнопка выключена (disabled), и браузер снимает с неё фокус — он остаётся
  // «нигде». Когда запрос закончился, возвращаем фокус на ту же кнопку: если она осталась на
  // странице, на ней та же надпись и фокус за это время никто не занял. Иначе путь с клавиатуры
  // начался бы с начала страницы, а программа чтения с экрана потеряла бы место.
  // useLayoutEffect, а не useEffect: фокус возвращается в той же отрисовке, в которой кнопка снова
  // включилась. Отложенный эффект мог сработать уже после следующего нажатия и увести фокус с него
  useLayoutEffect(() => {
    if (busy) return
    const was = pressed.current
    pressed.current = null
    if (!was) return
    const { element, label } = was
    const lost = !document.activeElement || document.activeElement === document.body
    // Кнопки, которой на странице уже нет или которая всё ещё выключена, это не коснётся: фокус на них не встаёт
    if (lost && element.textContent === label) element.focus({ preventScroll: true })
  }, [busy])
  return [busy, run] as const
}

/**
 * Куда поставить фокус после отрисовки, когда нажатая кнопка со страницы исчезает: вместо неё
 * появляется результат («Показать номер» → сам номер, «Повторить» → раздел, форма → строка о
 * том, что произошло). Без этого фокус остался бы «нигде», и путь с клавиатуры начался бы сначала.
 * Вызов focusNext(id) перед сменой состояния — и после отрисовки фокус встанет на элемент с этим
 * id, если он на странице есть. useLayoutEffect: в той же отрисовке, сразу за попыткой useBusy
 * вернуть фокус на нажатую кнопку (вызывать после useBusy).
 */
export function useFocusNext() {
  const next = useRef<string | undefined>(undefined)
  useLayoutEffect(() => {
    if (!next.current) return
    const target = document.getElementById(next.current)
    next.current = undefined
    target?.focus()
  })
  return useCallback((id: string) => {
    next.current = id
  }, [])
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

/**
 * Страница не нарисовалась. Чаще всего не скачался её код: пропала связь или сайт обновился, пока
 * вкладка была открыта, и прежних файлов на сервере уже нет. Без такой «границы» React убирает
 * с экрана весь сайт, и человек видит белый лист. Здесь он видит, что случилось, и кнопку:
 * обновление страницы берёт свежую версию сайта.
 *
 * Это класс: ловить ошибку отрисовки в React умеют только компоненты-классы.
 * page — место без рамки сайта (панель менеджера до входа): сообщение само встаёт по центру.
 * resetKey — когда он меняется, сообщение убирается и страница рисуется заново.
 */
interface PageBoundaryProps {
  page?: boolean
  resetKey?: string
  children: ReactNode
}

export class PageBoundary extends Component<PageBoundaryProps, { failed: boolean }> {
  state = { failed: false }

  static getDerivedStateFromError() {
    return { failed: true }
  }

  componentDidCatch() {
    // Отказ на экране. Страницы, чей код не скачался, при следующем открытии запросят его заново
    renewFailedPages()
  }

  componentDidUpdate(before: Readonly<PageBoundaryProps>, beforeState: Readonly<{ failed: boolean }>) {
    // Сообщение уже было на экране, и человек ушёл на другой адрес — убираем его и рисуем заново.
    // beforeState.failed: если не открылась как раз та страница, на которую только что перешли,
    // сообщение остаётся — тот же переход его не сбрасывает, и повторов не будет
    // oxlint-disable-next-line react/no-did-update-set-state -- одно обновление: после него failed уже false
    if (beforeState.failed && before.resetKey !== this.props.resetKey) this.setState({ failed: false })
  }

  render() {
    if (!this.state.failed) return this.props.children
    return this.props.page ? (
      <main className="app-main">
        <div className="container narrow">
          <PageFailed />
        </div>
      </main>
    ) : (
      <PageFailed />
    )
  }
}

function PageFailed() {
  const { t } = useTranslation()
  return (
    <div className="stack">
      <ErrorText>{t('ui.pageFailed')}</ErrorText>
      <div>
        <button className="button" type="button" onClick={() => window.location.reload()}>
          {t('ui.reload')}
        </button>
      </div>
    </div>
  )
}

// На кнопке — короткое название; полное показывается подсказкой
const shortNames: Record<Language, string> = { ru: 'Рус', ky: 'Кыр' }
/** Сколько висит записка «язык не загрузился»: она лежит поверх страницы и сама уходит. */
const LANGUAGE_NOTE_MS = 10_000

export function LanguageSwitch() {
  const { t } = useTranslation()
  // Словарь выбранного языка не скачался (нет связи): говорим об этом, пока человек не нажмёт
  // снова или пока записка не уйдёт сама
  const [failed, setFailed] = useState(false)
  useEffect(() => {
    if (!failed) return
    const timer = window.setTimeout(() => setFailed(false), LANGUAGE_NOTE_MS)
    return () => window.clearTimeout(timer)
  }, [failed])
  // Выбранным показываем язык текста на странице. От запомненного выбора он отличается, только
  // когда словарь не скачался: текст тогда русский, и кнопка «Кыр» не должна выглядеть нажатой
  const shown = useLanguage()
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
          aria-pressed={shown === language}
          onClick={() => {
            // Прежняя записка к новому нажатию не относится. Ставит её только неудача: ответ на
            // более раннее нажатие (он приходит как «удачный») не должен стереть записку позднего
            setFailed(false)
            void switchLanguage(language).then((switched) => {
              if (!switched) setFailed(true)
            })
          }}
        >
          {shortNames[language]}
        </button>
      ))}
      {failed && (
        // alert, а не status: записку, которая появилась уже с текстом, программы чтения с экрана
        // надёжно произносят только в этой роли. И это отказ в ответ на нажатие — прервать уместно
        <p className="languages-note" role="alert">
          {t('languageFailed')}
        </p>
      )}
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

/**
 * Язык текста на экране (см. shownLanguage в i18n). По нему страница выбирает всё, что подбирает
 * под язык сама: тексты с сервера, даты, числа. Компонент перерисуется, когда язык сменится.
 */
export function useLanguage(): Language {
  // useTranslation подписывает компонент на смену языка
  useTranslation()
  return shownLanguage()
}

/** Словарь анкеты на языке страницы — для ключей с точками и для списков вариантов. */
export function useProfileTexts() {
  return messages(useLanguage()).profile
}

/** Дата так, как её пишут на языке страницы. */
export function useDateText() {
  const language = useLanguage()
  return (iso: string, withTime = false) => dateText(new Date(iso), language, withTime)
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

export function Empty({
  icon,
  title,
  children,
  action,
}: {
  icon: ReactNode
  title?: string
  children?: ReactNode
  /** Что человеку сделать дальше — кнопка или ссылка под текстом. */
  action?: ReactNode
}) {
  return (
    <div className="empty">
      {icon}
      {title && <h3>{title}</h3>}
      {children && <p>{children}</p>}
      {action}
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
 * Окно поверх страницы на встроенном элементе <dialog>: браузер сам запирает в нём клавиатуру
 * и закрывает по Esc.
 *
 * Фокус после закрытия возвращаем сами. Браузер делает это только в ответ на close(), а мы окно
 * не закрываем — React просто убирает его со страницы. Без возврата фокус оставался «нигде»:
 * человек с клавиатурой после «Отмена» начинал путь по странице с самого верха, а программа
 * чтения с экрана теряла место, где он был.
 */
export function Modal({ title, onClose, children }: { title: string; onClose: () => void; children: ReactNode }) {
  const dialog = useRef<HTMLDialogElement>(null)
  // Свой id у заголовка каждого окна: с одним общим id два окна сразу назывались бы одинаково
  const titleId = useId()

  // Layout-эффект, а не обычный: его «уборка» выполняется, пока окно ещё на странице. Позже
  // вызывать close() было бы поздно — браузер возвращает фокус только из открытого окна
  useLayoutEffect(() => {
    const node = dialog.current
    if (!node || node.open) return
    // У кого был фокус до окна: обычно это кнопка, которая его открыла
    const opener = document.activeElement instanceof HTMLElement ? document.activeElement : null
    // В старых браузерах и в тестах showModal может не быть — тогда окно просто открыто
    if (typeof node.showModal === 'function') node.showModal()
    else node.setAttribute('open', '')
    return () => {
      // close() снимает запрет на всё, что под окном (пока окно открыто, туда нельзя поставить
      // фокус), и там, где браузер это умеет, сам возвращает фокус
      if (typeof node.close === 'function' && node.open) node.close()
      // Кнопки могло уже не быть на странице (например, удалили то, к чему она относилась)
      if (opener?.isConnected && document.activeElement !== opener) opener.focus({ preventScroll: true })
    }
  }, [])

  return (
    <dialog
      ref={dialog}
      className="modal"
      aria-labelledby={titleId}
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
        <h2 id={titleId}>{title}</h2>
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
