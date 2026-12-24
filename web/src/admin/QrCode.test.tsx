import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import App from '../App'
import i18n from '../i18n'

// Код QR-кода панель подгружает отдельным куском. Здесь этот кусок «не скачался»
vi.mock('./QrCode', () => {
  throw new Error('нет связи')
})

const fetchMock = vi.fn()

function respond(status: number, body?: unknown) {
  return Promise.resolve(new Response(body === undefined ? null : JSON.stringify(body), { status }))
}

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock)
  vi.stubGlobal('scrollTo', vi.fn())
})

afterEach(async () => {
  cleanup()
  fetchMock.mockReset()
  await i18n.changeLanguage('ru')
})

test('QR-код не загрузился: второй шаг входа всё равно можно включить — ключ вводится вручную', async () => {
  fetchMock.mockImplementation((url: string, options?: RequestInit) => {
    if (url === '/api/admin/v1/auth/me') return respond(200, { id: 2, role: 'MANAGER', managesSex: 'FEMALE', totpSetupRequired: true })
    if (url === '/api/v1/auth/me') return respond(200, { id: null, role: null, mustChangePassword: false })
    if (url === '/api/admin/v1/auth/totp' && options?.method === 'POST') {
      return respond(200, { secret: 'JBSWY3DPEHPK3PXP', uri: 'otpauth://totp/Kismet%3Amanager-2?secret=JBSWY3DPEHPK3PXP&issuer=Kismet' })
    }
    return respond(200, [])
  })
  window.history.pushState({}, '', '/admin')
  render(<App />)

  fireEvent.click(await screen.findByRole('button', { name: 'Получить ключ' }))

  expect(await screen.findByText('JBSW Y3DP EHPK 3PXP')).toBeTruthy()
  // Попытка загрузить код QR закончилась: «Загрузка…» на его месте пропала
  await waitFor(() => expect(screen.queryByText('Загрузка…')).toBeNull())

  // Страница цела: ключ на экране, код можно ввести и подтвердить
  expect(screen.getByText('JBSW Y3DP EHPK 3PXP')).toBeTruthy()
  expect(screen.getByLabelText('Код из приложения')).toBeTruthy()
  expect(screen.getByRole('button', { name: 'Подтвердить' })).toBeTruthy()
  expect(screen.queryByRole('img', { name: 'QR-код с ключом' })).toBeNull()
})
