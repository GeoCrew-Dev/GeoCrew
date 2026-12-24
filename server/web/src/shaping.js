// A shape being drawn or changed on the MapLibre map: its corners to drag, a smaller handle halfway along each stretch to
// put one in, and the shape itself under them.
import * as maplibregl from 'maplibre-gl'
import { t } from './i18n.js'
import { geometryOf, inserted, middles, moved } from './shape.js'

// Handles are elements of the page: with more of them than this in sight, the map is to be zoomed in first.
export const MOST_HANDLES = 200
const none = { type: 'FeatureCollection', features: [] }

export class Shaping {
  // [colour] is that of what is being drawn. [heard]() gives what is listened to now: { onShape(shape), onCorner(corner), onMany(bool) }.
  constructor(map, colour, heard) {
    this.map = map
    this.heard = heard
    this.handles = []
    map.addSource('shaping', { type: 'geojson', data: none })
    map.addLayer({ id: 'shaping-area', type: 'fill', source: 'shaping', filter: ['==', ['geometry-type'], 'Polygon'], paint: { 'fill-color': colour, 'fill-opacity': 0.2 } })
    map.addLayer({ id: 'shaping-line', type: 'line', source: 'shaping', filter: ['!=', ['geometry-type'], 'Point'], paint: { 'line-color': colour, 'line-width': 3 } })
    map.on('moveend', () => this.shape && this.place())
  }

  // Shows [shape] with [corner], { path, k }, the chosen one; null takes it off the map.
  show(shape, corner) {
    this.shape = shape
    this.corner = corner
    this.draw(shape)
    this.place()
  }

  draw(shape) {
    const lines = !shape ? [] : geometryOf(shape) ? [geometryOf(shape)] : shape.paths.filter((p) => p.corners.length > 1).map((p) => ({ type: 'LineString', coordinates: p.corners.map((c) => c.at) }))
    this.map.getSource('shaping').setData(lines.length ? { type: 'FeatureCollection', features: lines.map((geometry) => ({ type: 'Feature', properties: {}, geometry })) } : none)
  }

  place() {
    for (const h of this.handles) h.remove()
    this.handles = []
    if (!this.shape) return
    const seen = this.map.getBounds()
    const inSight = (at) => seen.contains(at) || seen.contains([at[0] + 360, at[1]]) || seen.contains([at[0] - 360, at[1]])
    const corners = this.shape.paths.flatMap((p, path) => p.corners.map((c, k) => ({ path, k, at: c.at }))).filter((c) => inSight(c.at))
    const many = corners.length > MOST_HANDLES
    this.heard().onMany(many)
    if (many) return
    for (const c of corners) this.handle('corner', c.at, t('corner', { n: c.k + 1 }), (at) => moved(this.shape, c.path, c.k, at), c)
    // Only where there is room for one between its corners.
    const apart = (m) => {
      const own = this.shape.paths[m.path].corners
      const [a, b] = [own[m.before - 1], own[m.before % own.length]].map((x) => this.map.project(x.at))
      return Math.hypot(a.x - b.x, a.y - b.y) > 36
    }
    for (const m of middles(this.shape)) if (inSight(m.at) && apart(m)) this.handle('middle', m.at, t('newCorner'), (at) => inserted(this.shape, m.path, m.before, at), { path: m.path, k: m.before })
  }

  // A handle at [at]: dragged, the shape is what [change] makes of the place it is let go at.
  handle(kind, at, name, change, corner) {
    const el = document.createElement('button')
    const chosen = kind === 'corner' && this.corner?.path === corner.path && this.corner.k === corner.k
    el.className = `handle ${kind}${chosen ? ' on' : ''}`
    el.title = name
    el.setAttribute('aria-label', name)
    const marker = new maplibregl.Marker({ element: el, draggable: true }).setLngLat(at).addTo(this.map)
    const here = () => {
      const p = marker.getLngLat()
      return [p.lng, p.lat]
    }
    let dragged = false
    const done = () => {
      this.heard().onShape(change(here()))
      this.heard().onCorner(corner)
    }
    marker.on('drag', () => {
      dragged = true
      this.draw(change(here()))
    })
    marker.on('dragend', done)
    el.addEventListener('click', (e) => {
      e.stopPropagation()
      if (dragged) return
      if (kind === 'middle') done()
      else this.heard().onCorner(chosen ? null : corner)
    })
    // With the keyboard: the arrows move it by a little, with Shift by more.
    el.addEventListener('keydown', (e) => {
      const way = { ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1] }[e.key]
      if (!way) return
      e.preventDefault()
      e.stopPropagation()
      const step = e.shiftKey ? 10 : 1
      const p = this.map.project(marker.getLngLat())
      marker.setLngLat(this.map.unproject([p.x + way[0] * step, p.y + way[1] * step]))
      done()
    })
    this.handles.push(marker)
    // The one being moved with the keyboard is made anew each time, and is still the one in hand.
    if (chosen && document.activeElement === document.body) el.focus({ preventScroll: true })
  }
}
