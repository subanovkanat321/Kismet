import { useTranslation } from 'react-i18next'
import { BrowserRouter, Link, Route, Routes } from 'react-router-dom'
import Admin from './admin/Admin'
import Cabinet from './pages/Cabinet'
import Candidates from './pages/Candidates'
import Inbox from './pages/Inbox'
import Pairs from './pages/Pairs'
import Reset from './pages/Reset'
import Claim from './pages/Claim'
import Home from './pages/Home'
import Login from './pages/Login'
import Photos from './pages/Photos'
import Profile from './pages/Profile'
import Quiz from './pages/Quiz'
import Register from './pages/Register'
import { SessionProvider } from './session'
import { LanguageSwitch } from './ui'

export default function App() {
  const { t } = useTranslation()
  return (
    <BrowserRouter>
      <SessionProvider>
        <main className="page">
          <header>
            <h1>
              <Link to="/">{t('appName')}</Link>
            </h1>
            <LanguageSwitch />
          </header>
          <Routes>
            <Route path="/" element={<Home />} />
            <Route path="/register" element={<Register />} />
            <Route path="/login" element={<Login />} />
            <Route path="/cabinet" element={<Cabinet />} />
            <Route path="/profile/:id" element={<Profile />} />
            <Route path="/profile/:id/test" element={<Quiz />} />
            <Route path="/profile/:id/photos" element={<Photos />} />
            <Route path="/claim/:token" element={<Claim />} />
            <Route path="/candidates" element={<Candidates />} />
            <Route path="/pairs" element={<Pairs />} />
            <Route path="/inbox" element={<Inbox />} />
            <Route path="/reset" element={<Reset />} />
            <Route path="/admin/*" element={<Admin />} />
            <Route path="*" element={<Home />} />
          </Routes>
        </main>
      </SessionProvider>
    </BrowserRouter>
  )
}
