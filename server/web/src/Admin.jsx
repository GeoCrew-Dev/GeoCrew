import { useCallback, useEffect, useState } from 'preact/hooks'
import { api } from './api.js'
import { when, whyNot } from './Chat.jsx'
import { t, tOr } from './i18n.js'
import { AiLinks } from './AiLinks.jsx'
import { Devices } from './Devices.jsx'
import { LayerAccess } from './LayerAccess.jsx'
import { said } from './log.js'
import { BASE, byRank, GROUPS, levelOf, mayGrant, mayMember, mayRole, rankOf } from './roles.js'
import { TeamSettings } from './TeamSettings.jsx'

// Who is in the team and what they may do (protocol v1 5), over the map. [stamp] changes when the server says that
// members or roles did.
export function Admin({ ws, me, access, names, layers, workspace, stamp, onClose }) {
  const base = `/api/v1/workspaces/${ws}`
  const [got, setGot] = useState(null)
  const [tab, setTab] = useState('members')
  const [error, setError] = useState('')
  const load = useCallback(async () => {
    try {
      const [w, members, roles] = await Promise.all(['', '/members', '/roles'].map((p) => api('GET', base + p)))
      setGot({ ws: w.data, leader: w.data.leader, members: members.data, roles: roles.data })
      setError('')
    } catch (e) {
      setError(whyNot(e))
    }
  }, [ws])
  useEffect(() => void load(), [load, stamp, access, workspace])
  const team = got && { ...got, me, access }
  // Does something and shows what the team is like after it; a failure is said beside what was asked for.
  const act = async (method, path, body) => {
    const { data } = await api(method, base + path, body)
    await load()
    return data
  }
  return (
    <section class="stats admin" aria-label={t('manage')}>
      <div class="card-head">
        <strong>{t('manage')}</strong>
        <button class="link" onClick={onClose}>{t('close')}</button>
      </div>
      <div class="chips" role="group" aria-label={t('manage')}>
        {['members', 'roles', 'layerAccess', 'teamSettings', 'aiLinks', ...(team?.leader === me ? ['actionLog'] : [])].map((k) => <button key={k} class={`chip${tab === k ? ' on' : ''}`} aria-pressed={tab === k} onClick={() => setTab(k)}>{t(k)}</button>)}
      </div>
      {error && <p class="warn" role="alert">{error}</p>}
      {!team && !error && <p class="muted">{t('loading')}</p>}
      {team && tab === 'members' && <Members {...{ base, team, act, stamp }} />}
      {team && tab === 'roles' && <Roles team={team} act={act} />}
      {team && tab === 'layerAccess' && <LayerAccess {...{ base, team, layers, act, stamp }} />}
      {team && tab === 'teamSettings' && <TeamSettings ws={team.ws} team={team} act={act} />}
      {team && tab === 'aiLinks' && <AiLinks {...{ base, team, stamp }} />}
      {team?.leader === me && tab === 'actionLog' && <Log {...{ base, names, layers, stamp }} roles={team.roles} />}
    </section>
  )
}

const roleName = (r) => (r.id === BASE ? t('baseRole') : r.name)

function Members({ base, team, act, stamp }) {
  const sorted = [...team.members].sort((a, b) => rankOf(team, b.id) - rankOf(team, a.id) || a.nickname.localeCompare(b.nickname))
  return <ul class="people">{sorted.map((m) => <Member key={m.id} {...{ m, base, team, act, stamp }} />)}</ul>
}

