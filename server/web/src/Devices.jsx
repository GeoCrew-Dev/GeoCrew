import { useEffect, useRef, useState } from 'preact/hooks'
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
  // Those that were there when the code was made: one that is not among them came by it. What became of the code: 'over', or
  // that device.
  const had = useRef(null)
  const [end, setEnd] = useState(null)
  const load = () => api('GET', `${base}/members/${m.id}/devices`).then(({ data }) => {
    setList(data ?? [])
    setFailed('')
    const came = had.current && data?.find((d) => !had.current.has(d.id))
    if (!came) return
    had.current = null
    setEnd(came)
  }, (e) => setFailed(whyNot(e)))
  useEffect(() => void load(), [base, m.id, stamp])
  // Only the member's own devices are told when a code is used: whoever made it for them looks now and then.
  useEffect(() => {
    if (!code || end) return
    const timer = setInterval(() => {
      if (Date.now() < Date.parse(code.expires_at)) return load()
      had.current = null
      setEnd('over')
    }, 5e3)
    return () => clearInterval(timer)
  }, [code, end])
  const signOut = (d) => run(async () => {
    await api('DELETE', `${base}/devices/${d.id}`)
    setSure(null)
    await load()
  })
  const issue = () => run(async () => {
    const now = (await api('GET', `${base}/members/${m.id}/devices`)).data ?? []
    const made = (await api('POST', `${base}/members/${m.id}/transfer-code`)).data
    setList(now)
    had.current = new Set(now.map((d) => d.id))
    setEnd(null)
    setCode(made)
  })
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
      {(mine || team.me === team.leader) && (!code || end) && <button class="link" disabled={busy} onClick={issue}>{t(end ? 'transferAgain' : 'makeTransfer')}</button>}
      {end && <p class="small" role="status">{end === 'over' ? t('transferOver') : t('transferUsed', { device: end.device || t('unnamedDevice') })}</p>}
      {code && !end && (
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

// What happened to one's own name while the page was open (protocol v1 10.2): [news] is { device }, one that signed in as
// this member, or { by, until }, a phone change code made for them. It stays until it is answered.
export function OwnNews({ news, base, me, names, onClose }) {
  const { busy, error, run } = useRun()
  const [out, setOut] = useState(false)
  const said = out ? t('deviceOut') : news.device ? t('deviceAdded', { device: news.device.device || t('unnamedDevice') })
    : t(news.by === me ? 'codeMadeOwn' : 'codeMadeLeader', { name: names[news.by] ?? t('leader'), at: when(news.until) })
  return (
    <div class="news" role="alert">
      <span>{error || said}</span>
      {news.device && !out && <button class="link" disabled={busy} onClick={() => run(async () => { await api('DELETE', `${base}/devices/${news.device.id}`); setOut(true) })}>{t('deviceNotMine')}</button>}
      <button class="link" onClick={onClose}>{t(news.device && !out ? 'deviceMine' : 'close')}</button>
    </div>
  )
}
