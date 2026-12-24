import { useCallback, useState, type FormEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { UserPlus, UserRound } from 'lucide-react'
import { api, type Role, type Sex } from '../api'
import { ErrorText, Field, Loading, PageHead, PasswordField, useErrorText, useOnMount } from '../ui'

interface StaffMember {
  id: number
  role: Role
  managesSex: Sex | null
  /** Почта — логин менеджера. Видит её только главный менеджер, на этой странице */
  email: string | null
  active?: boolean
}

/** Команда: кто работает в панели. Добавлять менеджеров может только главный менеджер. */
export default function Managers() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const [staff, setStaff] = useState<StaffMember[]>()
  const [email, setEmail] = useState('')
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
      await api.post('/api/admin/v1/managers', { email, password, managesSex })
      setEmail('')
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
                  {member.email && <span>{member.email}</span>}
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
          <Field
            label={t('common.email')}
            hint={t('adm.team.emailHint')}
            type="email"
            inputMode="email"
            name="managerEmail"
            autoComplete="off"
            autoCapitalize="none"
            spellCheck={false}
            maxLength={254}
            value={email}
            onChange={(e) => setEmail(e.target.value)}
            required
          />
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
