// Название сервиса. Задаётся в одном месте на весь проект — src/main/resources/brand.yaml
// (его же читает сервер для писем); сюда его подставляет сборка (vite.config.ts).
// В текстах словаря название пишется как {{brand}} — i18n подставляет его сам.
declare const __BRAND__: string

export const BRAND: string = __BRAND__
