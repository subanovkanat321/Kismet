import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { api, type AdminMe, type Role, type Sex } from '../api'
import { ErrorText, Field, useErrorText, useOnMount } from '../ui'
import PairTasks from './PairTasks'
import Reports from './Reports'
import Reviews from './Reviews'
import Tools from './Tools'

// Панель менеджера. Позже переедет на отдельный адрес (admin.…); пока живёт по пути /admin.

export default function Admin() {
  const { t } = useTranslation()
  const [me, setMe] = useState<AdminMe | null>(null)

  const refresh = useCallback(async () => {
    try {
      setMe(await api.get<AdminMe>('/api/admin/v1/auth/me'))
    } catch {
      setMe({ id: null, role: null, managesSex: null, totpSetupRequired: false })
    }
  }, [])

  useEffect(() => {
    void refresh()
  }, [refresh])

  if (!me) return <p>{t('common.loading')}</p>
  if (!me.role) return <AdminLogin onDone={setMe} />
  if (me.totpSetupRequired) return <TotpSetup onDone={() => void refresh()} />

  return (
    <>
      <h2>{t('admin.title')}</h2>
      <p className="note">
        {t(`admin.role${me.role as 'MANAGER' | 'CHIEF_MANAGER'}`)}
        {me.managesSex && ` · ${t('admin.managesSex')}: ${t(`admin.${me.managesSex}`)}`}
      </p>
      <Reviews chief={me.role === 'CHIEF_MANAGER'} />
      <PairTasks chief={me.role === 'CHIEF_MANAGER'} />
      <Reports chief={me.role === 'CHIEF_MANAGER'} />
      <Tools />
      <Invites />
      {me.role === 'CHIEF_MANAGER' && <Managers />}
      <button
        className="button"
        type="button"
        onClick={() => void api.post('/api/v1/auth/logout').then(() => void refresh())}
      >
        {t('common.logout')}
      </button>
    </>
  )
}

function AdminLogin({ onDone }: { onDone: (me: AdminMe) => void }) {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [phone, setPhone] = useState('')
  const [password, setPassword] = useState('')
  const [code, setCode] = useState('')
  const [error, setError] = useState<string>()

  async function submit(event: FormEvent) {
    event.preventDefault()
    setError(undefined)
    try {
      onDone(await api.post<AdminMe>('/api/admin/v1/auth/login', { phone, password, code }))
    } catch (e) {
      setError(errorText(e))
    }
  }

  return (
    <form onSubmit={submit}>
      <h2>{t('admin.loginTitle')}</h2>
      <Field label={t('common.phone')} type="tel" value={phone} onChange={(e) => setPhone(e.target.value)} required />
      <Field
        label={t('common.password')}
        type="password"
        value={password}
        onChange={(e) => setPassword(e.target.value)}
        autoComplete="current-password"
        required
      />
      <Field
        label={t('admin.code')}
        hint={t('admin.codeHint')}
        inputMode="numeric"
        autoComplete="one-time-code"
        value={code}
        onChange={(e) => setCode(e.target.value)}
      />
      <ErrorText>{error}</ErrorText>
      <button className="button primary" type="submit">
        {t('login.submit')}
      </button>
    </form>
  )
}

function TotpSetup({ onDone }: { onDone: () => void }) {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [secret, setSecret] = useState<string>()
  const [code, setCode] = useState('')
  const [error, setError] = useState<string>()
  const [done, setDone] = useState(false)

  async function start() {
    setError(undefined)
    try {
      setSecret((await api.post<{ secret: string }>('/api/admin/v1/auth/totp')).secret)
    } catch (e) {
      setError(errorText(e))
    }
  }

  async function confirm(event: FormEvent) {
    event.preventDefault()
    setError(undefined)
    try {
      await api.post('/api/admin/v1/auth/totp/confirm', { code })
      setDone(true)
    } catch (e) {
      setError(errorText(e))
    }
  }

  if (done) {
    return (
      <>
        <p className="ok">{t('admin.setupDone')}</p>
        <button className="button primary" type="button" onClick={onDone}>
          {t('login.submit')}
        </button>
      </>
    )
  }

  return (
    <form onSubmit={confirm}>
      <h2>{t('admin.setupTitle')}</h2>
      <p>{t('admin.setupLead')}</p>
      {!secret && (
        <button className="button primary" type="button" onClick={() => void start()}>
          {t('admin.setupStart')}
        </button>
      )}
      {secret && (
        <>
          <p>
            {t('admin.setupKey')}: <code>{secret}</code>
          </p>
          <Field
            label={t('admin.code')}
            inputMode="numeric"
            value={code}
            onChange={(e) => setCode(e.target.value)}
            required
          />
          <button className="button primary" type="submit">
            {t('admin.setupConfirm')}
          </button>
        </>
      )}
      <ErrorText>{error}</ErrorText>
    </form>
  )
}

