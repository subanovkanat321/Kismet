import { lazy, type ComponentType } from 'react'

// Страницы, код которых не скачался: при следующем открытии его нужно запросить заново
const failed = new Set<() => void>()

/**
 * Страница, код которой лежит отдельным файлом и скачивается, когда она понадобилась.
 *
 * Обычный React.lazy запоминает неудачную загрузку навсегда: вернувшись в раздел, человек видел
 * бы тот же отказ, хотя связь уже есть, — помогало только обновление страницы. Здесь неудача
 * помнится, пока отказ на экране; следующее открытие раздела скачивает код заново
 * (см. renewFailedPages).
 */
export function lazyPage(load: () => Promise<{ default: ComponentType }>): ComponentType {
  const make = () =>
    lazy(() =>
      load().catch((error: unknown) => {
        failed.add(renew)
        throw error
      }),
    )
  let Page = make()
  const renew = () => {
    Page = make()
  }
  return function LazyPage() {
    return <Page />
  }
}

/**
 * Отказ показан человеку: страницы, чей код не скачался, готовы попробовать ещё раз. Зовёт
 * PageBoundary, когда поймал ошибку, — не раньше. Сразу после неудачи React сам повторяет
 * отрисовку; будь страница уже «новой», загрузка началась бы тут же и повторялась бы без
 * конца, пока нет связи.
 */
export function renewFailedPages() {
  for (const renew of failed) renew()
  failed.clear()
}