function Member({ m, base, team, act, stamp }) {
  const [devices, setDevices] = useState(false)
  // What is asked about before it is done: 'remove' or 'lead'.
  const [sure, setSure] = useState(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const roles = byRank(team.roles).filter((r) => r.id !== BASE)
  const may = mayMember(team, m.id)
  const run = (promise) => {
    setBusy(true)
    setError('')
    promise.then(() => setSure(null), (e) => setError(whyNot(e))).finally(() => setBusy(false))
  }
  // The whole list goes: read again first, so that what someone else has just given stays.
  const give = async (role, on) => {
    const now = (await api('GET', `${base}/members`)).data.find((x) => x.id === m.id)?.roles ?? m.roles
    return act('PATCH', `/members/${m.id}`, { roles: on ? [...new Set([...now, role.id])] : now.filter((x) => x !== role.id) })
  }
  const mine = m.roles.map((id) => roles.find((r) => r.id === id)).filter(Boolean)
  return (
    <li>
      <p class="pair">
        <b>{m.nickname}{m.id === team.me ? ` (${t('me')})` : ''}</b>
        {m.id === team.leader && <span class="tag">{t('leader')}</span>}
        {!may && mine.map((r) => <span class="tag" key={r.id}>{r.name}</span>)}
      </p>
      {may && roles.length > 0 && (
        <div class="chips" role="group" aria-label={t('rolesOf', { name: m.nickname })}>
          {roles.map((r) => {
            const on = m.roles.includes(r.id)
            return <button key={r.id} class={`chip${on ? ' on' : ''}`} aria-pressed={on} disabled={busy || !mayRole(team, r, 'manage_members')} onClick={() => run(give(r, !on))}>{r.name}</button>
          })}
        </div>
      )}
      {(may || m.id === team.me) && !sure && (
        <div class="actions">
          <button class="link" aria-expanded={devices} onClick={() => setDevices(!devices)}>{t('devices')}</button>
          {may && team.me === team.leader && <button class="link" onClick={() => setSure('lead')}>{t('makeLeader')}</button>}
          {may && <button class="link" onClick={() => setSure('remove')}>{t('removeMember')}</button>}
        </div>
      )}
      {devices && <Devices {...{ base, m, team, stamp }} />}
      {sure && (
        <div class="theirs">
          <p>{t(sure === 'lead' ? 'makeLeaderSure' : 'removeMemberSure', { name: m.nickname })}</p>
          <div class="actions">
            <button disabled={busy} onClick={() => run(sure === 'lead' ? act('POST', '/leader', { member: m.id }) : act('DELETE', `/members/${m.id}`))}>{t(sure === 'lead' ? 'makeLeader' : 'removeMember')}</button>
            <button class="link" onClick={() => setSure(null)}>{t('cancel')}</button>
          </div>
        </div>
      )}
      {error && <p class="warn small" role="alert">{error}</p>}
    </li>
  )
}

function Roles({ team, act }) {
  const [open, setOpen] = useState(null)
  const role = open === 'new' ? { id: null, name: '', position: 1, permissions: {}, version: 0 } : team.roles.find((r) => r.id === open)
  if (role) return <Role key={open} {...{ role, team, act }} onClose={() => setOpen(null)} />
  const mayNew = team.me === team.leader || (team.access?.permissions?.manage_roles && rankOf(team, team.me) > 1)
  const held = (r) => team.members.filter((m) => m.roles.includes(r.id)).length
  return (
    <>
      <p class="muted">{t('rolesHint')}</p>
      <ul class="people">
        {byRank(team.roles).map((r) => (
          <li key={r.id} class="pair">
            <b>{roleName(r)}</b>
            {r.id !== BASE && <span class="muted small">{t('peopleHave', { n: held(r) })}</span>}
            <button class="link" onClick={() => setOpen(r.id)}>{t(mayRole(team, r) ? 'change' : 'look')}</button>
          </li>
        ))}
      </ul>
      {mayNew && <button onClick={() => setOpen('new')}>{t('newRole')}</button>}
    </>
  )
}

// One role: what it is called, how high it stands, and every permission with what it lets someone do.
function Role({ role: opened, team, act, onClose }) {
  // As it was when it was opened: what someone else changes meanwhile is told of when saving, not written over.
  const [role] = useState(opened)
  const isNew = !role.id
  const may = isNew || mayRole(team, role)
  const top = rankOf(team, team.me)
  const [name, setName] = useState(role.name)
  const [position, setPosition] = useState(role.position)
  const [perms, setPerms] = useState(role.permissions)
  const [sure, setSure] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const shown = { ...role, permissions: perms }
  const run = async (what) => {
    setBusy(true)
    setError('')
    try {
      await what()
      onClose()
    } catch (e) {
      setBusy(false)
      setError(e.code === 'stale' ? t('roleStale') : whyNot(e))
    }
  }
  const save = (e) => {
    e.preventDefault()
    if (role.id !== BASE && !name.trim()) return setError(t('roleNoName'))
    const place = Number(position)
    if (role.id !== BASE && !(Number.isInteger(place) && place >= 1 && place < top)) return setError(top === Infinity ? t('rolePlaceWrong') : t('rolePlaceBelow', { n: top - 1 }))
    run(() => {
      if (isNew) return act('POST', '/roles', { name: name.trim(), position: place, permissions: perms })
      const more = role.id === BASE ? {} : { name: name.trim(), position: place }
      return act('PATCH', `/roles/${role.id}`, { ...more, permissions: perms, base_version: role.version })
    })
  }
  return (
    <form class="giving role" onSubmit={save}>
      <div class="pair"><button type="button" class="link" onClick={onClose}>{t('back')}</button><b>{isNew ? t('newRole') : roleName(role)}</b></div>
      {role.id === BASE ? <p class="muted">{t(may ? 'baseRoleHint' : 'baseRoleLeader')}</p> : (
        <>
          <label>{t('roleName')}<input value={name} maxLength={32} disabled={!may} placeholder={t('roleExample')} onInput={(e) => { setName(e.currentTarget.value); setError('') }} /></label>
          <label>{t('rolePlace')}<input type="number" min={1} step={1} value={position} disabled={!may} onInput={(e) => { setPosition(e.currentTarget.value); setError('') }} /></label>
          <p class="muted small">{t('rolePlaceHint')}</p>
        </>
      )}
      {GROUPS.map(([group, list]) => (
        <fieldset key={group}>
          <legend>{t(group)}</legend>
          {Object.entries(list).map(([perm, levels]) => {
            const level = levelOf(shown, perm)
            const can = (l) => may && mayGrant(team, isNew ? { ...role, position: 0, id: 'new' } : role, perm, l)
            const set = (l) => setPerms({ ...perms, [perm]: l })
            return (
              <div class="perm" key={perm}>
                {levels[0] === false ? (
                  <label class="check"><input type="checkbox" checked={level} disabled={!can(!level)} onChange={(e) => set(e.currentTarget.checked)} /><span>{t(`perm_${perm}`)}</span></label>
                ) : (
                  <label class="pair"><span>{t(`perm_${perm}`)}</span>
                    <select aria-label={t(`perm_${perm}`)} value={level} disabled={!levels.some((l) => l !== level && can(l))} onChange={(e) => set(e.currentTarget.value)}>
                      {levels.map((l) => <option key={l} value={l} disabled={l !== level && !can(l)}>{tOr(`level_${perm}_${l}`, `level_${l}`)}</option>)}
                    </select>
                  </label>
                )}
                <p class="muted small">{t(`why_${perm}`)}</p>
              </div>
            )
          })}
        </fieldset>
      ))}
      {error && <p class="warn" role="alert">{error}</p>}
      {may && !sure && (
        <div class="actions">
          <button disabled={busy}>{t('save')}</button>
          {!isNew && role.id !== BASE && <button type="button" class="link" onClick={() => setSure(true)}>{t('deleteRole')}</button>}
        </div>
      )}
      {sure && (
        <div class="theirs">
          <p>{t('deleteRoleSure', { name: role.name })}</p>
          <div class="actions">
            <button type="button" disabled={busy} onClick={() => run(() => act('DELETE', `/roles/${role.id}`))}>{t('deleteRole')}</button>
            <button type="button" class="link" onClick={() => setSure(false)}>{t('cancel')}</button>
          </div>
        </div>
      )}
    </form>
  )
}

const PAGE = 100

// Who changed what, the latest first.
function Log({ base, names, layers, roles, stamp }) {
  const [entries, setEntries] = useState(null)
  const [more, setMore] = useState(false)
  const [error, setError] = useState('')
  const read = (before) => api('GET', `${base}/audit?limit=${PAGE}${before ? `&before=${before}` : ''}`).then(({ data }) => {
    setEntries((known) => (before ? [...known, ...data] : data))
    setMore(data.length === PAGE)
    setError('')
  }).catch((e) => setError(whyNot(e)))
  useEffect(() => void read(), [base, stamp])
  return (
    <>
      <p class="muted">{t('logHint')}</p>
      {error && <p class="warn" role="alert">{error}</p>}
      {entries?.length === 0 && <p class="muted">{t('logEmpty')}</p>}
      <ul class="people log">
        {entries?.map((e) => <li key={e.id}><span class="muted small">{when(e.at)}</span> {said(e, { names, roles, layers, entries })}</li>)}
      </ul>
      {more && <button class="link" onClick={() => read(entries.at(-1).id)}>{t('older')}</button>}
    </>
  )
}
