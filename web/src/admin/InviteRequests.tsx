import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Phone, Send, UserRoundPlus } from 'lucide-react'
import { api, type Sex } from '../api'
import { BRAND } from '../brandName'
import { phoneText } from '../text'
import { ErrorText, useBusy, useConfirm, useDateText, useErrorText } from '../ui'
import { useAdmin } from './context'
import { CopyButton } from './parts'

/** Заявка на приглашение, как её отдаёт сервер. Менеджер видит заявки своего пола, главный — все. */
export interface InviteRequest {
  id: number
  sex: Sex
  name: string
  phone: string
  /** Код уже выдан; человек ещё не зарегистрировался (после регистрации заявка стирается). */
  invited: boolean
  createdAt: string
  code: string | null
  codeExpiresAt: string | null
  /** У этого номера уже есть аккаунт: человеку, скорее всего, нужна помощь со входом, а не код. */
  registered: boolean
}

/**
 * Заявки на приглашение в разделе «Приглашения»: новые — позвонить и выдать код или отклонить;
 * с выданным кодом — отправить человеку готовое сообщение со ссылкой.
 *
 * @param onChange заявка обработана: раздел перечитывает и заявки, и коды
 */
export default function InviteRequests({ requests, onChange }: { requests: InviteRequest[]; onChange: () => Promise<void> }) {
  const { t } = useTranslation()
  const errorText = useErrorText()
  const dateText = useDateText()
  const confirm = useConfirm()
  const { chief, refreshWork } = useAdmin()
  const [error, setError] = useState<string>()
  const [busy, run] = useBusy()

  const fresh = requests.filter((request) => !request.invited)
  const waiting = requests.filter((request) => request.invited && request.code)

  function act(action: () => Promise<unknown>) {
    void run(async () => {
      setError(undefined)
      try {
        await action()
      } catch (e) {
        setError(errorText(e))
      }
      // И после отказа сервера: «заявку уже обработали» значит, что список на экране устарел
      await onChange().catch(() => undefined)
      refreshWork()
    })
  }

  async function decline(request: InviteRequest) {
    const sure = await confirm({
      title: t('adm.requests.declineTitle'),
      text: t('adm.requests.declineText'),
      confirmLabel: t('adm.requests.decline'),
      danger: true,
    })
    if (sure) act(() => api.post(`/api/admin/v1/invite-requests/${request.id}/decline`))
  }

  /** Сообщение, которое менеджер отправляет человеку: код и ссылка, по которой код уже вписан. */
  const message = (request: InviteRequest) =>
    t('adm.requests.message', {
      name: request.name,
      brand: BRAND,
      code: request.code,
      date: request.codeExpiresAt ? dateText(request.codeExpiresAt) : '',
      // Код стоит после «#»: эту часть адреса браузер серверу не отправляет
      link: `${window.location.origin}/register#invite=${encodeURIComponent(request.code ?? '')}`,
    })

  const who = (request: InviteRequest) => (
    <strong>
      {request.name}
      {/* Главный менеджер видит заявки и мужчин, и женщин — ему пол подписываем, теми же словами, что в форме заявки */}
      {chief && <span className="note"> · {t(`inviteRequest.${request.sex}`)}</span>}
    </strong>
  )

  const phone = (request: InviteRequest) => (
    <a className="phone-link" href={`tel:${request.phone}`}>
      <Phone aria-hidden="true" />
      {phoneText(request.phone)}
    </a>
  )

  return (
    <section className="stack" aria-labelledby="requests-title">
      <h2 className="section-title" id="requests-title">
        <UserRoundPlus aria-hidden="true" />
        {t('adm.requests.title')}
        <span className="badge deep">{fresh.length}</span>
      </h2>
      <p className="note">{t('adm.requests.lead')}</p>
      <ErrorText>{error}</ErrorText>
      {fresh.length === 0 && <p className="note">{t('adm.requests.none')}</p>}
      {fresh.length > 0 && (
        <ul className="tasks">
          {fresh.map((request) => (
            <li key={request.id}>
              <span className="icon-badge deep">
                <UserRoundPlus aria-hidden="true" />
              </span>
              <div>
                {who(request)}
                <span className="task-marks">
                  {phone(request)}
                  <span>{t('adm.requests.left', { date: dateText(request.createdAt) })}</span>
                  {request.registered && <span className="badge warn">{t('adm.requests.hasAccount')}</span>}
                </span>
              </div>
              <span className="task-actions">
                <button
                  className="button small deep"
                  type="button"
                  disabled={busy}
                  onClick={() => act(() => api.post(`/api/admin/v1/invite-requests/${request.id}/invite`))}
                >
                  {t('adm.requests.invite')}
                </button>
                <button className="button small quiet" type="button" disabled={busy} onClick={() => void decline(request)}>
                  {t('adm.requests.decline')}
                </button>
              </span>
            </li>
          ))}
        </ul>
      )}

      {waiting.length > 0 && (
        <>
          <h3 className="section-title minor">
            <Send aria-hidden="true" />
            {t('adm.requests.waiting')}
          </h3>
          <p className="note">{t('adm.requests.waitingLead')}</p>
          <ul className="tasks">
            {waiting.map((request) => (
              <li key={request.id}>
                <span className="icon-badge accent">
                  <Send aria-hidden="true" />
                </span>
                <div>
                  {who(request)}
                  <span className="task-marks">
                    {phone(request)}
                    <code>{request.code}</code>
                    {request.codeExpiresAt && <span>{t('admin.inviteUntil', { date: dateText(request.codeExpiresAt) })}</span>}
                  </span>
                </div>
                <CopyButton text={message(request)} label={t('adm.requests.copyMessage', { name: request.name })} />
                <p className="task-more callout accent">
                  <span>{message(request)}</span>
                </p>
              </li>
            ))}
          </ul>
        </>
      )}
    </section>
  )
}
