import { Fragment } from 'preact'
import { useEffect, useMemo, useRef, useState } from 'preact/hooks'
import { api } from './api.js'
import { dues, helpFor, lateFor } from './calls.js'
import { Calls } from './Calls.jsx'
import { Chat } from './Chat.jsx'
import { badge } from './chat.js'
import { follow, members, pull } from './data.js'
import { Help, Late } from './Help.jsx'
import { Filter } from './Filter.jsx'
import { t } from './i18n.js'
import { coloursOf, Legend, Swatch } from './Legend.jsx'
import { FRESH_MS, MapView, MINE } from './MapView.jsx'
import { crsName, drawable, offEarth, placeOf } from './places.js'
import { among, cellText, daysOf, filtering, timeText } from './rows.js'
import { dropFiles } from './files.js'
import { Stats } from './Stats.jsx'
import { styleOf } from './style.js'
import { Table } from './Table.jsx'
import { countOf, emptyTeam, layersOf, madeOf, rowsOf, stampOf } from './team.js'
import { groupOf, isLate, putAside, sketched } from './tasks.js'
import { Tasks } from './Tasks.jsx'
import { useCalls } from './useCalls.js'
import { useChat } from './useChat.js'
import { useTasks } from './useTasks.js'

// The console (ADR 0020 stage 2): the team's layers on a map, each layer's table, who is online and where teammates
// are, and the team's chat, kept up to date over the realtime channel.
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
  // The rows that stand out on the map and in the table, and the one whose card is open.
  const [picks, setPicks] = useState([])
  const [card, setCard] = useState(null)
  // Who and when, for the map and the tables; what a table narrowed further, and whether the map follows it.
  const [choice, setChoice] = useState({ people: [], days: null })
  const [tableRows, setTableRows] = useState(null)
  const [onlyThese, setOnlyThese] = useState(false)
  const kept = useRef({})
  const [open, setOpen] = useState({})
  const [zoom, setZoom] = useState(0)
  const known = useRef({})
  const [workspace, setWorkspace] = useState(null)
  // What to say in the head of the page: words, or { text, action, onAct } with something to do about it.
  const [note, setNote] = useState('')
  // Since when the realtime channel is gone: what the page shows may be old from then on.
  const [lost, setLost] = useState(null)
  const [day, setDay] = useState(() => new Date().toDateString())
  const chat = useChat(ws, session.member)
  const tasks = useTasks(ws)
  const calls = useCalls(ws)
  // Calls for help that were put aside: still in the strip on top, no longer over the page.
  const [aside, setAside] = useState([])
  const help = useMemo(() => helpFor(calls.byId, session.member), [calls.byId])
  const late = useMemo(() => lateFor(calls.byId, session.member), [calls.byId])
  const alarm = [...help, ...late].find((m) => !aside.includes(m.id))
  // Looked at again twice a minute: the time to answer runs out by itself.
  const [clock, setClock] = useState(0)
  const due = useMemo(() => dues(calls.byId, session.member), [calls.byId, clock])
  // A roll call or an outing being written.
  const [calling, setCalling] = useState(null)
  // What is open beside the map: 'chat', 'tasks', 'calls' or nothing.
  const [side, setSide] = useState(null)
  const [task, setTask] = useState(null)
  const [giving, setGiving] = useState(null)
  // The realtime channel outlives the functions it was opened with.
  const live = useRef(null)
  live.current = (m) => {
    chat.live(m)
    tasks.live(m)
    calls.live(m)
  }
  const [counting, setCounting] = useState(false)
  const [mayCount, setMayCount] = useState(false)
  const [channel, setChannel] = useState(null)
  const [placing, setPlacing] = useState(false)
  const [attached, setAttached] = useState(null)

  useEffect(() => dropFiles, [ws])
  // Past midnight, today is another day for the filter.
  useEffect(() => {
    const timer = setInterval(() => {
      setDay(new Date().toDateString())
      setClock((n) => n + 1)
    }, 30e3)
    return () => clearInterval(timer)
  }, [])
  useEffect(() => {
    document.title = chat.unread ? `(${badge(chat.unread)}) ${t('title')}` : t('title')
    return () => (document.title = t('title'))
  }, [chat.unread])

  useEffect(() => {
    let pulling = null
    let again = false
    // Pulls one at a time; a reminder during a pull makes one more after it.
    const update = (live) => {
      if (pulling) {
        again = true
        return
      }
      pulling = pull(ws, team.current, (n) => !live && n >= 1000 && setNote(t('loadingRows', { n: n.toLocaleString() })))
        .then((came) => {
          setNote('')
          if (live && came.length) {
            const until = Date.now() + FRESH_MS
            setFresh((f) => {
              const out = { ...f }
              for (const id of came) out[id] = until
              return out
            })
            // Gone from the list as well: a team back from days without signal brings tens of thousands.
            setTimeout(() => setFresh((f) => Object.fromEntries(Object.entries(f).filter(([, at]) => at > Date.now()))), FRESH_MS + 100)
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
    api('GET', '/api/v1/info').then(({ data }) => setMayCount(!!data.capabilities?.includes('stats'))).catch(() => {})
    members(ws).then(setNames).catch(() => {})
    update(false)
    const stop = follow(ws, (m) => {
      live.current(m)
      switch (m.type) {
        case 'lost':
          setLost((at) => at ?? Date.now())
          break
        case 'hello':
          setLost(null)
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
  const filter = useMemo(() => ({ people: choice.people, ...daysOf(choice.days) }), [choice, day])
  // The rows of a layer that the filter lets through: the same array until they change, so nothing is drawn again for nothing.
  const rowsFor = (id) => {
    const k = kept.current[id]
    const stamp = stampOf(team.current, id)
    if (k?.team === team.current && k.stamp === stamp && k.filter === filter) return k
    const all = k?.team === team.current && k.stamp === stamp ? k.all : rowsOf(team.current, id)
    return (kept.current[id] = { team: team.current, stamp, filter, all, rows: among(all, filter), off: k?.all === all ? k.off : offEarth(layers[id], all) })
  }
  const drawn = {}
  for (const l of shown) drawn[l.id] = l.id === table && onlyThese && tableRows ? tableRows : rowsFor(l.id).rows
  const passes = (id) => rows[id] && (!filtering(filter) || among([rows[id]], filter).length > 0)
  const collectors = useMemo(() => {
    const active = new Set(Object.values(team.current.rows).filter((r) => !r.deleted).map((r) => r.owner))
    return [...active].sort((x, y) => (names[x] ?? '\uffff').localeCompare(names[y] ?? '\uffff'))
  }, [version, names])
  const off = (l) => rowsFor(l.id).off
  const cardRow = card && rows[card] && !rows[card].deleted && rows[card]
  const openTable = (id) => {
    setCounting(false)
    setVisible((v) => ({ ...v, [id]: true }))
    setTable(id)
  }
  const show = (id, on) => {
    setVisible({ ...visible, [id]: on })
    if (!on && table === id) setTable(null)
  }

  // What a message carries, in a few words, and going there on the map.
  const refName = (ref) => {
    if (ref.kind === 'place') return `${t('place')} ${ref.lat.toFixed(5)}°, ${ref.lon.toFixed(5)}°`
    const r = rows[ref.row]
    const l = layers[ref.layer]
    if (!r || r.deleted || !l) return t('feature')
    const first = l.fields.map((f) => cellText(r.fields[f.id], f.type)).find(Boolean)
    return first ? `${l.name} · ${first}` : l.name
  }
  const goToRef = (ref) => {
    setCounting(false)
    if (innerWidth <= 720) setSide(null)
    if (ref.kind === 'place') return setFocus({ place: [ref.lon, ref.lat] })
    if (!rows[ref.row] || rows[ref.row].deleted) return setNote(t('refNotHere'))
    // What the filters hide is not drawn: going there would show an empty spot.
    const narrowed = ref.layer === table && onlyThese && tableRows && !tableRows.includes(rows[ref.row])
    setNote(narrowed || !passes(ref.row) ? { text: t('refFiltered'), action: t('showEveryone'), onAct: () => {
      setChoice({ people: [], days: null })
      setOnlyThese(false)
      setNote('')
    } } : '')
    show(ref.layer, true)
    setPicks([ref.row])
    setCard(ref.row)
    setFocus({ rows: [ref.row], card: true })
  }

  const callName = (m) => t(m.call.kind === 'help' ? 'needsHelp' : 'notBack', { name: names[m.author] ?? t('leftTeam') })
  const showPlace = (m, at) => {
    setCounting(false)
    if (innerWidth <= 720) setSide(null)
    setAside((all) => [...all, m.id])
    setFocus({ place: [at.lon, at.lat] })
  }

  const drawing = side === 'tasks' && giving?.step === 'place' && !giving.aside
  // Tasks still to be done are flagged: mine, others', and those past due; and the one that is open, whatever became of it.
  const flags = useMemo(
    () => Object.values(tasks.byId).filter((x) => groupOf(x, session.member) !== 'over' || (side === 'tasks' && x.id === task)).map((x) => ({
      id: x.id, geometry: x.geometry, text: x.text, color: isLate(x) ? '#c5221f' : groupOf(x, session.member) === 'mine' ? MINE : '#5f6368',
    })).concat([...help, ...late].filter((m) => m.call.place).map((m) => ({
      id: m.id, alarm: m.call.kind === 'help' ? 'SOS' : '!', geometry: { type: 'Point', coordinates: [m.call.place.lon, m.call.place.lat] }, text: callName(m), color: '#c5221f',
    }))),
    [tasks.byId, side, task, help, late, names],
  )
  const sketch = useMemo(() => (drawing && giving.points.length ? { points: giving.points, geometry: sketched(giving.kind, giving.points) } : null), [drawing, giving?.points, giving?.kind])
  const unseen = Object.values(tasks.byId).filter((x) => !x.cancelled_at && x.assignees.some((a) => a.member === session.member && a.state === 'sent')).length
  const showTask = (x, asked) => {
    if (asked) setCounting(false)
    if (x.geometry) setFocus({ geometry: x.geometry })
    if (asked && innerWidth <= 720) setSide(null)
  }

  return (
    <div class={`console${side ? ' talking' : ''}${placing || drawing ? ' placing' : ''}`}>
      <header>
        <strong>{workspace ? workspace.name : ''}</strong>
        <span class="who">{t('signedInAs', { name: session.nickname })}</span>
        {lost ? <Lost since={lost} /> : note && <span class="warn" role="status">{note.text ?? note}{note.action && <button class="link" onClick={note.onAct}>{note.action}</button>}</span>}
        {[...help, ...late].map((m) => <button key={m.id} class="sos" onClick={() => setAside(aside.filter((x) => x !== m.id))}>{callName(m)}</button>)}
        {due.map(({ m, what }) => <button key={m.id} class="due" onClick={() => { setCalling(null); setSide('calls') }}>{t({ here: 'dueHere', missing: 'dueMissing', back: 'dueBack' }[what], { name: names[m.author] ?? t('leftTeam'), n: m.call.waiting?.length })}</button>)}
        {mayCount && <button class="open-stats" aria-expanded={counting} onClick={() => setCounting(!counting)}>{t('stats')}</button>}
        {calls.on && <button class="open-calls" aria-expanded={side === 'calls'} onClick={() => setSide(side === 'calls' ? null : 'calls')}>{t('calls')}</button>}
        {tasks.on && <button class="open-tasks" aria-expanded={side === 'tasks'} onClick={() => setSide(side === 'tasks' ? null : 'tasks')}>
            {t('tasks')}
            {unseen > 0 && <span class="badge" aria-label={t('newTasks', { n: unseen })}>{badge(unseen)}</span>}
          </button>}
        {chat.on && (
          <button class="open-chat" aria-expanded={side === 'chat'} onClick={() => setSide(side === 'chat' ? null : 'chat')}>
            {t('chat')}
            {chat.unread > 0 && <span class="badge" aria-label={t('unread', { n: chat.unread })}>{badge(chat.unread)}</span>}
          </button>
        )}
        <button onClick={() => api('POST', '/api/v1/web/logout').finally(onSignedOut)}>{t('logout')}</button>
      </header>
      <aside>
        <details class="box" open={filtering(filter) || undefined}>
          <summary>
            {t('filter')}
            {filtering(filter) && <button class="link" onClick={(e) => {
              e.preventDefault()
              setChoice({ people: [], days: null })
            }}>{t('showEveryone')}</button>}
          </summary>
          <Filter choice={choice} active={collectors} names={names} onChange={setChoice} />
        </details>
        <h2>{t('layers')}</h2>
        {shown.length === 0 && <p class="muted">{version ? t('noLayers') : t('loading')}</p>}
        <ul class="layers">
          {shown.map((l) => (
            <li key={l.id}>
              <label>
                {drawable(l) && <input type="checkbox" checked={visible[l.id] !== false} onChange={(e) => show(l.id, e.currentTarget.checked)} />}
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
              <span class="muted">{filtering(filter) ? t('rowsOf', { n: rowsFor(l.id).rows.length, total: countOf(team.current, l.id) }) : t('rows', { n: countOf(team.current, l.id) })}</span>
              <button class="link" onClick={() => openTable(l.id)}>{t('table')}</button>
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
        rows={drawn}
        visible={visible}
        fresh={Object.keys(fresh).filter(passes)}
        until={fresh}
        picks={picks.filter(passes)}
        positions={positions}
        names={names}
        focus={focus}
        onPick={(id) => {
          setPicks(id ? [id] : [])
          setCard(id)
        }}
        onZoom={setZoom}
        onPlace={placing ? (at) => {
          setPlacing(false)
          const [lon, lat] = rounded(at)
          setAttached({ kind: 'place', lon, lat })
        } : drawing ? (at) => setGiving((g) => ({ ...g, points: g.kind === 'Point' ? [rounded(at)] : [...g.points, rounded(at)] })) : null}
        onPlaced={drawing ? () => setGiving((g) => {
          const geometry = sketched(g.kind, g.points)
          return geometry ? { ...g, geometry, step: 'what' } : g
        }) : null}
        tasks={flags}
        sketch={sketch}
        onTask={(id) => {
          if (calls.byId[id]) return setAside(aside.filter((x) => x !== id))
          setGiving(putAside)
          setTask(id)
          setSide('tasks')
        }}
      />
      {cardRow && layers[cardRow.layer] && (
        <div class="card">
          <div class="card-head">
            <strong>{layers[cardRow.layer].name}</strong>
            {chat.on && <button class="link" onClick={() => {
              setAttached({ kind: 'feature', layer: cardRow.layer, row: cardRow.id })
              setSide('chat')
              if (innerWidth <= 720) setCard(null)
            }}>{t('sendToChat')}</button>}
            {tasks.on && tasks.mayGive && <button class="link" onClick={() => {
              const l = layers[cardRow.layer]
              const where = { step: 'what', kind: 'Point', points: [], geometry: drawable(l) ? placeOf(l, cardRow) : null, ref: { kind: 'feature', layer: cardRow.layer, row: cardRow.id } }
              // What was written already is for this place now; a change of another task is finished first.
              setGiving((g) => (g?.id && putAside(g) ? { ...g, aside: false } : { text: '', who: [], due: '', ...g, ...where, id: undefined, aside: false }))
              setSide('tasks')
              if (innerWidth <= 720) setCard(null)
            }}>{t('giveTask')}</button>}
            <button class="link" onClick={() => setCard(null)}>{t('close')}</button>
          </div>
          <dl>
            {layers[cardRow.layer].fields.map((f) => (
              <Fragment key={f.id}>
                <dt>{f.name}</dt>
                <dd>{f.type === 'boolean' && typeof cardRow.fields[f.id] === 'boolean' ? t(cardRow.fields[f.id] ? 'yes' : 'no') : cellText(cardRow.fields[f.id], f.type)}</dd>
              </Fragment>
            ))}
            <dt>{t('collectedBy')}</dt>
            <dd>{names[cardRow.owner] || ''}</dd>
            <dt>{t('collectedAt')}</dt>
            <dd>{cellText(cardRow.made, 'time')}</dd>
          </dl>
        </div>
      )}
      {table && layers[table] && !layers[table].deleted && (
        <Table
          layer={layers[table]}
          layers={shown}
          rows={rowsFor(table).rows}
          total={rowsFor(table).all.length}
          names={names}
          picks={picks}
          onlyThese={onlyThese}
          onOnlyThese={setOnlyThese}
          onShown={setTableRows}
          onPick={(ids, go) => {
            setPicks(ids)
            setCard(null)
            if (go) setFocus({ rows: go })
          }}
          onOpenRow={setCard}
          onLayer={openTable}
          onClose={() => setTable(null)}
        />
      )}
      {counting && <Stats ws={ws} names={names} layers={shown} styles={styles} stamp={version} onClose={() => setCounting(false)} />}
      {alarm && (alarm.call.kind === 'help' ? (
        <Help
          key={alarm.id}
          call={alarm}
          me={session.member}
          names={names}
          calls={calls}
          mayEnd={chat.leader}
          onPlace={(m) => {
            setAside([...aside, m.id])
            if (innerWidth <= 720) setSide(null)
            setFocus({ geometry: { type: 'Point', coordinates: [m.call.place.lon, m.call.place.lat] } })
          }}
          onAside={() => setAside([...aside, alarm.id])}
        />
      ) : (
        <Late key={alarm.id} call={alarm} names={names} calls={calls} mayEnd={chat.leader} seenAt={positions[alarm.author]} onPlace={showPlace} onAside={() => setAside([...aside, alarm.id])} />
      ))}
      {side === 'calls' && calls.on && (
        <Calls me={session.member} names={names} calls={calls} leader={chat.leader} writing={calling} onWriting={setCalling} onPlace={showPlace} onClose={() => { setSide(null); setCalling(null) }} />
      )}
      {side === 'chat' && chat.on && (
        <Chat
          chat={chat}
          names={names}
          keep={chat.keep}
          attached={attached}
          onAttached={setAttached}
          placing={placing}
          onPlacing={setPlacing}
          onRef={goToRef}
          refName={refName}
          channel={channel}
          onChannel={setChannel}
          onClose={() => {
            setSide(null)
            setPlacing(false)
          }}
        />
      )}
      {side === 'tasks' && tasks.on && (
        <Tasks
          ws={ws}
          me={session.member}
          names={names}
          tasks={tasks}
          chosen={task}
          onChosen={setTask}
          giving={giving}
          onGiving={setGiving}
          onShow={showTask}
          keep={chat.keep}
          refName={refName}
          onClose={() => {
            setSide(null)
            setGiving(putAside)
          }}
        />
      )}
    </div>
  )
}

// Said once the channel has been gone for a moment: a short break is no news.
function Lost({ since }) {
  const [shown, setShown] = useState(Date.now() - since > 3000)
  useEffect(() => {
    const timer = setTimeout(() => setShown(true), 3000 - (Date.now() - since))
    return () => clearTimeout(timer)
  }, [since])
  return shown && <span class="warn lost" role="status">{t('lost', { at: timeText(since) })}</span>
}

// A place clicked on the map, to about ten centimetres.
const rounded = (at) => [Number(at.lng.toFixed(6)), Number(at.lat.toFixed(6))]
