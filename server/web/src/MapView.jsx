import { useEffect, useRef } from 'preact/hooks'
import * as maplibregl from 'maplibre-gl'
import 'maplibre-gl/dist/maplibre-gl.css'
import workerUrl from 'maplibre-gl/dist/maplibre-gl-worker.mjs?url'
import { boxOf, mainBox } from './bounds.js'
import { drawable } from './data.js'
import { rowsOf } from './team.js'

// MapLibre's worker comes as a file of its own, served with the page.
maplibregl.setWorkerUrl(workerUrl)

// Colours for layers without one of their own, in order.
const PALETTE = ['#e8710a', '#1a73e8', '#188038', '#d93025', '#9334e6', '#12b5cb', '#f9ab00', '#e52592']
// A row that just came in stands out this long.
export const FRESH_MS = 10000

export function colorOf(layer, index) {
  const s = layer.style
  const own = s && typeof s === 'object' && (s.color || s.stroke || s.fill)
  return typeof own === 'string' && /^#[0-9a-f]{3,8}$/i.test(own) ? own : PALETTE[index % PALETTE.length]
}

// The team's layers on a map of its own: no basemap yet (a map service's key is the team's to bring, ADR 0015).
export function MapView({ team, version, shown, visible, fresh, positions, names, focus, onPick }) {
  const box = useRef(null)
  const map = useRef(null)
  const ready = useRef(false)
  const fitted = useRef(false)
  const markers = useRef({})

  useEffect(() => {
    const dark = matchMedia('(prefers-color-scheme: dark)').matches
    map.current = new maplibregl.Map({
      container: box.current,
      style: { version: 8, sources: {}, layers: [{ id: 'bg', type: 'background', paint: { 'background-color': dark ? '#1b1d22' : '#eef1f4' } }] },
      center: [105, 35],
      zoom: 3,
      attributionControl: false,
    })
    map.current.addControl(new maplibregl.NavigationControl({ showCompass: true }), 'top-right')
    map.current.addControl(new maplibregl.ScaleControl(), 'bottom-left')
    // For the browser walks (e2e/), which ask the map what it has drawn.
    box.current.map = map.current
    map.current.on('load', () => {
      ready.current = true
      map.current.fire('geocrew:data')
    })
    return () => map.current.remove()
  }, [])

  // The layers as sources, redrawn when the data or what is shown changes.
  useEffect(() => {
    const m = map.current
    const draw = () => {
      if (!ready.current) return
      const boxes = []
      const drawn = []
      shown.forEach((l, i) => {
        if (!drawable(l)) return
        drawn.push(l)
        const now = Date.now()
        const features = rowsOf(team, l.id)
          .filter((r) => r.fields.geom)
          .map((r) => ({ type: 'Feature', id: undefined, geometry: r.fields.geom, properties: { row: r.id, fresh: (fresh[r.id] || 0) > now ? 1 : 0 } }))
        if (!fitted.current) for (const f of features) boxes.push(boxOf(f.geometry))
        const data = { type: 'FeatureCollection', features }
        const src = `layer-${l.id}`
        const color = colorOf(l, i)
        if (m.getSource(src)) m.getSource(src).setData(data)
        else {
          m.addSource(src, { type: 'geojson', data })
          m.addLayer({ id: `${src}-fill`, type: 'fill', source: src, filter: ['==', ['geometry-type'], 'Polygon'], paint: { 'fill-color': color, 'fill-opacity': 0.25 } })
          m.addLayer({ id: `${src}-line`, type: 'line', source: src, filter: ['!=', ['geometry-type'], 'Point'], paint: { 'line-color': color, 'line-width': 2 } })
          m.addLayer({
            id: `${src}-point`, type: 'circle', source: src, filter: ['==', ['geometry-type'], 'Point'],
            paint: {
              'circle-color': ['case', ['==', ['get', 'fresh'], 1], '#ffeb3b', color],
              'circle-radius': ['case', ['==', ['get', 'fresh'], 1], 9, 5],
              'circle-stroke-color': '#ffffff',
              'circle-stroke-width': 1.5,
            },
          })
          for (const kind of ['fill', 'line', 'point']) {
            m.on('click', `${src}-${kind}`, (e) => e.features[0] && onPick(e.features[0].properties.row))
            m.on('mouseenter', `${src}-${kind}`, () => (m.getCanvas().style.cursor = 'pointer'))
            m.on('mouseleave', `${src}-${kind}`, () => (m.getCanvas().style.cursor = ''))
          }
        }
        for (const kind of ['fill', 'line', 'point']) m.setLayoutProperty(`${src}-${kind}`, 'visibility', visible[l.id] === false ? 'none' : 'visible')
      })
      // Layers gone (deleted, or no longer this member's to see) leave the map.
      const keep = new Set(drawn.map((l) => `layer-${l.id}`))
      for (const src of Object.keys(m.getStyle().sources)) {
        if (keep.has(src)) continue
        for (const kind of ['fill', 'line', 'point']) if (m.getLayer(`${src}-${kind}`)) m.removeLayer(`${src}-${kind}`)
        m.removeSource(src)
      }
      const all = mainBox(boxes)
      if (all) {
        fitted.current = true
        m.fitBounds(all, { padding: Math.min(60, roomAround(box.current)), maxZoom: 15, duration: 0 })
      }
    }
    draw()
    m.on('geocrew:data', draw)
    return () => m.off('geocrew:data', draw)
  }, [team, version, visible, fresh])

  // Teammates where they last shared their position (protocol v1 10.3), with their names.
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
      mk.getElement().querySelector('.name').textContent = names[p.member] || p.nickname || ''
      mk.getElement().classList.toggle('stale', Date.now() - Date.parse(p.at) > 5 * 60000)
    }
    for (const [member, mk] of Object.entries(markers.current)) {
      if (!seen.has(member)) {
        mk.remove()
        delete markers.current[member]
      }
    }
  }, [positions, names])

  // A row chosen in the table: shown on the map.
  useEffect(() => {
    const r = focus && team.rows[focus]
    if (!r || !drawable(team.layers[r.layer] || {})) return
    const b = boxOf(r.fields.geom)
    if (b) map.current.fitBounds(b, { padding: roomAround(box.current), maxZoom: 17 })
  }, [focus])

  return <div ref={box} class="map" />
}

// The margin kept around what the map goes to: with a fixed one, a map as small as a phone's has no room left inside it,
// and MapLibre then does not move at all.
function roomAround(el) {
  return Math.min(120, Math.min(el.clientWidth, el.clientHeight) / 4)
}
