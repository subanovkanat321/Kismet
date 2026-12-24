import { lazy, Suspense, type ComponentType } from 'react'
import { BrowserRouter, Route, Routes } from 'react-router-dom'
import AppLayout from './layout/app'
import PublicLayout, { ScrollManager } from './layout/site'
import Claim from './pages/Claim'
import Home from './pages/Home'
import Login from './pages/Login'
import NotFound from './pages/NotFound'
import Register from './pages/Register'
import Reset from './pages/Reset'
import Rules from './pages/Rules'
import { SessionProvider } from './session'
import { ById, ConfirmProvider, Loading, PageBoundary } from './ui'

// Главная и вход грузятся сразу. Кабинет и панель менеджера — отдельными кусками кода,
// только когда человек туда попал: на телефоне с медленной связью главная открывается быстрее.
type AppPages = typeof import('./pages/app')
function appPage(name: keyof AppPages) {
  return lazy(() => import('./pages/app').then((pages) => ({ default: pages[name] as ComponentType })))
}
const Cabinet = appPage('Cabinet')
const Candidates = appPage('Candidates')
const Inbox = appPage('Inbox')
const Pairs = appPage('Pairs')
const Photos = appPage('Photos')
const Profile = appPage('Profile')
const Quiz = appPage('Quiz')
const Settings = appPage('Settings')
const Admin = lazy(() => import('./admin/Admin'))

export default function App() {
  return (
    <BrowserRouter>
      <SessionProvider>
        <ConfirmProvider>
          <ScrollManager />
          {/* Ошибка на любой странице оставляет на экране сообщение, а не белый лист */}
          <PageBoundary page>
            <Routes>
              {/* Открытые страницы: общая шапка и подвал */}
              <Route element={<PublicLayout />}>
                <Route path="/" element={<Home />} />
                <Route path="/rules" element={<Rules />} />
                <Route path="/login" element={<Login />} />
                <Route path="/register" element={<Register />} />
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
        </ConfirmProvider>
      </SessionProvider>
    </BrowserRouter>
  )
}
