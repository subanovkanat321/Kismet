// Страницы кабинета одним куском кода. Посетителю главной они не нужны, поэтому браузер
// скачивает их отдельно — после входа, одним запросом (см. App.tsx).
export { default as Cabinet } from './Cabinet'
export { default as Candidates } from './Candidates'
export { default as Inbox } from './Inbox'
export { default as Pairs } from './Pairs'
export { default as Photos } from './Photos'
export { default as Profile } from './Profile'
export { default as Quiz } from './Quiz'
export { default as Settings } from './Settings'