interface Invite {
  code: string
  expiresAt: string
  used: boolean
}

function Invites() {
  const { t, i18n } = useTranslation()
  const errorText = useErrorText()
  const [invites, setInvites] = useState<Invite[]>([])
  const [error, setError] = useState<string>()

  const load = useCallback(() => api.get<Invite[]>('/api/admin/v1/invites').then(setInvites), [])

  useOnMount(() => void load().catch((e: unknown) => setError(errorText(e))))

  async function create() {
    setError(undefined)
    try {
      await api.post('/api/admin/v1/invites')
      await load()
    } catch (e) {
      setError(errorText(e))
    }
  }

  return (
    <section>
      <h3>{t('admin.invites')}</h3>
      <button className="button primary" type="button" onClick={() => void create()}>
        {t('admin.newInvite')}
      </button>
      <ErrorText>{error}</ErrorText>
      <ul className="list">
        {invites.map((invite) => (
          <li key={invite.code}>
            <code>{invite.code}</code> · {invite.used ? t('admin.inviteUsed') : t('admin.inviteFree')} ·{' '}
            {t('admin.inviteUntil')} {new Date(invite.expiresAt).toLocaleDateString(i18n.language)}
          </li>
        ))}
      </ul>
    </section>
  )
}

interface StaffMember {
  id: number
  role: Role
  managesSex: Sex | null
  totpConfirmed: boolean
}

function Managers() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [staff, setStaff] = useState<StaffMember[]>([])
  const [phone, setPhone] = useState('')
  const [password, setPassword] = useState('')
  const [managesSex, setManagesSex] = useState<Sex>('FEMALE')
  const [error, setError] = useState<string>()

  const load = useCallback(() => api.get<StaffMember[]>('/api/admin/v1/managers').then(setStaff), [])

  useOnMount(() => void load().catch((e: unknown) => setError(errorText(e))))

  async function submit(event: FormEvent) {
    event.preventDefault()
    setError(undefined)
    try {
      await api.post('/api/admin/v1/managers', { phone, password, managesSex })
      setPhone('')
      setPassword('')
      await load()
    } catch (e) {
      setError(errorText(e))
    }
  }

  return (
    <section>
      <h3>{t('admin.managers')}</h3>
      <ul className="list">
        {staff.map((member) => (
          <li key={member.id}>
            №{member.id} · {t(`admin.role${member.role as 'MANAGER' | 'CHIEF_MANAGER'}`)}
            {member.managesSex && ` · ${t('admin.managesSex')}: ${t(`admin.${member.managesSex}`)}`} ·{' '}
            {member.totpConfirmed ? t('admin.totpOn') : t('admin.totpOff')}
          </li>
        ))}
      </ul>
      <form onSubmit={submit}>
        <h4>{t('admin.newManager')}</h4>
        <Field label={t('common.phone')} type="tel" value={phone} onChange={(e) => setPhone(e.target.value)} required />
        <Field
          label={t('common.password')}
          hint={t('admin.managerPasswordHint')}
          type="password"
          value={password}
          onChange={(e) => setPassword(e.target.value)}
          autoComplete="new-password"
          minLength={10}
          required
        />
        <label className="field">
          <span>{t('admin.managesSex')}</span>
          <select value={managesSex} onChange={(e) => setManagesSex(e.target.value as Sex)}>
            <option value="FEMALE">{t('admin.FEMALE')}</option>
            <option value="MALE">{t('admin.MALE')}</option>
          </select>
        </label>
        <ErrorText>{error}</ErrorText>
        <button className="button" type="submit">
          {t('admin.add')}
        </button>
      </form>
    </section>
  )
}
