import { Suspense, type ComponentType } from 'react'
import { BrowserRouter, Route, Routes, useLocation } from 'react-router-dom'
import AppLayout from './layout/app'
import { lazyPage } from './lazyPage'
import PublicLayout, { ScrollManager } from './layout/site'
import Claim from './pages/Claim'
import Help from './pages/Help'
import Home from './pages/Home'
import Invite from './pages/Invite'
import Login from './pages/Login'
import NotFound from './pages/NotFound'
import Privacy from './pages/Privacy'
import Register from './pages/Register'
import Reset from './pages/Reset'
import Rules from './pages/Rules'
import { SessionProvider } from './session'
import { ById, ConfirmProvider, Loading, PageBoundary } from './ui'

// Главная и вход грузятся сразу. Кабинет и панель менеджера — отдельными кусками кода,
// только когда человек туда попал: на телефоне с медленной связью главная открывается быстрее.
// Не скачался кусок — следующее открытие раздела запрашивает его заново (lazyPage)
type AppPages = typeof import('./pages/app')
function appPage(name: keyof AppPages) {
  return lazyPage(() => import('./pages/app').then((pages) => ({ default: pages[name] as ComponentType })))
}
const Cabinet = appPage('Cabinet')
const Candidates = appPage('Candidates')
const Inbox = appPage('Inbox')
const Pairs = appPage('Pairs')
const Photos = appPage('Photos')
const Profile = appPage('Profile')
const Quiz = appPage('Quiz')
const Settings = appPage('Settings')
const Admin = lazyPage(() => import('./admin/Admin'))

export default function App() {
  return (
    <BrowserRouter>
      <SessionProvider>
        <ConfirmProvider>
          <ScrollManager />
          <Pages />
        </ConfirmProvider>
      </SessionProvider>
    </BrowserRouter>
  )
}

/** Все страницы сайта. Ошибка на любой из них оставляет на экране сообщение, а не белый лист. */
function Pages() {
  const { pathname } = useLocation()
  return (
    // resetKey — адрес. Человек ушёл с неоткрывшейся страницы (в том числе кнопкой «Назад») —
    // сообщение убирается, и сайт рисуется снова. Именно так, а не ключом (key): ключ пересоздавал
    // бы при каждом переходе весь сайт вместе с шапкой
    <PageBoundary page resetKey={pathname}>
      <Routes>
        {/* Открытые страницы: общая шапка и подвал */}
        <Route element={<PublicLayout />}>
          <Route path="/" element={<Home />} />
          <Route path="/rules" element={<Rules />} />
          <Route path="/privacy" element={<Privacy />} />
          <Route path="/help" element={<Help />} />
          <Route path="/login" element={<Login />} />
          <Route path="/register" element={<Register />} />
          <Route path="/invite" element={<Invite />} />
          <Route path="/reset" element={<Reset />} />
          <Route path="/claim/:token" element={<Claim />} />
          <Route path="*" element={<NotFound />} />
        </Route>
        {/* Кабинет: только для вошедших, с разделами */}
        <Route element={<AppLayout />}>
          <Route path="/cabinet" element={<Cabinet />} />
          <Route path="/settings" element={<Settings />} />
          <Route path="/profile/:id" element={<ById page={Profile} />} />
          <Route path="/profile/:id/test" element={<ById page={Quiz} />} />
          <Route path="/profile/:id/photos" element={<ById page={Photos} />} />
          <Route path="/candidates" element={<Candidates />} />
          <Route path="/pairs" element={<Pairs />} />
          <Route path="/inbox" element={<Inbox />} />
        </Route>
        {/* Панель менеджера. Позже переедет на отдельный адрес (admin.…) */}
        <Route
          path="/admin/*"
          element={
            <Suspense fallback={<Loading />}>
              <Admin />
            </Suspense>
          }
        />
      </Routes>
    </PageBoundary>
  )
}
