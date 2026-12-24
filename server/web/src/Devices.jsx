import { useEffect, useState } from 'preact/hooks'
import { api } from './api.js'
import { when, whyNot } from './Chat.jsx'
import { t } from './i18n.js'
import { Sure, useRun, Wrong } from './Sure.jsx'

// The phones and computers signed in as member [m] (protocol v1 5.3): signing one out, and a code that lets a new phone in
// as the same member. Only the member and the leader may make one.
export function Devices({ base, m, team, stamp }) {
  const [list, setList] = useState(null)
  const [failed, setFailed] = useState('')
  const [sure, setSure] = useState(null)
  const [code, setCode] = useState(null)
  const { busy, error, run } = useRun()
  const load = () => api('GET', `${base}/members/${m.id}/devices`).then(({ data }) => { setList(data ?? []); setFailed('') }, (e) => setFailed(whyNot(e)))
  useEffect(() => void load(), [base, m.id, stamp])
  const signOut = (d) => run(async () => {
    await api('DELETE', `${base}/devices/${d.id}`)
    setSure(null)
    await load()
  })
  const issue = () => run(async () => setCode((await api('POST', `${base}/members/${m.id}/transfer-code`)).data))
  const mine = m.id === team.me
  return (
    <div class="devices">
      <Wrong>{failed}</Wrong>
      {list?.length === 0 && <p class="muted small">{t('noDevices')}</p>}
      <ul class="set">
        {list?.map((d) => (
          <li key={d.id}>
            <span class="pair">
              <span class="cut">{d.device || t('unnamedDevice')}</span>
              {/* A device that has only just come may not have been seen since. */}
              <span class="muted small">{t('lastSeen', { at: when(d.last_seen_at ?? d.created_at) })}</span>
              {sure !== d.id && <button class="link" aria-label={`${d.device}: ${t('signOutDevice')}`} onClick={() => setSure(d.id)}>{t('signOutDevice')}</button>}
            </span>
            {sure === d.id && <Sure action={t('signOutDevice')} busy={busy} onDo={() => signOut(d)} onCancel={() => setSure(null)}>{t(mine ? 'signOutMineSure' : 'signOutSure', { device: d.device || t('unnamedDevice') })}</Sure>}
          </li>
        ))}
      </ul>
      {(mine || team.me === team.leader) && !code && <button class="link" disabled={busy} onClick={issue}>{t('makeTransfer')}</button>}
      {code && (
        <div class="theirs plain">
          <p class="code">{code.code.match(/.{1,4}/g).join('-')}</p>
          <p class="small">{t('transferUntil', { at: when(code.expires_at) })}</p>
          <p class="small">{t('transferHow', { server: location.origin })}</p>
          <p class="warn small">{t(mine ? 'transferSyncFirst' : 'transferTheirs', { name: m.nickname })}</p>
        </div>
      )}
      <Wrong>{error}</Wrong>
    </div>
  )
}
