import { useEffect, useState } from 'preact/hooks'
import { api } from './api.js'
import { when, whyNot } from './Chat.jsx'
import { t } from './i18n.js'
import { Sure, useRun, Wrong } from './Sure.jsx'

const DAYS = [1, 7, 30]

// Links that let an AI tool on a computer ask about the team's data (protocol v1 18): one's own, or everyone's for the
// leader, who also says whether such a tool may give tasks.
export function AiLinks({ base, team, stamp }) {
  const [got, setGot] = useState(null)
  const [failed, setFailed] = useState('')
  const [sure, setSure] = useState(null)
  const [made, setMade] = useState(null)
  const { busy, error, run } = useRun()
  const load = () => api('GET', `${base}/ai-links`).then(({ data }) => { setGot(data); setFailed('') }, (e) => setFailed(whyNot(e)))
  useEffect(() => void load(), [base, stamp])
  const leads = team.me === team.leader
  const may = leads || !!team.access?.permissions?.create_ai_links
  const names = Object.fromEntries(team.members.map((m) => [m.id, m.nickname]))
  const end = (l) => run(async () => {
    await api('DELETE', `${base}/ai-links/${l.id}`)
    setSure(null)
    if (made?.link.id === l.id) setMade(null)
    await load()
  })
  const turn = (on) => run(async () => setGot((await api('PUT', `${base}/ai-links/write`, { on })).data))
  return (
    <div class="settings ai-links">
      <section>
        <p class="small">{t('aiLinksWhat')}</p>
        <p class="muted small">{t('aiLinksSees')}</p>
      </section>
      <Wrong>{failed}</Wrong>
      {got && (
        <section>
          <h2>{t('aiLinksHere')}</h2>
          {!got.links.length && <p class="muted small">{t('aiLinksNone')}</p>}
          <ul class="set">
            {got.links.map((l) => (
              <li key={l.id}>
                <span class="pair">
                  <span class="cut">{l.name}</span>
                  {sure !== l.id && <button class="link" aria-label={`${l.name}: ${t('aiLinkEnd')}`} onClick={() => setSure(l.id)}>{t('aiLinkEnd')}</button>}
                </span>
                <p class="muted small">
                  {[leads && (names[l.member] ?? t('leftTeam')), t(l.write && got.write ? 'aiLinkWrites' : 'aiLinkReads'), t('aiLinkUntil', { at: when(l.expires_at) }), l.last_used_at ? t('aiLinkUsed', { at: when(l.last_used_at) }) : t('aiLinkUnused')].filter(Boolean).join(' · ')}
                </p>
                {sure === l.id && <Sure action={t('aiLinkEnd')} busy={busy} onDo={() => end(l)} onCancel={() => setSure(null)}>{t('aiLinkEndSure', { name: l.name })}</Sure>}
              </li>
            ))}
          </ul>
          <Wrong>{error}</Wrong>
        </section>
      )}
      {made && <Made made={made} onDone={() => setMade(null)} />}
      {got && !made && may && !team.ws.archived_at && <Make base={base} write={got.write} onMade={(m) => { setMade(m); load() }} />}
      {got && !may && <p class="muted small">{t('aiLinksMayNot')}</p>}
      {got && leads && (
        <section>
          <h2>{t('aiWrite')}</h2>
          <label class="check"><input type="checkbox" checked={got.write} disabled={busy} onChange={(e) => turn(e.currentTarget.checked)} /><span>{t('aiWriteOn')}</span></label>
          <p class="muted small">{t('aiWriteHint')}</p>
        </section>
      )}
    </div>
  )
}

function Make({ base, write, onMade }) {
  const [name, setName] = useState('')
  const [days, setDays] = useState(7)
  const [pen, setPen] = useState(false)
  const { busy, error, run, say } = useRun((e) => (e.code === 'ai_write_off' ? t('aiWriteOffNow') : e.code === 'invalid' ? t('aiLinksFull') : whyNot(e)))
  const make = (e) => {
    e.preventDefault()
    if (!name.trim()) return say(t('aiLinkNoName'))
    run(async () => onMade((await api('POST', `${base}/ai-links`, { name: name.trim(), days, write: write && pen })).data))
  }
  return (
    <form onSubmit={make}>
      <h2>{t('aiLinkNew')}</h2>
      <label class="asked"><span>{t('aiLinkName')}</span><input value={name} maxLength={64} placeholder={t('aiLinkNameSuch')} onInput={(e) => { setName(e.currentTarget.value); say('') }} /></label>
      <label class="asked"><span>{t('aiLinkDays')}</span><select value={days} onChange={(e) => setDays(+e.currentTarget.value)}>{DAYS.map((d) => <option key={d} value={d}>{t('aiLinkDay', { n: d })}</option>)}</select></label>
      {write && <label class="check"><input type="checkbox" checked={pen} onChange={(e) => setPen(e.currentTarget.checked)} /><span>{t('aiLinkPen')}</span></label>}
      <div class="actions"><button disabled={busy}>{t('aiLinkMake')}</button></div>
      <Wrong>{error}</Wrong>
    </form>
  )
}

// The one time a link's token is shown.
function Made({ made, onDone }) {
  const [copied, setCopied] = useState('')
  const copy = (what, text) => navigator.clipboard.writeText(text).then(() => setCopied(what), () => {})
  const row = (what, text) => (
    <div class="asked" key={what}>
      <span>{t(what)}</span>
      <span class="pair">
        <input class="mono" aria-label={t(what)} readOnly value={text} onFocus={(e) => e.currentTarget.select()} />
        {navigator.clipboard && <button type="button" class="link" aria-label={`${t(what)}: ${t('copy')}`} onClick={() => copy(what, text)}>{t(copied === what ? 'copied' : 'copy')}</button>}
      </span>
    </div>
  )
  return (
    <div class="theirs plain" role="status">
      <p>{t('aiLinkHow')}</p>
      {row('aiLinkAddress', location.origin + made.path)}
      {row('aiLinkHeader', `Authorization: Bearer ${made.token}`)}
      <p class="warn small">{t('aiLinkOnce')}</p>
      <p class="muted small">{t('aiLinkCert')}</p>
      <div class="actions"><button type="button" onClick={onDone}>{t('done')}</button></div>
    </div>
  )
}
