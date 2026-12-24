import { Fragment } from 'preact'
import { useEffect, useRef, useState } from 'preact/hooks'
import { api } from './api.js'
import { follow, members, pull } from './data.js'
import { t } from './i18n.js'
import { colorOf, FRESH_MS, MapView } from './MapView.jsx'
import { crsName, drawable, offEarth } from './places.js'
import { countOf, emptyTeam, layersOf, rowsOf } from './team.js'

// The console, read-only (ADR 0020 stage 2): the team's layers on a map, each layer's table, who is online and
// where teammates are, kept up to date over the realtime channel.
export function Console({ session, onSignedOut }) {
  const ws = session.workspace
  const team = useRef(emptyTeam())
  const [version, setVersion] = useState(0)
  const [names, setNames] = useState({})
  const [online, setOnline] = useState([])
  const [positions, setPositions] = useState({})
  const [visible, setVisible] = useState({})
  const [fresh, setFresh] = useState({})
  const [table, setTable] = useState(null)
  const [focus, setFocus] = useState(null)
  const [picked, setPicked] = useState(null)
  const [workspace, setWorkspace] = useState(null)
  const [note, setNote] = useState('')

  useEffect(() => {
    let pulling = null
    let again = false
    // Pulls one at a time; a reminder during a pull makes one more after it.
    const update = (live) => {
      if (pulling) {
        again = true
        return
      }
      pulling = pull(ws, team.current)
        .then((came) => {
          setNote('')
          if (live && came.length) {
            const until = Date.now() + FRESH_MS
            setFresh((f) => Object.assign({ ...f }, ...came.map((id) => ({ [id]: until }))))
            setTimeout(() => setVersion((v) => v + 1), FRESH_MS + 100)
          }
          setVersion((v) => v + 1)
        })
        .catch((e) => {
          if (e.status === 401) onSignedOut()
          else setNote(t('offline'))
        })
        .finally(() => {
          pulling = null
          if (again) {
            again = false
            update(live)
          }
        })
    }
    api('GET', `/api/v1/workspaces/${ws}`).then(({ data }) => setWorkspace(data)).catch(() => {})
    members(ws).then(setNames).catch(() => {})
    update(false)
    const stop = follow(ws, (m) => {
      switch (m.type) {
        case 'hello':
          setOnline(m.online || [])
          setPositions(Object.fromEntries((m.positions || []).filter((p) => p.member !== m.member).map((p) => [p.member, p])))
          update(true)
          break
        case 'changes':
          update(true)
          break
        case 'access_changed':
          // What this member sees changed: rows of layers no longer theirs never come as gone (protocol 10.4),
          // so the console starts over from nothing.
          team.current = emptyTeam()
          setVersion((v) => v + 1)
          update(false)
          break
        case 'members_changed':
          members(ws).then(setNames).catch(() => {})
          break
        case 'presence':
          setOnline((o) => (m.online ? [...new Set([...o, m.member])] : o.filter((x) => x !== m.member)))
          break
        case 'position':
          if (m.member !== session.member) setPositions((p) => ({ ...p, [m.member]: m }))
          break
        case 'position_stop':
          setPositions((p) => {
            const { [m.member]: _, ...rest } = p
            return rest
          })
          break
        case 'workspace_changed':
          api('GET', `/api/v1/workspaces/${ws}`).then(({ data }) => setWorkspace(data)).catch(() => {})
          break
        case 'gone':
          onSignedOut()
          break
      }
    })
    return stop
  }, [ws])

  const { layers, rows } = team.current
  const shown = layersOf(team.current)
  const off = (l) => offEarth(l, rowsOf(team.current, l.id))
  const pickedRow = picked && rows[picked]

  return (
    <div class="console">
      <header>
        <strong>{workspace ? workspace.name : ''}</strong>
        <span class="who">{t('signedInAs', { name: session.nickname })}</span>
        {note && <span class="warn">{note}</span>}
        <button onClick={() => api('POST', '/api/v1/web/logout').finally(onSignedOut)}>{t('logout')}</button>
      </header>
      <aside>
        <h2>{t('layers')}</h2>
        {shown.length === 0 && <p class="muted">{version ? t('noLayers') : t('loading')}</p>}
        <ul class="layers">
          {shown.map((l, i) => (
            <li key={l.id}>
              <label>
                {drawable(l) && <input type="checkbox" checked={visible[l.id] !== false} onChange={(e) => setVisible({ ...visible, [l.id]: e.currentTarget.checked })} />}
                {drawable(l) && <span class="swatch" style={{ background: colorOf(l, i) }} />}
                <span class="name">{l.name || t('unnamed')}</span>
              </label>
              <span class="muted">{t('rows', { n: countOf(team.current, l.id) })}</span>
              <button class="link" onClick={() => setTable(l.id)}>{t('table')}</button>
              {!drawable(l) && l.geometry !== 'None' && <p class="muted small">{t('notDrawn', { crs: crsName(l.crs) })}</p>}
              {off(l) > 0 && <p class="muted small">{t('offEarth', { n: off(l) })}</p>}
            </li>
          ))}
        </ul>
        <h2>{t('members')}</h2>
        <ul class="members">
          {Object.entries(names).map(([id, name]) => (
            <li key={id}>
              <span class={online.includes(id) ? 'online' : 'offline'} />
              {name}
              {id === session.member ? ` (${t('me')})` : ''}
            </li>
          ))}
        </ul>
      </aside>
      <MapView team={team.current} version={version} shown={shown} visible={visible} fresh={fresh} positions={positions} names={names} focus={focus} onPick={setPicked} key="map" />
      {pickedRow && layers[pickedRow.layer] && (
        <div class="card">
          <div class="card-head">
            <strong>{layers[pickedRow.layer].name}</strong>
            <button class="link" onClick={() => setPicked(null)}>{t('close')}</button>
          </div>
          <dl>
            {layers[pickedRow.layer].fields.map((f) => (
              <Fragment key={f.id}>
                <dt>{f.name}</dt>
                <dd>{shown_(pickedRow.fields[f.id])}</dd>
              </Fragment>
            ))}
            <dt>{t('collectedBy')}</dt>
            <dd>{names[pickedRow.owner] || ''}</dd>
          </dl>
        </div>
      )}
      {table && layers[table] && (
        <Table layer={layers[table]} rows={rowsOf(team.current, table)} names={names} onClose={() => setTable(null)} onPick={setFocus} />
      )}
    </div>
  )
}

function Table({ layer, rows, names, onClose, onPick }) {
  return (
    <section class="table">
      <div class="card-head">
        <strong>{layer.name}</strong>
        <span class="muted">{t('rows', { n: rows.length })}</span>
        <button class="link" onClick={onClose}>{t('close')}</button>
      </div>
      <div class="scroll">
        <table>
          <thead>
            <tr>
              {layer.fields.map((f) => (
                <th key={f.id}>{f.name}</th>
              ))}
              <th>{t('collectedBy')}</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((r) => (
              <tr key={r.id} onClick={() => onPick(r.id)}>
                {layer.fields.map((f) => (
                  <td key={f.id}>{shown_(r.fields[f.id])}</td>
                ))}
                <td>{names[r.owner] || ''}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  )
}

// A field's value as text in a cell.
function shown_(v) {
  if (v === null || v === undefined) return ''
  if (typeof v === 'object') return JSON.stringify(v)
  return String(v)
}
