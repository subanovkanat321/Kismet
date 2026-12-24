import { useCallback, useEffect, useState, type InputHTMLAttributes } from 'react'
import { useTranslation } from 'react-i18next'
import { ApiError } from './api'
import { waitText } from './text'
import { Field, useErrorText, useLanguage } from './ui'

// Письмо с кодом: шесть цифр, которыми человек подтверждает, что почта — его. Одинаково устроено
// в трёх местах: регистрация, забытый пароль и анкета, начатая родственником.
//
// Правила сервера (identity/internal/EmailCodes.java), о которых говорят тексты: код действует
// 15 минут, на ввод пять попыток, новое письмо на тот же адрес — не раньше чем через минуту.

/** Пауза между письмами на один адрес, секунды. Та же, что на сервере. */
const LETTER_PAUSE_SECONDS = 60

/**
 * Что сказать о письме на шаге кода: sent — только что ушло; resent — ушло ещё одно, прежний код
 * отменён; earlier — нового не было, но письмо на этот адрес уже уходило.
 */
export type LetterNotice = 'sent' | 'resent' | 'earlier'

/** «Слишком часто», и сервер сказал, сколько ждать: письмо на этот адрес уже уходило. */
function tooSoon(error: unknown): error is ApiError & { retryAfterSeconds: number } {
  return error instanceof ApiError && error.code === 'email.too_many' && error.retryAfterSeconds !== undefined
}

/**
 * Обратный отсчёт в секундах: [сколько осталось, запустить на столько-то секунд].
 * Считаем от часов, а не «минус один каждую секунду»: на вкладке в фоне браузер придерживает
 * таймеры, и такой счётчик отстал бы от настоящего времени.
 */
export function useCountdown() {
  const [until, setUntil] = useState(0)
  const [now, setNow] = useState(() => Date.now())
  const start = useCallback((seconds: number) => {
    const from = Date.now()
    setNow(from)
    setUntil(from + seconds * 1000)
  }, [])
  const running = until > now
  useEffect(() => {
    if (!running) return
    const timer = window.setInterval(() => setNow(Date.now()), 1000)
    return () => window.clearInterval(timer)
  }, [running])
  return [running ? Math.ceil((until - now) / 1000) : 0, start] as const
}

/**
 * Письмо с кодом на одной странице: первая просьба, повторная, отсчёт до следующей и сам код,
 * который человек набирает. Набранное стирается, когда уходит новое письмо: оно отменяет прежний
 * код, и цифры из старого письма уже не подойдут.
 *
 * @param send запрос, по которому сервер отправляет письмо
 * @param spent что сказать, когда писем по этому приглашению или ссылке больше не будет: сервер
 * отвечает тем же «слишком много», но без времени ожидания — ждать тут нечего
 */
export function useLetter(send: () => Promise<unknown>, spent?: string) {
  const errorText = useErrorText()
  const [left, start] = useCountdown()
  const [code, setCode] = useState('')
  const [notice, setNotice] = useState<LetterNotice>('sent')

  function explain(error: unknown): string {
    const noMoreLetters = error instanceof ApiError && error.code === 'email.too_many' && error.retryAfterSeconds === undefined
    return noMoreLetters && spent ? spent : errorText(error)
  }

  /**
   * Первая просьба. Возвращает текст ошибки или undefined — письмо есть, можно вводить код.
   *
   * «Слишком часто» с временем ожидания ошибкой не считаем: письмо на этот адрес ушло раньше
   * (человек вернулся поправить форму и отправил её снова), и код из него, скорее всего, ещё
   * действует. Человека не останавливаем — пусть вводит код из того письма (набранное остаётся
   * на месте). Но и не говорим, что письмо ушло сейчас: notice = earlier, а кнопка «Отправить ещё
   * раз» покажет, когда можно попросить новое.
   */
  async function ask(): Promise<string | undefined> {
    try {
      await send()
      start(LETTER_PAUSE_SECONDS)
      setCode('')
      setNotice('sent')
      return undefined
    } catch (e) {
      if (!tooSoon(e)) return explain(e)
      start(e.retryAfterSeconds)
      setNotice('earlier')
      return undefined
    }
  }

  /** Повторная просьба — кнопка «Отправить ещё раз». Возвращает текст ошибки или undefined. */
  async function again(): Promise<string | undefined> {
    try {
      await send()
      start(LETTER_PAUSE_SECONDS)
      setCode('')
      setNotice('resent')
      return undefined
    } catch (e) {
      if (tooSoon(e)) start(e.retryAfterSeconds)
      return explain(e)
    }
  }

  return { code, setCode, left, notice, ask, again }
}

/**
 * Поле для кода из письма. На телефоне открывает цифровую клавиатуру; autoComplete «one-time-code»
 * разрешает телефону самому предложить код из только что пришедшего письма, если он это умеет.
 */
export function CodeField(input: InputHTMLAttributes<HTMLInputElement>) {
  const { t } = useTranslation()
  return (
    <Field
      label={t('emailCode.label')}
      hint={t('emailCode.hint')}
      name="emailCode"
      className="code"
      inputMode="numeric"
      autoComplete="one-time-code"
      // Цифр шесть, но код из письма часто вставляют как «123 456» или с пробелом на конце.
      // Сервер сам отбрасывает всё, кроме цифр, поэтому поле не обрезает вставленное
      maxLength={12}
      required
      {...input}
    />
  )
}

/** «Отправить код ещё раз»: пока идёт отсчёт, кнопка не нажимается и говорит, сколько осталось. */
export function ResendButton({ left, disabled, onClick }: { left: number; disabled?: boolean; onClick: () => void }) {
  const { t } = useTranslation()
  const language = useLanguage()
  return (
    <button className="button quiet wide" type="button" disabled={disabled || left > 0} onClick={onClick}>
      {left > 0 ? t('emailCode.resendIn', { wait: waitText(left, language) }) : t('emailCode.resend')}
    </button>
  )
}
