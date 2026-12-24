import { useEffect, useState } from 'preact/hooks'
import { whyNot } from './Chat.jsx'
import { t } from './i18n.js'
import { qrSvg } from './qr.js'
import { BASE, KINDS, kindOfTeam } from './roles.js'
import { Sure, useRun, Wrong } from './Sure.jsx'

// The team itself (protocol v1 5.1 and 4.8): its name, how others join, what kind of team it is, and dissolving it. Who may
// not change a thing sees how it is.
export function TeamSettings({ ws, team, act }) {
  const may = team.me === team.leader || !!team.access?.permissions?.manage_workspace
  const set = (what) => act('PATCH', '', what)
  return (
    <div class="settings">
      {ws.archived_at && <Dissolved may={may} set={set} />}
      <Name ws={ws} may={may && !ws.archived_at} set={set} />
      {ws.invite_code && !ws.archived_at && <Invite ws={ws} act={act} />}
      <Kind ws={ws} team={team} act={act} may={may} set={set} />
      <DirectOnes ws={ws} may={may && !ws.archived_at} set={set} />
      {ws.fingerprint && (
        <section>
          <h2>{t('serverKey')}</h2>
          <p class="mono">{ws.fingerprint}</p>
          <p class="muted small">{t('serverKeyHint')}</p>
        </section>
      )}
      {may && !ws.archived_at && <Dissolve set={set} />}
    </div>
  )
}

function Name({ ws, may, set }) {
  const [name, setName] = useState(ws.name)
  const { busy, error, run, say } = useRun()
  const [saved, setSaved] = useState(false)
  // Someone else's new name comes in while nothing was typed here.
  useEffect(() => setName(ws.name), [ws.name])
  const save = async (e) => {
    e.preventDefault()
    if (!name.trim()) return say(t('teamNoName'))
    setSaved(await run(() => set({ name: name.trim() })))
  }
  return (
    <form onSubmit={save}>
      <h2 id="team-name">{t('teamName')}</h2>
      <div class="pair">
        <input aria-labelledby="team-name" value={name} maxLength={64} disabled={!may} onInput={(e) => { setName(e.currentTarget.value); say(''); setSaved(false) }} />
        {may && <button disabled={busy || name.trim() === ws.name}>{t('save')}</button>}
      </div>
      {saved && name === ws.name && <p class="muted small" role="status">{t('savedForAll')}</p>}
      <Wrong>{error}</Wrong>
    </form>
  )
}

function Invite({ ws, act }) {
  const [sure, setSure] = useState(false)
  const { busy, error, run } = useRun()
  const [copied, setCopied] = useState('')
  const copy = () => navigator.clipboard?.writeText(ws.invite_code).then(() => setCopied(ws.invite_code), () => {})
  // Only an address checked by its key takes the key along (3.4).
  const pin = location.protocol === 'https:' && ws.fingerprint ? `&pin=${encodeURIComponent(ws.fingerprint)}` : ''
  const only = /^(localhost|127\.|\[::1\])/.test(location.host)
  return (
    <section>
      <h2>{t('invite')}</h2>
      <div class="invite">
        {!only && <div class="qr" role="img" aria-label={t('inviteQr')} dangerouslySetInnerHTML={{ __html: qrSvg(`geocrew://join?server=${encodeURIComponent(location.origin)}&code=${ws.invite_code}${pin}`) }} />}
        <div>
          <p class="code">{ws.invite_code}</p>
          <p class="muted small">{t(only ? 'inviteType' : 'inviteHow')}</p>
          <p class="small">{t('serverAddress')} <b class="mono">{location.origin}</b></p>
          {only && <p class="warn small">{t('inviteLocal')}</p>}
          <div class="actions">
            {navigator.clipboard && <button class="link" onClick={copy}>{t(copied === ws.invite_code ? 'copied' : 'copyCode')}</button>}
            {!sure && <button class="link" onClick={() => setSure(true)}>{t('inviteReset')}</button>}
          </div>
        </div>
      </div>
      {sure && <Sure action={t('inviteReset')} busy={busy} onDo={() => run(() => act('POST', '/invite/reset')).then((ok) => ok && setSure(false))} onCancel={() => setSure(false)}>{t('inviteResetSure')}</Sure>}
      <Wrong>{error}</Wrong>
    </section>
  )
}

