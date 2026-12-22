import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Check, Clock, Copy, TriangleAlert } from 'lucide-react'
import { useDateText } from '../ui'

/** Срок дела: «до 23 декабря, 16:40» или заметная метка «срок вышел» (значок и слово, не только цвет). */
export function Due({ at, overdue }: { at: string; overdue: boolean }) {
  const { t } = useTranslation()
  const dateText = useDateText()
  return overdue ? (
    <span className="badge danger">
      <TriangleAlert aria-hidden="true" />
      {t('adm.overdue')}
    </span>
  ) : (
    <span className="badge">
      <Clock aria-hidden="true" />
      {t('adm.due', { date: dateText(at, true) })}
    </span>
  )
}

/** Кнопка «Скопировать»: код приглашения, ссылку или ключ не нужно выделять мышью. */
export function CopyButton({ text, label }: { text: string; label?: string }) {
  const { t } = useTranslation()
  const [copied, setCopied] = useState(false)

  async function copy() {
    try {
      await navigator.clipboard.writeText(text)
      setCopied(true)
      window.setTimeout(() => setCopied(false), 2000)
    } catch {
      // Браузер не дал доступ к буферу обмена — текст остаётся на экране, его можно выделить
    }
  }

  return (
    <button className="button small quiet" type="button" aria-label={label} onClick={() => void copy()}>
      {copied ? <Check aria-hidden="true" /> : <Copy aria-hidden="true" />}
      <span aria-live="polite">{copied ? t('ui.copied') : t('ui.copy')}</span>
    </button>
  )
}
