import { useEffect, useRef } from 'preact/hooks'
import * as maplibregl from 'maplibre-gl'
import 'maplibre-gl/dist/maplibre-gl.css'
import workerUrl from 'maplibre-gl/dist/maplibre-gl-worker.mjs?url'
import { drawable } from './data.js'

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
export function MapView({ layers, rows, visible, fresh, positions, names, focus, onPick }) {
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
      const shown = Object.values(layers).filter((l) => !l.deleted && drawable(l))
      const bounds = new maplibregl.LngLatBounds()
      shown.forEach((l, i) => {
        const now = Date.now()
        const features = Object.values(rows)
          .filter((r) => r.layer === l.id && !r.deleted && r.fields.geom)
          .map((r) => ({ type: 'Feature', id: undefined, geometry: r.fields.geom, properties: { row: r.id, fresh: (fresh[r.id] || 0) > now ? 1 : 0 } }))
        features.forEach((f) => extend(bounds, f.geometry))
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
      const keep = new Set(shown.map((l) => `layer-${l.id}`))
      for (const src of Object.keys(m.getStyle().sources)) {
        if (keep.has(src)) continue
        for (const kind of ['fill', 'line', 'point']) if (m.getLayer(`${src}-${kind}`)) m.removeLayer(`${src}-${kind}`)
        m.removeSource(src)
      }
      if (!fitted.current && !bounds.isEmpty()) {
        fitted.current = true
        m.fitBounds(bounds, { padding: 60, maxZoom: 15, duration: 0 })
      }
    }
    draw()
    m.on('geocrew:data', draw)
    return () => m.off('geocrew:data', draw)
  }, [layers, rows, visible, fresh])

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
    const r = focus && rows[focus]
    if (!r || !r.fields.geom || !drawable(layers[r.layer] || {})) return
    const b = new maplibregl.LngLatBounds()
    extend(b, r.fields.geom)
    if (!b.isEmpty()) map.current.fitBounds(b, { padding: 120, maxZoom: 17 })
  }, [focus])

  return <div ref={box} class="map" />
}

function extend(bounds, g) {
  const walk = (c) => {
    if (typeof c[0] === 'number') {
      if (Number.isFinite(c[0]) && Number.isFinite(c[1]) && Math.abs(c[0]) <= 180 && Math.abs(c[1]) <= 90) bounds.extend([c[0], c[1]])
    } else c.forEach(walk)
  }
  if (g && g.coordinates) walk(g.coordinates)
  if (g && g.geometries) g.geometries.forEach((x) => extend(bounds, x))
}
