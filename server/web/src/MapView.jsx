import { useEffect, useRef, useState } from 'preact/hooks'
import * as maplibregl from 'maplibre-gl'
import 'maplibre-gl/dist/maplibre-gl.css'
import workerUrl from 'maplibre-gl/dist/maplibre-gl-worker.mjs?url'
import { boxOf, join, mainBox } from './bounds.js'
import { Drawing } from './drawing.js'
import { heat, Reach } from './overlays.js'
import { drawable, placeOf } from './places.js'
import { Shaping } from './shaping.js'
import { flagAt } from './tasks.js'
import { t } from './i18n.js'
import { ago } from './calls.js'

// MapLibre's worker comes as a file of its own, served with the page.
maplibregl.setWorkerUrl(workerUrl)

// A row that just came in stands out this long.
export const FRESH_MS = 10000

// The team's layers on a map: no basemap yet (a map service's key is the team's to bring, ADR 0015). [shown] are the
// layers, the top one first, with their [styles] and the [rows] to draw by id; [onPick] hears the row
// clicked, null for none, and answers false when it is not to be looked at now; [onZoom] hears the whole zoom levels the
// map comes to. With [onPlace], a click gives a place instead of picking a row, and a double click is the last one ([onPlaced]).
// [tasks] are { id, geometry, color, text, alarm } to flag, with [alarm] the sign of a call for help or of someone not back; [sketch] is what is being drawn: { points, geometry };
// [reach] is how far a distance goes round rows, { geometries, metres }, [heated] how thick points lie, { points, metres };
// [shaping] is a row's shape being changed, { shape, corner } (shape.js), whose changes [onShape] hears.
export function MapView({ team, version, shown, styles, rows, visible, fresh, until, picks, positions, names, focus, onPick, onZoom, onPlace, onPlaced, tasks, sketch, onTask, shaping, onShape, onCorner, onMany, reach, heated }) {
  const box = useRef(null)
  const map = useRef(null)
  const drawing = useRef(null)
  const shaper = useRef(null)
  const reached = useRef(null)
  const fitted = useRef(false)
  const markers = useRef({})
  const [ready, setReady] = useState(false)
  // Asked for when they happen: the map outlives the functions it was made with.
  const heard = useRef({})
  heard.current = { onPick, onZoom, onPlace, onPlaced, onTask, onShape, onCorner, onMany }

  useEffect(() => {
    const dark = matchMedia('(prefers-color-scheme: dark)').matches
    const m = (map.current = new maplibregl.Map({
      container: box.current,
      locale: { 'Map.Title': t('mapByKeys'), 'NavigationControl.ZoomIn': t('nearer'), 'NavigationControl.ZoomOut': t('farther'), 'NavigationControl.ResetBearing': t('northUp') },
      style: { version: 8, sources: {}, layers: [{ id: 'bg', type: 'background', paint: { 'background-color': dark ? '#1b1d22' : '#eef1f4' } }] },
      center: [105, 35],
      zoom: 3,
      attributionControl: false,
      // Flat, as a plan is: what the tools lay over it must fit.
      maxPitch: 0,
    }))
    m.addControl(new maplibregl.NavigationControl({ showCompass: true }), 'top-right')
    m.addControl(new maplibregl.ScaleControl(), 'bottom-left')
    // For the browser walks (e2e/), which ask the map what it has drawn.
    box.current.map = m
    m.on('load', () => {
      drawing.current = new Drawing(m)
      m.addSource('tasks', { type: 'geojson', data: collection([]) })
      m.addLayer({ id: 'tasks-area', type: 'fill', source: 'tasks', filter: ['==', ['geometry-type'], 'Polygon'], paint: { 'fill-color': ['get', 'color'], 'fill-opacity': 0.15 } })
      m.addLayer({ id: 'tasks-line', type: 'line', source: 'tasks', filter: ['!=', ['geometry-type'], 'Point'], paint: { 'line-color': ['get', 'color'], 'line-width': 3, 'line-dasharray': [2, 1.5] } })
      m.addLayer({ id: 'tasks-corner', type: 'circle', source: 'tasks', filter: ['==', ['geometry-type'], 'Point'], paint: { 'circle-color': ['get', 'color'], 'circle-radius': 5, 'circle-stroke-color': '#fff', 'circle-stroke-width': 2 } })
      reached.current = new Reach(m)
      shaper.current = new Shaping(m, MINE, () => heard.current)
      setReady(true)
    })
    m.on('click', (e) => {
      if (heard.current.onPlace) {
        // The second click of a double one is no second corner.
        if (e.originalEvent.detail > 1) return
        return heard.current.onPlace(e.lngLat.wrap())
      }
      const row = drawing.current?.rowAt(e.point) ?? null
      if (heard.current.onPick(row) === false) return
      // On a narrow page the row's card covers the lower half of the map: what was picked moves above it.
      if (row && innerWidth <= 720) m.easeTo({ center: e.lngLat, offset: [0, -box.current.clientHeight / 4] })
    })
    // By keyboard: arrows and + and - are MapLibre's own, Enter is a click in the middle, with Shift a double one.
    m.getCanvas().addEventListener('keydown', (e) => {
      if (e.key !== 'Enter' || e.repeat) return
      e.preventDefault()
      const middle = { lngLat: m.getCenter(), point: m.project(m.getCenter()), originalEvent: e, preventDefault() {} }
      m.fire(e.shiftKey ? 'dblclick' : 'click', middle)
    })
    m.on('dblclick', (e) => {
      if (!heard.current.onPlace) return
      e.preventDefault()
      heard.current.onPlaced?.()
    })
    m.on('mousemove', (e) => (m.getCanvas().style.cursor = heard.current.onPlace ? 'crosshair' : drawing.current?.rowAt(e.point) ? 'pointer' : ''))
    m.on('zoom', () => heard.current.onZoom(Math.floor(m.getZoom())))
    return () => m.remove()
  }, [])

  useEffect(() => {
    if (!ready) return
    drawing.current.update(shown, styles, rows, visible)
    if (fitted.current) return
    const all = mainBox(shown.filter(drawable).flatMap((l) => rows[l.id].map((r) => boxOf(placeOf(l, r)))))
    if (!all) return
    fitted.current = true
    map.current.fitBounds(all, { padding: Math.min(60, roomAround(box.current)), maxZoom: 15, duration: 0 })
  }, [ready, version, visible, ...drawnOf(shown, rows)])

  useEffect(() => {
    if (!ready) return
    const now = Date.now()
    drawing.current.mark('fresh', team, fresh.filter((id) => until[id] > now), styles, visible)
    drawing.current.mark('picked', team, picks, styles, visible)
  }, [ready, team, version, visible, fresh.join(), picks.join()])

  // A teammate without signal sends nothing, not even that they stopped: how old each place is, is looked at now and then.
  const [minute, setMinute] = useState(0)
  useEffect(() => {
    const timer = setInterval(() => setMinute((n) => n + 1), 30e3)
    return () => clearInterval(timer)
  }, [])

  // Teammates where they last shared their position (protocol v1 10.3), with their names, and since when if that is a while ago.
  useEffect(() => {
    const m = map.current
    const seen = new Set()
    for (const p of Object.values(positions)) {
      seen.add(p.member)
      let mk = markers.current[p.member]
      if (!mk) {
        const el = document.createElement('div')
        el.className = 'teammate'
        el.innerHTML = '<span class="dot"></span><span class="name"></span>'
        mk = markers.current[p.member] = new maplibregl.Marker({ element: el, anchor: 'left', offset: [-7, 0] }).setLngLat([p.lon, p.lat]).addTo(m)
      }
      mk.setLngLat([p.lon, p.lat])
      const old = Date.now() - Date.parse(p.at) > 5 * 60000
      const since = ago(p.at)
      mk.getElement().querySelector('.name').textContent = (names[p.member] || p.nickname || '') + (old ? ` · ${t(since.unit, { n: since.n })}` : '')
      mk.getElement().classList.toggle('stale', old)
    }
    for (const [member, mk] of Object.entries(markers.current)) {
      if (!seen.has(member)) {
        mk.remove()
        delete markers.current[member]
      }
    }
  }, [positions, names, minute])

  // Tasks: a flag on each, and its line or area; what is being drawn, with its corners.
  useEffect(() => {
    if (!ready) return
    const shapes = tasks.filter((x) => x.geometry && !/Point$/.test(x.geometry.type)).map((x) => ({ type: 'Feature', properties: { color: x.color }, geometry: x.geometry }))
    if (sketch) {
      const properties = { color: MINE }
      if (sketch.geometry && sketch.geometry.type !== 'Point') shapes.push({ type: 'Feature', properties, geometry: sketch.geometry })
      else if (sketch.points.length > 1) shapes.push({ type: 'Feature', properties, geometry: { type: 'LineString', coordinates: sketch.points } })
      for (const p of sketch.points) shapes.push({ type: 'Feature', properties, geometry: { type: 'Point', coordinates: p } })
    }
    map.current.getSource('tasks').setData(collection(shapes))
    const flags = tasks.map((x) => {
      const at = flagAt(x.geometry)
      if (!at) return null
      const el = document.createElement('button')
      el.className = x.alarm ? 'flag sos-pin' : 'flag'
      if (!x.alarm) el.style.color = x.color
      el.title = x.text
      el.setAttribute('aria-label', x.text)
      el.innerHTML = x.alarm ? x.alarm : '<svg viewBox="0 0 24 28" width="24" height="28" aria-hidden="true"><path d="M5 27V2" stroke="#fff" stroke-width="5" stroke-linecap="round"/><path class="cloth" d="M5 2.5h15l-4 5 4 5H5z" fill="currentColor" stroke="#fff" stroke-width="3" paint-order="stroke" stroke-linejoin="round"/><path d="M5 27V2" stroke="currentColor" stroke-width="2.5" stroke-linecap="round"/></svg>'
      el.addEventListener('click', (e) => {
        // While a place is being chosen, a flag is no more than the map under it.
        if (heard.current.onPlace || heard.current.onShape) return
        e.stopPropagation()
        heard.current.onTask(x.id)
      })
      return new maplibregl.Marker(x.alarm ? { element: el } : { element: el, anchor: 'bottom-left', offset: [-5, 1] }).setLngLat(at).addTo(map.current)
    })
    return () => flags.forEach((f) => f?.remove())
  }, [ready, tasks, sketch])

  useEffect(() => {
    if (ready) shaper.current.show(shaping?.shape ?? null, shaping?.corner ?? null)
  }, [ready, shaping?.shape, shaping?.corner])

  // On a wide page the card of the shape being changed lies over the map: one that is all in sight, but has corners under the
  // card, goes beside it. The card grows by a row of buttons and a line once something is changed.
  const aside = useRef(null)
  aside.current = () => {
    const card = innerWidth > 720 && document.querySelector('.card.editing')
    if (!card || shaper.current.gripped) return
    const m = map.current
    const at = shaping.shape.paths.flatMap((p) => p.corners.map((c) => c.at))
    const [here, there] = [box.current.getBoundingClientRect(), card.getBoundingClientRect()]
    const seen = at.map((c) => m.project(c))
    if (!seen.length || seen.some((p) => p.x < 0 || p.y < 0 || p.x > here.width || p.y > here.height)) return
    if (Math.max(...seen.map((p) => p.x)) < there.left - here.left - 20 || Math.min(...seen.map((p) => p.y)) > there.bottom - here.top + 100) return
    const free = there.left - here.left
    const room = Math.min(60, free / 4, here.height / 4)
    m.fitBounds(at.reduce((b, c) => b.extend(c), new maplibregl.LngLatBounds(at[0], at[0])), { padding: { top: room, bottom: room, left: room, right: here.width - free + room }, maxZoom: m.getZoom(), duration: 300 })
  }
  useEffect(() => {
    if (!ready || !shaping) return
    const m = map.current
    const look = () => aside.current()
    // On its way to the row still: only then is it known where that is.
    if (m.isMoving()) m.once('moveend', look)
    else look()
    m.on('resize', look)
    return () => {
      m.off('moveend', look)
      m.off('resize', look)
    }
  }, [ready, !!shaping])

  useEffect(() => {
    if (ready) reached.current.show(reach?.geometries, reach?.metres)
  }, [ready, reach])
  useEffect(() => {
    if (ready) heat(map.current, heated?.points, heated?.metres)
  }, [ready, heated])

  // A place from a message: marked until the map goes somewhere else.
  useEffect(() => {
    if (!focus?.place) return
    const pin = new maplibregl.Marker({ color: '#d93025' }).setLngLat(focus.place).addTo(map.current)
    pin.getElement().classList.add('pin')
    map.current.easeTo({ center: focus.place, zoom: Math.max(map.current.getZoom(), 14) })
    return () => pin.remove()
  }, [focus])

  // A task: all of its place.
  useEffect(() => {
    const b = focus?.geometry && boxOf(focus.geometry)
    if (b) map.current.fitBounds(b, { padding: roomAround(box.current), maxZoom: 16 })
  }, [focus])

  // Rows chosen in the table: shown on the map, all of them. A page laid out anew on the way there, the table closed say, has its
  // middle elsewhere, and MapLibre would still go to where that was: from there on it is worked out again.
  const under = useRef(null)
  const goToRows = () => {
    under.current = null
    const boxes = (focus?.rows ?? []).map((id) => {
      const r = team.rows[id]
      const l = r && team.layers[r.layer]
      return l && drawable(l) ? boxOf(placeOf(l, r)) : null
    })
    const b = boxes.reduce(join, null)
    // Above the row's card on a narrow page, as after a click.
    if (!b) return
    // Going from row to row, what lies around each is wanted too, unless one has gone nearer oneself.
    const maxZoom = focus.around ? Math.max(15, map.current.getZoom()) : 17
    // What is being reviewed takes the lower part of a narrow page: all of the row goes above it.
    const panel = innerWidth <= 720 && document.querySelector('.review')
    if (panel) {
      const here = box.current.getBoundingClientRect()
      const covered = Math.max(0, here.bottom - panel.getBoundingClientRect().top)
      const room = Math.max(0, Math.min(60, (here.height - covered) / 4))
      return void onWay(b, { padding: { top: room, bottom: covered + room, left: 40, right: 40 }, maxZoom })
    }
    // On a wide one the card is at the top right: where it reaches down past the middle, the row goes left of it.
    const card = focus.card && innerWidth > 720 && document.querySelector('.card')
    if (card) {
      const [here, there] = [box.current.getBoundingClientRect(), card.getBoundingClientRect()]
      const free = there.left - here.left
      if (there.bottom > here.top + here.height / 2 - 30 && free > 120) {
        const room = Math.min(60, free / 4, here.height / 4)
        return void onWay(b, { padding: { top: room, bottom: room, left: room, right: here.right - there.left + room }, maxZoom })
      }
    }
    const offset = focus?.card && innerWidth <= 720 ? [0, -box.current.clientHeight / 4] : [0, 0]
    onWay(b, { padding: roomAround(box.current), maxZoom, offset })
  }
  const onWay = (bounds, how) => {
    map.current.fitBounds(bounds, how)
    under.current = true
    map.current.once('moveend', () => (under.current = null))
  }
  const again = useRef(null)
  again.current = goToRows
  useEffect(goToRows, [focus])
  useEffect(() => {
    const m = map.current
    const laid = () => {
      if (!under.current || !m.isMoving()) return
      m.stop()
      again.current()
    }
    m.on('resize', laid)
    return () => m.off('resize', laid)
  }, [])

  return <div ref={box} class="map" />
}

// The colour of what is mine to do, and of what is being drawn.
export const MINE = '#7b1fa2'
const collection = (features) => ({ type: 'FeatureCollection', features })

// The margin kept around what the map goes to: with a fixed one, a map as small as a phone's has no room left inside it,
// and MapLibre then does not move at all.
function roomAround(el) {
  return Math.min(120, Math.min(el.clientWidth, el.clientHeight) / 4)
}

// What of [rows] the map has to be drawn again for: a list of one length, as an effect's needs to be.
function drawnOf(shown, rows) {
  const seen = useRef({ list: [], turn: 0 })
  const list = shown.map((l) => rows[l.id])
  if (list.length !== seen.current.list.length || list.some((r, i) => r !== seen.current.list[i])) seen.current = { list, turn: seen.current.turn + 1 }
  return [seen.current.turn]
}
