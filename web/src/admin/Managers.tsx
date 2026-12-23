import { useCallback, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { ShieldCheck, ShieldOff, UserPlus, UserRound } from 'lucide-react'
import { api, type Role, type Sex } from '../api'
import { ErrorText, Field, Loading, PageHead, PasswordField, useErrorText, useOnMount } from '../ui'

interface StaffMember {
  id: number
  role: Role
  managesSex: Sex | null
  totpConfirmed: boolean
  active?: boolean
}

/** Команда: кто работает в панели. Добавлять менеджеров может только главный менеджер. */
export default function Managers() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [staff, setStaff] = useState<StaffMember[]>()
  const [phone, setPhone] = useState('')
  const [password, setPassword] = useState('')
  const [managesSex, setManagesSex] = useState<Sex>('FEMALE')
  const [error, setError] = useState<string>()
  const [busy, setBusy] = useState(false)

  const load = useCallback(() => api.get<StaffMember[]>('/api/admin/v1/managers').then(setStaff), [])

  useOnMount(() => void load().catch((e: unknown) => setError(errorText(e))))

  async function submit(event: FormEvent) {
    event.preventDefault()
    setError(undefined)
    setBusy(true)
    try {
      await api.post('/api/admin/v1/managers', { phone, password, managesSex })
      setPhone('')
      setPassword('')
      await load()
    } catch (e) {
      setError(errorText(e))
    } finally {
      setBusy(false)
    }
  }

  return (
    <>
      <PageHead title={t('adm.nav.team')} lead={t('adm.team.lead')} />
      <div className="panels">
        <section className="card stack">
          {!staff && !error && <Loading />}
          <ul className="rows">
            {staff?.map((member) => (
              <li key={member.id}>
                <span className="icon-badge deep">
                  <UserRound aria-hidden="true" />
                </span>
                <span>
                  <strong>{t('adm.team.number', { id: member.id })}</strong> · {t(`admin.role${member.role as 'MANAGER' | 'CHIEF_MANAGER'}`)}
                  {member.managesSex && ` · ${t('admin.managesSex')}: ${t(`admin.${member.managesSex}`)}`}
                </span>
                <small className="task-marks">
                  <span className={`badge ${member.totpConfirmed ? 'ok' : 'warn'}`}>
                    {member.totpConfirmed ? <ShieldCheck aria-hidden="true" /> : <ShieldOff aria-hidden="true" />}
                    {member.totpConfirmed ? t('admin.totpOn') : t('admin.totpOff')}
                  </span>
                  {member.active === false && <span className="badge danger">{t('adm.team.blocked')}</span>}
                </small>
              </li>
            ))}
          </ul>
        </section>

        <form className="card stack" onSubmit={(event) => void submit(event)}>
          <h2 className="section-title">
            <UserPlus aria-hidden="true" />
            {t('admin.newManager')}
          </h2>
          <Field label={t('common.phone')} type="tel" name="managerPhone" autoComplete="off" value={phone} onChange={(e) => setPhone(e.target.value)} required />
          <PasswordField
            label={t('common.password')}
            hint={t('admin.managerPasswordHint')}
            name="managerPassword"
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            autoComplete="new-password"
            minLength={10}
            maxLength={72}
            required
          />
          <fieldset className="field">
            <legend className="field-label">{t('admin.managesSex')}</legend>
            <div className="chips">
              {(['FEMALE', 'MALE'] as const).map((sex) => (
                <label key={sex} className="chip">
                  <input type="radio" name="managesSex" checked={managesSex === sex} onChange={() => setManagesSex(sex)} />
                  {t(`admin.${sex}`)}
                </label>
              ))}
            </div>
          </fieldset>
          <ErrorText>{error}</ErrorText>
          <button className="button primary" type="submit" disabled={busy}>
            {t('admin.add')}
          </button>
        </form>
      </div>
    </>
  )
}
