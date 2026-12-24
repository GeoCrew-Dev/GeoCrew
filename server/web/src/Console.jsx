import { Fragment } from 'preact'
import { useEffect, useRef, useState } from 'preact/hooks'
import { api } from './api.js'
import { follow, members, pull } from './data.js'
import { t } from './i18n.js'
import { coloursOf, Legend, Swatch } from './Legend.jsx'
import { FRESH_MS, MapView } from './MapView.jsx'
import { crsName, drawable, offEarth } from './places.js'
import { styleOf } from './style.js'
import { countOf, emptyTeam, layersOf, madeOf, rowsOf } from './team.js'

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
  // The row that stands out on the map, and whether its card is open.
  const [picked, setPicked] = useState(null)
  const [card, setCard] = useState(false)
  const [open, setOpen] = useState({})
  const [zoom, setZoom] = useState(0)
  const known = useRef({})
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
  // Each layer's style, read again only when the layer changes, or its place among those made before it.
  const made = madeOf(team.current)
  const styles = {}
  for (const l of shown) {
    const k = known.current[l.id]
    known.current[l.id] = k?.layer === l && k.made === made[l.id] ? k : { layer: l, made: made[l.id], style: styleOf(l, made[l.id]) }
    styles[l.id] = known.current[l.id].style
  }
  const off = (l) => offEarth(l, rowsOf(team.current, l.id))
  const pickedRow = card && picked && rows[picked] && !rows[picked].deleted && rows[picked]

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
          {shown.map((l) => (
            <li key={l.id}>
              <label>
                {drawable(l) && <input type="checkbox" checked={visible[l.id] !== false} onChange={(e) => setVisible({ ...visible, [l.id]: e.currentTarget.checked })} />}
                {drawable(l) && <Swatch geometry={l.geometry} shape={styles[l.id].shape} colors={coloursOf(styles[l.id])} />}
                <span class="name" title={l.name}>{l.name || t('unnamed')}</span>
              </label>
              {drawable(l) && styles[l.id].mode !== 'single' && (
                <button class="link fold" aria-expanded={!!open[l.id]} title={t('showLegend')} aria-label={`${l.name}: ${t('showLegend')}`} onClick={() => setOpen({ ...open, [l.id]: !open[l.id] })}>
                  <svg viewBox="0 0 12 12" width="12" height="12" aria-hidden="true">
                    <path d={open[l.id] ? 'M2 4l4 4 4-4' : 'M4 2l4 4-4 4'} fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" />
                  </svg>
                </button>
              )}
              <span class="muted">{t('rows', { n: countOf(team.current, l.id) })}</span>
              <button class="link" onClick={() => setTable(l.id)}>{t('table')}</button>
              {!drawable(l) && l.geometry !== 'None' && <p class="muted small">{t('notDrawn', { crs: crsName(l.crs) })}</p>}
              {drawable(l) && visible[l.id] !== false && styles[l.id].zoom > zoom && <p class="muted small">{t('zoomIn')}</p>}
              {off(l) > 0 && <p class="muted small">{t('offEarth', { n: off(l) })}</p>}
              {open[l.id] && drawable(l) && styles[l.id].mode !== 'single' && <Legend layer={l} style={styles[l.id]} />}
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
      <MapView
        key="map"
        team={team.current}
        version={version}
        shown={shown}
        styles={styles}
        visible={visible}
        fresh={fresh}
        picked={picked}
        positions={positions}
        names={names}
        focus={focus}
        onPick={(id) => {
          setPicked(id)
          setCard(id !== null)
        }}
        onZoom={setZoom}
      />
      {pickedRow && layers[pickedRow.layer] && (
        <div class="card">
          <div class="card-head">
            <strong>{layers[pickedRow.layer].name}</strong>
            <button class="link" onClick={() => setCard(false)}>{t('close')}</button>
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
        <Table layer={layers[table]} rows={rowsOf(team.current, table)} names={names} onClose={() => setTable(null)} picked={picked} onPick={(id) => {
            setPicked(id)
            setCard(false)
            setFocus({ row: id })
          }} />
      )}
    </div>
  )
}

function Table({ layer, rows, names, picked, onClose, onPick }) {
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
              <tr key={r.id} class={r.id === picked ? 'picked' : ''} onClick={() => onPick(r.id)}>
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
