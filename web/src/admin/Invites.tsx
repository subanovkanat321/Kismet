import { useCallback, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Plus, Ticket } from 'lucide-react'
import { api } from '../api'
import { ErrorText, Loading, PageHead, useDateText, useErrorText, useOnMount } from '../ui'
import InviteRequests, { type InviteRequest } from './InviteRequests'
import { CopyButton } from './parts'

interface Invite {
  code: string
  expiresAt: string
  used: boolean
}

/** Заявки на приглашение и коды приглашения: без кода на сайте не зарегистрироваться. */
export default function Invites() {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const dateText = useDateText()
  const [invites, setInvites] = useState<Invite[]>()
  const [requests, setRequests] = useState<InviteRequest[]>()
  // Время загрузки списка: по нему видно, у каких кодов срок уже вышел
  const [loadedAt, setLoadedAt] = useState(0)
  const [error, setError] = useState<string>()
  const [busy, setBusy] = useState(false)

  const load = useCallback(async () => {
    // Заявки и коды друг от друга не зависят: запрашиваем одновременно
    const [codes, asked] = await Promise.all([
      api.get<Invite[]>('/api/admin/v1/invites'),
      api.get<InviteRequest[]>('/api/admin/v1/invite-requests'),
    ])
    setInvites(codes)
    setRequests(asked)
    setLoadedAt(Date.now())
  }, [])

  useOnMount(() => void load().catch((e: unknown) => setError(errorText(e))))

  async function create() {
    setError(undefined)
    setBusy(true)
    try {
      await api.post('/api/admin/v1/invites')
      await load()
    } catch (e) {
      setError(errorText(e))
    } finally {
      setBusy(false)
    }
  }

  // Свободный код с вышедшим сроком уже не сработает — показываем его среди использованных
  const expired = (invite: Invite) => new Date(invite.expiresAt).getTime() < loadedAt
  // Код, выданный по заявке, стоит у своей заявки вместе с сообщением для человека — среди
  // свободных его не повторяем, чтобы тот же код не отдали кому-то ещё
  const promised = new Set(requests?.map((request) => request.code))
  const free = invites?.filter((invite) => !invite.used && !expired(invite) && !promised.has(invite.code)) ?? []
  const spent = invites?.filter((invite) => invite.used || expired(invite)) ?? []

  return (
    <>
      <PageHead title={t('admin.invites')} lead={t('adm.invites.lead')}>
        <button className="button primary" type="button" disabled={busy} onClick={() => void create()}>
          <Plus aria-hidden="true" />
          {t('admin.newInvite')}
        </button>
      </PageHead>
      <div className="stack loose">
        <ErrorText>{error}</ErrorText>
        {!invites && !error && <Loading />}
        {requests && <InviteRequests requests={requests} onChange={load} />}
        {invites && (
          <section className="card stack" aria-labelledby="free-title">
            <h2 className="section-title" id="free-title">
              <Ticket aria-hidden="true" />
              {t('adm.invites.free')}
              <span className="badge deep">{free.length}</span>
            </h2>
            {free.length === 0 && <p className="note">{t('adm.invites.none')}</p>}
            <ul className="codes">
              {free.map((invite) => (
                <li key={invite.code}>
                  <code>{invite.code}</code>
                  {/* Дата стоит внутри текста из словаря: по-русски «до 05.01.2027», по-киргизски
                      слово идёт после даты — «05.01.2027 чейин» */}
                  <span className="note">{t('admin.inviteUntil', { date: dateText(invite.expiresAt) })}</span>
                  <CopyButton text={invite.code} label={t('adm.invites.copyCode', { code: invite.code })} />
                </li>
              ))}
            </ul>
          </section>
        )}
        {/* Использованные коды нужны редко — список свёрнут, чтобы не заслонять свободные */}
        {spent.length > 0 && (
          <details className="card fold">
            <summary>
              {t('adm.invites.used')}
              <span className="badge">{spent.length}</span>
            </summary>
            <ul className="codes spent">
              {spent.map((invite) => (
                <li key={invite.code}>
                  <code>{invite.code}</code>
                  <small>{invite.used ? t('admin.inviteUsed') : t('adm.invites.expired')}</small>
                </li>
              ))}
            </ul>
          </details>
        )}
      </div>
    </>
  )
}
