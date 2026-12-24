import { useEffect, useState } from 'preact/hooks'
import { newId, whyNot } from './Chat.jsx'
import { t } from './i18n.js'
import { BASE, byRank } from './roles.js'
import { Sure, useRun, Wrong } from './Sure.jsx'

// Which of 'all', 'some' or 'leader' a channel's list of roles is (protocol v1 11.1).
export const manner = (roles) => (!roles || roles.includes(BASE) ? 'all' : roles.length ? 'some' : 'leader')

// Making a channel, or changing [channel]: its name, who can read it, who can write in it. Not for direct messages.
export function ChannelForm({ chat, channel, onDone, onGone, onClose }) {
  const [was, setWas] = useState(channel)
  // Sent again after an answer that was lost, it is the same channel.
  const [id] = useState(() => channel?.id ?? newId())
  const [draft, setDraft] = useState(() => draftOf(channel))
  const [roles, setRoles] = useState(null)
  const [sure, setSure] = useState(false)
  const { busy, error, run, say } = useRun((e) => {
    if (e.code === 'name_taken') return t('channelTaken')
    if (e.code !== 'stale') return whyNot(e)
    // What someone else made of it takes the place of what was written here: it is looked at before anything goes.
    setWas(e.data.channel)
    setDraft(draftOf(e.data.channel))
    return t('channelStale')
  })
  useEffect(() => void chat.roles().then((all) => setRoles(byRank(all).filter((r) => r.id !== BASE)), (e) => say(whyNot(e))), [])
  const lobby = channel?.id === 'lobby'
  const set = (what) => { setDraft({ ...draft, ...what }); say('') }
  const listOf = (way, some) => (way === 'all' ? null : way === 'leader' ? [] : some)
  const save = (e) => {
    e.preventDefault()
    if (!draft.name.trim()) return say(t('channelNoName'))
    if (!lobby && ((draft.sees === 'some' && !draft.seers.length) || (draft.talks === 'some' && !draft.talkers.length))) return say(t('channelPick'))
    run(async () => {
      const who = lobby ? {} : { view_roles: listOf(draft.sees, draft.seers), send_roles: listOf(draft.talks, draft.talkers) }
      const made = await chat.putChannel(was, { ...(was ? { base_version: was.version } : { id }), name: was && draft.name === shownName(was) ? was.name : draft.name.trim(), ...who })
      onDone(made?.id ?? id)
    })
  }
  return (
    <form class="giving" onSubmit={save}>
      <b>{t(was ? 'channelSettings' : 'newChannel')}</b>
      <label>{t('channelName')}<input value={draft.name} maxLength={32} placeholder={t('channelExample')} onInput={(e) => set({ name: e.currentTarget.value })} /></label>
      {lobby ? <p class="muted small">{t('channelLobby')}</p> : (
        <>
          <Who legend={t('channelWhoSees')} name="sees" ways={[['all', 'channelAll'], ['some', 'channelSome'], ...(draft.sees === 'leader' ? [['leader', 'channelLeader']] : [])]}
            way={draft.sees} some={draft.seers} roles={roles} onWay={(sees) => set({ sees })} onSome={(seers) => set({ seers })} />
          <Who legend={t('channelWhoTalks')} name="talks" ways={[['all', 'channelSeers'], ['some', 'channelSome'], ['leader', 'channelLeader']]}
            way={draft.talks} some={draft.talkers} roles={roles} onWay={(talks) => set({ talks })} onSome={(talkers) => set({ talkers })} />
          <p class="muted small">{t('channelLeaderToo')}</p>
        </>
      )}
      <Wrong>{error}</Wrong>
      {!sure && (
        <div class="actions">
          <button disabled={busy}>{t('save')}</button>
          <button type="button" class="link" onClick={onClose}>{t('cancel')}</button>
          {was && !lobby && <button type="button" class="link danger" onClick={() => setSure(true)}>{t('deleteChannel')}</button>}
        </div>
      )}
      {sure && <Sure action={t('deleteChannel')} busy={busy} onDo={() => run(() => chat.dropChannel(was.id)).then((ok) => ok && onGone())} onCancel={() => setSure(false)}>{t('deleteChannelSure', { name: shownName(was) })}</Sure>}
    </form>
  )
}

// The lobby is called by the server's own name until someone gives it another.
const shownName = (c) => (c.id === 'lobby' && c.name === '大厅' ? t('lobby') : c.name)
const picked = (roles) => (roles ?? []).filter((r) => r !== BASE)

function draftOf(c) {
  return { name: c ? shownName(c) : '', sees: manner(c?.view_roles), seers: picked(c?.view_roles), talks: manner(c?.send_roles), talkers: picked(c?.send_roles) }
}

function Who({ legend, name, ways, way, some, roles, onWay, onSome }) {
  return (
    <fieldset>
      <legend>{legend}</legend>
      {ways.map(([w, word]) => <label class="check" key={w}><input type="radio" name={name} checked={way === w} onChange={() => onWay(w)} />{t(word)}</label>)}
      {way === 'some' && roles && (roles.length ? (
        <div class="chips" role="group" aria-label={legend}>
          {roles.map((r) => {
            const on = some.includes(r.id)
            return <button type="button" key={r.id} class={`chip${on ? ' on' : ''}`} aria-pressed={on} onClick={() => onSome(on ? some.filter((x) => x !== r.id) : [...some, r.id])}>{r.name}</button>
          })}
        </div>
      ) : <p class="warn small">{t('channelNoRoles')}</p>)}
    </fieldset>
  )
}
