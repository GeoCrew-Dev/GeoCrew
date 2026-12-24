import { useEffect, useMemo, useRef, useState } from 'preact/hooks'
import { Admin } from './Admin.jsx'
import { api } from './api.js'
import { Card, Conflict } from './Card.jsx'
import { dues, helpFor, lateFor } from './calls.js'
import { Calls } from './Calls.jsx'
import { Chat, newId, whyNot } from './Chat.jsx'
import { badge } from './chat.js'
import { follow, members, pull } from './data.js'
import { backOf, may } from './edit.js'
import { Editing } from './Editing.jsx'
import { Help, Late } from './Help.jsx'
import { Filter } from './Filter.jsx'
import { t } from './i18n.js'
import { coloursOf, Legend, Swatch } from './Legend.jsx'
import { LicensesButton } from './Licenses.jsx'
import { FRESH_MS, MapView, MINE } from './MapView.jsx'
import { crsName, drawable, offEarth, placeOf } from './places.js'
import { among, cellText, daysOf, filtering, timeText } from './rows.js'
import { OwnNews } from './Devices.jsx'
import { dropFiles } from './files.js'
import { projection } from './crs.js'
import { blank, inserted, moved, shapeOf } from './shape.js'
import { Stats } from './Stats.jsx'
import { lookOf, styleOf } from './style.js'
import { Table } from './Table.jsx'
import { countOf, emptyTeam, layersOf, madeOf, rowsOf, stampOf } from './team.js'
import { groupOf, isLate, putAside, sketched } from './tasks.js'
import { Tasks } from './Tasks.jsx'
import { Photos } from './Photos.jsx'
import { Print } from './Print.jsx'
import { Tools } from './Tools.jsx'
import { useCalls } from './useCalls.js'
import { useChat } from './useChat.js'
import { useEdits } from './useEdits.js'
import { queues, reviewOf, stateOf } from './reviews.js'
import { Review, REVIEW_STATES, verdictText } from './Review.jsx'
import { useReviews } from './useReviews.js'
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
  const edits = useEdits(ws)
  const review = useReviews(ws)
  // The row being reviewed.
  const [reviewing, setReviewing] = useState(null)
  // The row being changed or made (Editing.jsx), and what was done last: { text, undo }, undo null when it cannot be taken back.
  const [editing, setEditing] = useState(null)
  const [last, setLast] = useState(null)
  // Brings what the page has up to date, now.
  const refresh = useRef(null)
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
    edits.live(m)
    review.live(m)
  }
  const [counting, setCounting] = useState(false)
  const [managing, setManaging] = useState(false)
  // The photo wall is open.
  const [walling, setWalling] = useState(false)
  // What the tools panel is doing (Tools.jsx), and what of the map goes on paper.
  const [tool, setTool] = useState(null)
  const [printing, setPrinting] = useState(null)
  // Counts the changes to members and roles.
  const [people, setPeople] = useState(0)
  // Devices that signed in as this member, and codes made for them, as OwnNews says them; and the last device known of.
  const [ownNews, setOwnNews] = useState([])
  const newest = useRef(undefined)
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
    // Counts the times that what this member sees changed since everything was last read anew.
    let stale = 0
    // Pulls one at a time; a reminder during a pull makes one more after it.
    const update = (live) => {
      if (pulling) {
        again = true
        return pulling.then(() => pulling)
      }
      const turn = stale
      const into = turn ? emptyTeam() : team.current
      pulling = pull(ws, into, (n) => !live && n >= 1000 && setNote(t('loadingRows', { n: n.toLocaleString() })))
        .then((came) => {
          setNote('')
          // Only once all of it is here does it take the place of what was shown: tables stay open, and what is being written.
          team.current = into
          if (stale === turn) stale = 0
          if (live && !turn && came.length) {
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
      return pulling
    }
    refresh.current = () => update(true)
    api('GET', `/api/v1/workspaces/${ws}`).then(({ data }) => setWorkspace(data)).catch(() => {})
    api('GET', '/api/v1/info').then(({ data }) => setMayCount(!!data.capabilities?.includes('stats'))).catch(() => {})
    members(ws).then(setNames).catch(() => {})
    update(false)
    const tell = (news) => setOwnNews((all) => [...all.filter((x) => x.key !== news.key), news])
    const deviceCame = (device) => {
      newest.current = device.id
      // Whoever has the list of devices open sees it there.
      setPeople((n) => n + 1)
      tell({ key: device.id, device })
    }
    const stop = follow(ws, (m) => {
      live.current(m)
      switch (m.type) {
        case 'lost':
          setLost((at) => at ?? Date.now())
          break
        case 'hello':
          setLost(null)
          // One that came while the line was gone; the first word only says how things are.
          if (newest.current !== undefined && m.last_device && m.last_device.id !== newest.current) deviceCame(m.last_device)
          newest.current = m.last_device?.id ?? newest.current ?? null
          setOnline(m.online || [])
          setPositions(Object.fromEntries((m.positions || []).filter((p) => p.member !== m.member).map((p) => [p.member, p])))
          update(true)
          break
        case 'changes':
          update(true)
          break
        case 'access_changed':
          // What this member sees changed: rows of layers no longer theirs never come as gone (protocol 10.4),
          // so the console reads everything anew.
          stale++
          update(false)
          break
        case 'device_added':
          deviceCame(m.device)
          break
        case 'transfer_code':
          tell({ key: 'code', by: m.by, until: m.expires_at })
          break
        case 'members_changed':
          members(ws).then(setNames).catch(() => {})
          setPeople((n) => n + 1)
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
  // Whatever lies over the map goes, to show something on it.
  const uncover = () => {
    setCounting(false)
    setManaging(false)
    setWalling(false)
  }
  const openTable = (id) => {
    uncover()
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
    uncover()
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

  // Changing rows: what is sent is told of below the map, with a way back.
  const startShape = (layer, row) => {
    const shape = (row?.fields.geom && shapeOf(row.fields.geom, projection(layer.crs))) || blank(layer.geometry)
    setEditing({ mode: 'shape', layer, row, id: row?.id ?? newId(), shape, past: [], corner: null })
    setVisible((v) => ({ ...v, [layer.id]: true }))
    uncover()
  }
  const startFields = (layer, row) => {
    setEditing({ mode: 'fields', layer, row, id: row?.id ?? newId(), shape: null, past: [], corner: null })
    uncover()
  }
  const startNew = (layer) => {
    setCard(null)
    if (innerWidth <= 720) setSide(null)
    if (layer.geometry === 'None') startFields(layer, null)
    else startShape(layer, null)
  }
  // Changes of the same [step], one press of an arrow after another, are taken back together.
  const reshape = (shape, step = null) => setEditing((e) => e && { ...e, shape, step, few: false, past: step && step === e.step ? e.past : [...e.past, e.shape] })
  const saved = async (id, text, undo) => {
    await refresh.current()
    setLast({ text, undo })
    setPicks([id])
    setCard(id)
  }
  const saveRow = async ({ id: change, set }) => {
    const { layer, row, id } = editing
    await edits.push({ id: change, layer: layer.id, row: id, base_seq: row?.seq ?? 0, set })
    setEditing(null)
    await saved(id, t(row ? 'rowSaved' : 'rowMade'), async () => {
      const now = team.current.rows[id]
      if (!now || now.deleted) return t('undoGone')
      const { set: back, kept } = backOf(row?.fields ?? {}, set, now.fields)
      // A row just made goes as a whole, unless someone has worked on it since.
      if (!row) {
        if (kept.length || Object.keys(now.fields).some((k) => !(k in set) && now.fields[k] != null)) return t('undoTouched')
        await edits.push({ id: newId(), layer: layer.id, row: id, base_seq: now.seq, remove: true })
        return t('undone')
      }
      if (Object.keys(back).length) await edits.push({ id: newId(), layer: layer.id, row: id, base_seq: now.seq, set: back })
      return kept.length ? t('undonePart', { fields: kept.map((k) => (k === 'geom' ? t('shape') : layer.fields.find((f) => f.id === k)?.name ?? k)).join(t('comma')) }) : t('undone')
    })
  }
  const removeRow = async (row) => {
    const { seq } = await edits.push({ id: newId(), layer: row.layer, row: row.id, base_seq: row.seq, remove: true })
    await refresh.current()
    const now = team.current.rows[row.id]
    // Someone changed it at the same moment: it stays, and its card says so (6.4).
    if (seq && now && !now.deleted) return
    setCard(null)
    setPicks([])
    setLast({ text: t('rowDeleted'), undo: async () => {
      await edits.push({ id: newId(), layer: row.layer, row: row.id, base_seq: team.current.rows[row.id].seq, remove: false })
      return t('undone')
    } })
  }
  const settle = (id, choose) => edits.settle(id, choose).then(() => refresh.current())
  const conflicts = Object.values(team.current.conflicts).filter((c) => layers[c.layer] && !layers[c.layer].deleted && rows[c.row])

  // What is to be reviewed of what the filters let through, and how much there is in all.
  const mayReview = review.on && !!(edits.access?.leader || edits.access?.permissions?.review)
  const reviewed = shown.filter((l) => review.reviews.layers.includes(l.id)).map((l) => ({ id: l.id, ...rowsFor(l.id) }))
  const lists = useMemo(() => queues(review.reviews, reviewed), [review.reviews, ...sameOf(reviewed.flatMap((l) => [l.id, l.rows]))])
  // For a reviewer what is still to be looked at, for anyone else what came back to them.
  const waiting = useMemo(() => {
    const counts = (r) => (mayReview ? stateOf(review.reviews, r.id) === 'pending' : r.owner === session.member && stateOf(review.reviews, r.id) === 'returned')
    return reviewed.reduce((n, l) => n + l.all.filter(counts).length, 0)
  }, [mayReview, review.reviews, ...sameOf(reviewed.map((l) => l.all))])
  const reviewRow = (id) => {
    setReviewing(id)
    setCard(null)
    setSide('review')
  }
  const showReviewed = (id) => {
    const r = team.current.rows[id]
    if (!r) return
    show(r.layer, true)
    setPicks([id])
    setFocus({ rows: [id], card: true, around: true })
  }
  const saidOf = (row) => {
    const r = review.on && reviewOf(review.reviews, row)
    if (!r) return null
    return { warn: r.state === 'returned' || (r.state === 'pending' && r.verdict?.state === 'returned'), text: r.verdict ? verdictText(r.state, r.verdict, names) : t(REVIEW_STATES[r.state]) }
  }

  // Escape closes what was opened last over the map or beside it, and the keyboard goes back to the button that opened it.
  // Not while something is written, changed or drawn, which would be lost.
  const escape = useRef(null)
  escape.current = (e) => {
    if (e.key !== 'Escape' || e.defaultPrevented || editing || e.target.closest?.('input, textarea, select, [role=dialog]') || document.querySelector('[aria-modal=true], .ask-box')) return
    const back = (name) => document.querySelector(`.open-${name}`)?.focus()
    if (walling || counting) {
      uncover()
      back(walling ? 'photos' : 'stats')
    } else if (managing) return
    else if (card) {
      setCard(null)
      document.querySelector('.map canvas').focus()
    } else if (side && !placing && !(side === 'tasks' && giving) && !(side === 'calls' && calling) && !(side === 'tools' && tool)) {
      setSide(null)
      setReviewing(null)
      back(side)
    }
  }
  useEffect(() => {
    const press = (e) => escape.current(e)
    document.addEventListener('keydown', press)
    return () => document.removeEventListener('keydown', press)
  }, [])

  // What was being changed is done with, and the button pressed gone with it: the keyboard goes on at the row's card, or the map.
  const wasEditing = useRef(false)
  useEffect(() => {
    if (wasEditing.current && !editing && document.activeElement === document.body) (document.querySelector('.card .actions button') ?? document.querySelector('.map canvas'))?.focus({ preventScroll: true })
    wasEditing.current = !!editing
  }, [editing])

  const callName = (m) => t(m.call.kind === 'help' ? 'needsHelp' : 'notBack', { name: names[m.author] ?? t('leftTeam') })
  const showPlace = (m, at) => {
    uncover()
    if (innerWidth <= 720) setSide(null)
    setAside((all) => [...all, m.id])
    setFocus({ place: [at.lon, at.lat] })
  }

  const measuring = side === 'tools' && /^measure/.test(tool?.kind) && !tool.done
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
  const measured = side === 'tools' && tool?.points?.length ? tool : null
  const sketch = useMemo(() => (drawing && giving.points.length ? { points: giving.points, geometry: sketched(giving.kind, giving.points) }
    : measured ? { points: measured.points, geometry: sketched(measured.kind === 'measureArea' ? 'Polygon' : 'LineString', measured.points) } : null), [drawing, giving?.points, giving?.kind, measured])
  const unseen = Object.values(tasks.byId).filter((x) => !x.cancelled_at && x.assignees.some((a) => a.member === session.member && a.state === 'sent')).length
  const showTask = (x, asked) => {
    if (asked) uncover()
    if (x.geometry) setFocus({ geometry: x.geometry })
    if (asked && innerWidth <= 720) setSide(null)
  }

  return (
    <div class={`console${side ? ' talking' : ''}${placing || drawing || measuring ? ' placing' : ''}${side === 'review' ? ' reviewing' : side === 'tools' ? ' tooling' : ''}`}>
      <header>
        <button class="skip" onClick={() => document.querySelector('.map canvas').focus()}>{t('toMap')}</button>
        <strong>{workspace ? workspace.name : ''}</strong>
        <span class="who">{t('signedInAs', { name: session.nickname })}</span>
        {lost ? <Lost since={lost} /> : note && <span class="warn" role="status">{note.text ?? note}{note.action && <button class="link" onClick={note.onAct}>{note.action}</button>}</span>}
        {[...help, ...late].map((m) => <button key={m.id} class="sos" onClick={() => setAside(aside.filter((x) => x !== m.id))}>{callName(m)}</button>)}
        {conflicts.length > 0 && <button class="due" aria-expanded={side === 'conflicts'} onClick={() => setSide(side === 'conflicts' ? null : 'conflicts')}>{t('conflictsOpen', { n: conflicts.length })}</button>}
        {due.map(({ m, what }) => <button key={m.id} class="due" onClick={() => { setCalling(null); setSide('calls') }}>{t({ here: 'dueHere', missing: 'dueMissing', back: 'dueBack' }[what], { name: names[m.author] ?? t('leftTeam'), n: m.call.waiting?.length })}</button>)}
        <Doors>
          {chat.on && (
            <button class="open-chat" aria-expanded={side === 'chat'} onClick={() => setSide(side === 'chat' ? null : 'chat')}>
              {t('chat')}
              {chat.unread > 0 && <span class="badge" aria-label={t('unread', { n: chat.unread })}>{badge(chat.unread)}</span>}
            </button>
          )}
          {tasks.on && <button class="open-tasks" aria-expanded={side === 'tasks'} onClick={() => setSide(side === 'tasks' ? null : 'tasks')}>
              {t('tasks')}
              {unseen > 0 && <span class="badge" aria-label={t('newTasks', { n: unseen })}>{badge(unseen)}</span>}
            </button>}
          {review.on && (review.reviews.layers.length > 0 || edits.access?.leader) && (
            <button class="open-review" aria-expanded={side === 'review'} onClick={() => setSide(side === 'review' ? null : 'review')}>
              {t('review')}
              {waiting > 0 && <span class="badge" aria-label={t(mayReview ? 'leftToReview' : 'returnedToMe', { n: waiting })}>{badge(waiting)}</span>}
            </button>
          )}
          {calls.on && <button class="open-calls" aria-expanded={side === 'calls'} onClick={() => setSide(side === 'calls' ? null : 'calls')}>{t('calls')}</button>}
          <button class="open-photos" aria-expanded={walling} onClick={() => { uncover(); setWalling(!walling) }}>{t('photos')}</button>
          {mayCount && <button class="open-stats" aria-expanded={counting} onClick={() => { uncover(); setCounting(!counting) }}>{t('stats')}</button>}
          <button class="open-tools" aria-expanded={side === 'tools'} onClick={() => setSide(side === 'tools' ? null : 'tools')}>{t('tools')}</button>
          <button class="open-admin" aria-expanded={managing} onClick={() => { uncover(); setManaging(!managing) }}>{t('manage')}</button>
          <button onClick={() => api('POST', '/api/v1/web/logout').finally(onSignedOut)}>{t('logout')}</button>
        </Doors>
        {ownNews.map((n) => <OwnNews key={n.key} news={n} base={`/api/v1/workspaces/${ws}`} me={session.member} names={names} onClose={() => setOwnNews(ownNews.filter((x) => x !== n))} />)}
        {last && !editing && <Last key={last.text + (last.undo ? '' : '.')} last={last} onDone={(text) => refresh.current().then(() => setLast({ text, undo: null }))} before={() => refresh.current()} onClose={() => setLast(null)} />}
      </header>
      <aside aria-label={t('layersAndMembers')}>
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
                {drawable(l) && <Swatch geometry={l.geometry} look={lookOf(styles[l.id], null)} colors={coloursOf(styles[l.id])} />}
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
              {(drawable(l) || l.geometry === 'None') && may(edits.access, 'edit_rows', l.id, session.member) && !editing && <button class="link" title={t('newRow')} aria-label={`${l.name}: ${t('newRow')}`} onClick={() => startNew(l)}>＋</button>}
              {!drawable(l) && l.geometry !== 'None' && <p class="muted small">{t('notDrawn', { crs: crsName(l.crs) })}</p>}
              {drawable(l) && visible[l.id] !== false && styles[l.id].zoom > zoom && <p class="muted small">{t('zoomIn')}</p>}
              {drawable(l) && styles[l.id].labelWhy && <p class="muted small">{t(styles[l.id].labelWhy === 'web' ? 'labelNotHere' : 'labelBroken', { what: styles[l.id].labelWhat })}</p>}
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
        <LicensesButton />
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
          // While a row is being changed, a click beside it does not leave it.
          if (editing) return false
          setPicks(id ? [id] : [])
          // Beside the map, the row clicked is the one to review next.
          if (side === 'review') {
            if (id && review.reviews.layers.includes(rows[id]?.layer)) return setReviewing(id)
            if (!id) return
          }
          setCard(id)
        }}
        onZoom={setZoom}
        onPlace={placing ? (at) => {
          setPlacing(false)
          const [lon, lat] = rounded(at)
          setAttached({ kind: 'place', lon, lat })
        } : editing?.mode === 'shape' && (/Point$/.test(editing.layer.geometry) || !editing.row) ? (at) => {
          const [path] = editing.shape.paths
          const place = at.wrap().toArray()
          if (path.kind !== 'point' || !path.corners.length) reshape(inserted(editing.shape, 0, path.corners.length, place))
          else if (editing.shape.paths.length === 1) reshape(moved(editing.shape, 0, 0, place))
        } : drawing ? (at) => setGiving((g) => ({ ...g, points: g.kind === 'Point' ? [rounded(at)] : [...g.points, rounded(at)] })) : measuring ? (at) => setTool((x) => ({ ...x, points: [...x.points, rounded(at)] })) : null}
        onPlaced={drawing ? () => setGiving((g) => {
          const geometry = sketched(g.kind, g.points)
          return geometry ? { ...g, geometry, step: 'what' } : g
        }) : measuring ? () => setTool((x) => (x.points.length > (x.kind === 'measureArea' ? 2 : 1) ? { ...x, done: true } : x)) : null}
        reach={tool?.kind === 'reach' ? tool.shown : null}
        heated={tool?.kind === 'heat' ? tool.shown : null}
        shaping={editing?.mode === 'shape' ? editing : null}
        onShape={editing?.mode === 'shape' ? reshape : null}
        onCorner={(corner, few = false) => setEditing((e) => e && { ...e, corner, few })}
        onMany={(many) => setEditing((e) => (e && !!e.many !== many ? { ...e, many } : e))}
        tasks={flags}
        sketch={sketch}
        onTask={(id) => {
          if (calls.byId[id]) return setAside(aside.filter((x) => x !== id))
          setGiving(putAside)
          setTask(id)
          setSide('tasks')
        }}
      />
      {editing && <Editing key={editing.id} editing={editing} barred={!!edits.access && !may(edits.access, 'edit_rows', editing.layer.id, session.member, editing.row?.owner)} onEditing={setEditing} onSave={saveRow} onClose={() => setEditing(null)} />}
      {!editing && cardRow && layers[cardRow.layer] && (
        <Card layer={layers[cardRow.layer]} row={cardRow} names={names} conflicts={conflicts.filter((c) => c.row === cardRow.id)} review={saidOf(cardRow)} onSettle={settle} onClose={() => setCard(null)}>
          {may(edits.access, 'edit_rows', cardRow.layer, session.member, cardRow.owner) && (
            <>
              <button class="link" onClick={() => startFields(layers[cardRow.layer], cardRow)}>{t('changeFields')}</button>
              {drawable(layers[cardRow.layer]) && <button class="link" onClick={() => startShape(layers[cardRow.layer], cardRow)}>{t(/Point$/.test(layers[cardRow.layer].geometry) ? 'movePoint' : 'changeShape')}</button>}
            </>
          )}
          {may(edits.access, 'delete_rows', cardRow.layer, session.member, cardRow.owner) && <Remove key={cardRow.id} onRemove={() => removeRow(cardRow)} />}
          {mayReview && side !== 'review' && review.reviews.layers.includes(cardRow.layer) && <button class="link" onClick={() => reviewRow(cardRow.id)}>{t('reviewThis')}</button>}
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
        </Card>
      )}
      {table && layers[table] && !layers[table].deleted && (
        <Table
          layer={layers[table]}
          layers={shown}
          rows={rowsFor(table).rows}
          total={rowsFor(table).all.length}
          names={names}
          picks={picks}
          access={edits.access}
          me={session.member}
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
      {counting && <Stats ws={ws} names={names} access={edits.access} layers={shown} styles={styles} stamp={version} onClose={() => setCounting(false)} />}
      {walling && <Photos ws={ws} team={team.current} version={version} layers={shown} names={names} nameOf={(p) => refName({ kind: 'feature', layer: p.layer, row: p.row })} onGo={(p) => goToRef({ kind: 'feature', layer: p.layer, row: p.row })} onClose={() => setWalling(false)} />}
      {managing && <Admin ws={ws} me={session.member} access={edits.access} names={names} layers={shown} workspace={workspace} stamp={people} onClose={() => setManaging(false)} />}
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
      {side === 'conflicts' && (
        <section class="chat" aria-label={t('conflicts')}>
          <div class="card-head">
            <strong>{t('conflicts')}</strong>
            <button class="link" onClick={() => setSide(null)}>{t('close')}</button>
          </div>
          <div class="talk">
            {conflicts.length === 0 && <p class="muted">{t('noConflicts')}</p>}
            {conflicts.map((c) => (
              <div key={c.id}>
                <button class="link" onClick={() => goToRef({ kind: 'feature', layer: c.layer, row: c.row })}>{refName({ kind: 'feature', layer: c.layer, row: c.row })}</button>
                <Conflict conflict={c} layer={layers[c.layer]} names={names} onSettle={settle} />
              </div>
            ))}
          </div>
        </section>
      )}
      {side === 'review' && review.on && (
        <Review
          ws={ws}
          team={team.current}
          layers={shown}
          names={names}
          reviews={review}
          lists={lists}
          narrowed={filtering(filter)}
          mayReview={mayReview}
          leader={!!edits.access?.leader}
          keep={chat.keep}
          busyElsewhere={!!editing}
          chosen={reviewing}
          onChosen={(id) => { setReviewing(id); if (id) setCard(null) }}
          onShow={showReviewed}
          onUpdate={() => refresh.current()}
          onClose={() => { setSide(null); setReviewing(null) }}
        />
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
      {side === 'tools' && (
        <Tools
          tool={tool}
          onTool={(next) => {
            // A row's card would lie over what is to be measured.
            if (/^measure/.test(next?.kind) && !next.done) setCard(null)
            setTool(next)
          }}
          layers={shown}
          rows={drawn}
          picks={picks}
          team={team.current}
          onFound={(layer, ids) => { if (innerWidth <= 720) setSide(null); openTable(layer); setPicks(ids); setCard(null); setFocus({ rows: ids }) }}
          onPrint={() => {
            const map = document.querySelector('.map').map
            const b = map.getBounds()
            const c = map.getCenter()
            setPrinting({ centre: [c.lng, c.lat], bounds: [b.getWest(), b.getSouth(), b.getEast(), b.getNorth()] })
          }}
          onClose={() => { setSide(null); setTool(null) }}
        />
      )}
      {printing && <Print title={workspace?.name ?? ''} me={session.member} who={session.nickname} access={edits.access} layers={shown} styles={styles} rows={drawn} visible={visible} view={printing} onClose={() => setPrinting(null)} />}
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

// The same list as long as its items are, of one length whatever theirs, as an effect or a memo needs its own.
function sameOf(items) {
  const seen = useRef({ items: [], turn: 0 })
  if (items.length !== seen.current.items.length || items.some((x, i) => x !== seen.current.items[i])) seen.current = { items, turn: seen.current.turn + 1 }
  return [seen.current.turn]
}

// Deleting is asked for once more: everyone loses sight of the row.
function Remove({ onRemove }) {
  const [sure, setSure] = useState(false)
  const [error, setError] = useState('')
  if (!sure) return <button class="link" onClick={() => setSure(true)}>{t('delete')}</button>
  return (
    <span class="actions">
      <span class="small">{t('deleteRowSure')}</span>
      <button class="link" onClick={() => onRemove().catch((e) => setError(whyNot(e)))}>{t('delete')}</button>
      <button class="link" onClick={() => setSure(false)}>{t('cancel')}</button>
      {error && <span class="warn small" role="alert">{error}</span>}
    </span>
  )
}

// What was done last, and taking it back. It stays until the next change, or until it is closed.
function Last({ last, before, onDone, onClose }) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const undo = () => {
    setBusy(true)
    before().then(last.undo).then(onDone, (e) => {
      setBusy(false)
      setError(whyNot(e))
    })
  }
  return (
    <div class="last" role="status">
      <span>{error || last.text}</span>
      {last.undo && <button class="link" disabled={busy} onClick={undo}>{t('undo')}</button>}
      <button class="link" onClick={onClose}>{t('close')}</button>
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

// The buttons that open the panels: on a narrow page one row to push along, the rest shown to be there by its edge fading.
function Doors({ children }) {
  const row = useRef(null)
  const look = () => {
    const el = row.current
    el.classList.toggle('more', el.scrollLeft + el.clientWidth < el.scrollWidth - 4)
    el.classList.toggle('before', el.scrollLeft > 4)
  }
  useEffect(look)
  useEffect(() => {
    const seen = new ResizeObserver(look)
    seen.observe(row.current)
    return () => seen.disconnect()
  }, [])
  return <nav class="doors" ref={row} onScroll={look} aria-label={t('panels')}>{children}</nav>
}