function Kind({ ws, team, act, may, set }) {
  const base = team.roles.find((r) => r.id === BASE)
  const now = kindOfTeam(base)
  const [wanted, setWanted] = useState(null)
  const { busy, error, run } = useRun((e) => (e.code === 'stale' ? t('roleStale') : whyNot(e)))
  // Everyone's role is only the leader's to change.
  const mine = team.me === team.leader && !ws.archived_at
  const change = () => run(() => act('PATCH', `/roles/${BASE}`, { permissions: { ...base.permissions, ...KINDS[wanted] }, base_version: base.version })).then((ok) => ok && setWanted(null))
  return (
    <section>
      <h2 id="team-kind">{t('teamKind')}</h2>
      <div role="radiogroup" aria-labelledby="team-kind">
        {[...Object.keys(KINDS), ...(now === 'custom' ? ['custom'] : [])].map((k) => (
          <label class="kind" key={k}>
            <input type="radio" name="kind" checked={(wanted ?? now) === k} disabled={!mine || busy} onChange={() => setWanted(k === now ? null : k)} />
            <span><b>{t(`kind_${k}`)}</b><span class="muted small">{t(`kind_${k}_is`)}</span></span>
          </label>
        ))}
      </div>
      {wanted && wanted !== now && (
        <Sure action={t('kindChange', { kind: t(`kind_${wanted}`) })} busy={busy} onDo={change} onCancel={() => setWanted(null)}>
          {t(`kind_${wanted}_sure`)}{now === 'custom' ? ` ${t('kindFromCustom')}` : ''} {t('kindLayers')}
        </Sure>
      )}
      <Wrong>{error}</Wrong>
      {(now === 'collab' || now === 'custom') && <Lease ws={ws} may={may && !ws.archived_at} set={set} />}
    </section>
  )
}

function Lease({ ws, may, set }) {
  const [days, setDays] = useState(String(ws.keep_lease_days))
  const { busy, error, run, say } = useRun()
  useEffect(() => setDays(String(ws.keep_lease_days)), [ws.keep_lease_days])
  const save = (e) => {
    e.preventDefault()
    const n = Number(days)
    if (!/^\d+$/.test(days.trim()) || n > 365) return say(t('leaseWrong'))
    run(() => set({ keep_lease_days: n }))
  }
  return (
    <form onSubmit={save}>
      <h2>{t('lease')}</h2>
      <label class="pair lease">{t('leaseDays')}<input inputMode="numeric" value={days} disabled={!may} onInput={(e) => { setDays(e.currentTarget.value); say('') }} />
        {may && <button disabled={busy || days.trim() === String(ws.keep_lease_days)}>{t('save')}</button>}
      </label>
      <p class="muted small">{ws.keep_lease_days ? t('leaseIs', { n: ws.keep_lease_days }) : t('leaseOff')}</p>
      <Wrong>{error}</Wrong>
    </form>
  )
}

function DirectOnes({ ws, may, set }) {
  const { busy, error, run } = useRun()
  // As it was just set, until the server says so too.
  const [wanted, setWanted] = useState(null)
  const change = (on) => {
    setWanted(on)
    run(() => set({ member_dms: on })).then(() => setWanted(null))
  }
  return (
    <section>
      <h2>{t('directOnes')}</h2>
      <label class="check"><input type="checkbox" checked={wanted ?? !!ws.member_dms} disabled={!may || busy} onChange={(e) => change(e.currentTarget.checked)} />{t('directAllowed')}</label>
      <p class="muted small">{t('directHint')}</p>
      <Wrong>{error}</Wrong>
    </section>
  )
}

function Dissolve({ set }) {
  const [sure, setSure] = useState(false)
  const { busy, error, run } = useRun()
  return (
    <section>
      <h2>{t('dissolve')}</h2>
      {!sure && <button class="link danger" onClick={() => setSure(true)}>{t('dissolve')}</button>}
      {sure && <Sure action={t('dissolve')} busy={busy} onDo={() => run(() => set({ archived: true }))} onCancel={() => setSure(false)}>{t('dissolveSure')}</Sure>}
      <Wrong>{error}</Wrong>
    </section>
  )
}

function Dissolved({ may, set }) {
  const { busy, error, run } = useRun()
  return (
    <div class="theirs">
      <p>{t('dissolvedIs')}</p>
      {may && <button disabled={busy} onClick={() => run(() => set({ archived: false }))}>{t('reopen')}</button>}
      {may && <p class="muted small">{t('reopenHint')}</p>}
      <Wrong>{error}</Wrong>
    </div>
  )
}
