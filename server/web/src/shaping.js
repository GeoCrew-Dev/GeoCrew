// A shape being drawn or changed on the MapLibre map: its corners to drag, a smaller handle halfway along each stretch to
// put one in, and the shape itself under them.
import * as maplibregl from 'maplibre-gl'
import { t } from './i18n.js'
import { geometryOf, handlesOf, inserted, moved, without } from './shape.js'

// Handles are elements of the page: with more of them than this in sight, the map is to be zoomed in first.
export const MOST_HANDLES = 200
const none = { type: 'FeatureCollection', features: [] }

export class Shaping {
  // [colour] is that of what is being drawn. [heard]() gives what is listened to now: { onShape(shape, step), onCorner(corner, few),
  // onMany(bool) }. Changes with the same [step] are one to take back; [few]: the corner stays, as there would be too few.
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
    const begun = shape && !this.shape
    if (!shape) this.next = null
    this.shape = shape
    this.corner = corner
    this.draw(shape)
    this.place()
    // Begun with the keyboard, the button that did it is gone: on with the first corner, or on the map to draw one.
    if (begun && document.activeElement === document.body) (this.handles[0]?.getElement() ?? this.map.getCanvas()).focus({ preventScroll: true })
  }

  draw(shape) {
    const lines = !shape ? [] : geometryOf(shape) ? [geometryOf(shape)] : shape.paths.filter((p) => p.corners.length > 1).map((p) => ({ type: 'LineString', coordinates: p.corners.map((c) => c.at) }))
    this.map.getSource('shaping').setData(lines.length ? { type: 'FeatureCollection', features: lines.map((geometry) => ({ type: 'Feature', properties: {}, geometry })) } : none)
  }

  place() {
    // One held down stays the same element until it is let go: made anew under the pointer, it would not come along.
    this.late = Boolean(this.gripped && this.shape)
    if (this.late) return
    // The one in hand is made anew with the others, and stays in hand; after a change it is the corner changed, unless the
    // keyboard has gone on to another meanwhile.
    const now = document.activeElement
    const on = this.handles.find((h) => h.getElement() === now)
    if (now !== document.body && now !== this.next?.from) this.next = null
    const held = this.next?.name ?? on?.name
    for (const h of this.handles) h.remove()
    this.handles = []
    if (!this.shape) return
    const seen = this.map.getBounds()
    const inSight = (at) => seen.contains(at) || seen.contains([at[0] + 360, at[1]]) || seen.contains([at[0] - 360, at[1]])
    const all = handlesOf(this.shape).filter((h) => inSight(h.at))
    const many = all.filter((h) => h.kind === 'corner').length > MOST_HANDLES
    this.heard().onMany(many)
    if (many) return
    // Only where there is room for one between its corners.
    const apart = (h) => {
      const own = this.shape.paths[h.path].corners
      const [a, b] = [own[h.k - 1], own[h.k % own.length]].map((x) => this.map.project(x.at))
      return Math.hypot(a.x - b.x, a.y - b.y) > 36
    }
    for (const h of all) if (h.kind === 'corner' || apart(h)) this.handle(h)
    const again = this.handles.find((h) => h.name === held)
    if (again) this.next = null
    again?.getElement().focus({ preventScroll: true })
  }

  // A handle on corner [k] of a path, or halfway to it from the one before, where a new one goes in: dragged, the shape
  // changes with the place it is let go at.
  handle({ kind, path, k, at }) {
    const corner = { path, k }
    const change = (to) => (kind === 'corner' ? moved(this.shape, path, k, to) : inserted(this.shape, path, k, to))
    const el = document.createElement('button')
    const chosen = kind === 'corner' && this.corner?.path === path && this.corner.k === k
    const says = kind === 'corner' ? t('corner', { n: k + 1 }) : t('newCorner')
    el.className = `handle ${kind}${chosen ? ' on' : ''}`
    el.title = says
    el.setAttribute('aria-label', says)
    const marker = new maplibregl.Marker({ element: el, draggable: true }).setLngLat(at).addTo(this.map)
    marker.name = nameOf(kind, path, k)
    const here = () => {
      const p = marker.getLngLat()
      return [p.lng, p.lat]
    }
    let dragged = false
    el.addEventListener('pointerdown', (e) => {
      this.gripped = true
      // All of the press goes to the handle: let go over the card or beside the map, the map would not hear of it.
      if (e.isTrusted) el.setPointerCapture(e.pointerId)
      const letGo = () => {
        for (const e of ['pointerup', 'pointercancel']) window.removeEventListener(e, letGo, true)
        // After the click or the end of the drag, which come of the same press.
        setTimeout(() => {
          this.gripped = false
          if (this.late) this.place()
        })
      }
      for (const e of ['pointerup', 'pointercancel']) window.addEventListener(e, letGo, true)
    })
    const done = (step) => {
      el.focus({ preventScroll: true })
      this.next = { name: nameOf('corner', path, k), from: el }
      this.heard().onShape(change(here()), step)
      this.heard().onCorner(corner)
    }
    marker.on('drag', () => {
      dragged = true
      this.draw(change(here()))
    })
    marker.on('dragend', () => done())
    el.addEventListener('click', (e) => {
      e.stopPropagation()
      if (dragged) return
      if (kind === 'middle') done()
      else this.heard().onCorner(chosen ? null : corner)
    })
    // With the keyboard: the arrows move it by a little, with Shift by more; Delete takes a corner out.
    el.addEventListener('keydown', (e) => {
      if (kind === 'corner' && (e.key === 'Delete' || e.key === 'Backspace') && this.shape.paths[path].kind !== 'point') {
        e.preventDefault()
        e.stopPropagation()
        const left = without(this.shape, path, k)
        if (!left) return this.heard().onCorner(corner, true)
        const next = Math.max(0, k - 1)
        this.next = { name: nameOf('corner', path, next), from: el }
        this.heard().onShape(left)
        return this.heard().onCorner({ path, k: next })
      }
      const way = { ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1] }[e.key]
      if (!way) return
      e.preventDefault()
      e.stopPropagation()
      const step = e.shiftKey ? 10 : 1
      const p = this.map.project(marker.getLngLat())
      const to = { x: p.x + way[0] * step, y: p.y + way[1] * step }
      marker.setLngLat(this.map.unproject([to.x, to.y]))
      done(`keys ${path} ${k}`)
      // At the edge the map comes along: a corner out of sight could not be moved back.
      const box = this.map.getCanvas()
      const out = (v, size) => (v < EDGE ? v - EDGE : v > size - EDGE ? v - size + EDGE : 0)
      const by = [out(to.x, box.clientWidth), out(to.y, box.clientHeight)]
      if (by[0] || by[1]) this.map.panBy(by, { duration: 0 })
    })
    this.handles.push(marker)
  }
}

// How near the edge of the map a corner moved with the keyboard may come.
const EDGE = 40
const nameOf = (kind, path, k) => `${kind} ${path} ${k}`
