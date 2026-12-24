// What the tools lay on the map: how far a distance reaches round rows, and how thick points lie.
import { css } from './style.js'

const EARTH = 2 * Math.PI * 6378137
const RAD = Math.PI / 180
const across = (lon) => (lon + 180) / 360
const down = (lat) => 0.5 - Math.log(Math.tan(Math.PI / 4 + (Math.max(-85, Math.min(85, lat)) * RAD) / 2)) / (2 * Math.PI)

// The reach round rows, drawn by hand on a sheet over the map: everything in one solid colour, and the sheet as a whole seen
// through, so that where two reaches meet nothing is darker, as if they were one.
export class Reach {
  constructor(map) {
    this.map = map
    this.sheet = document.createElement('canvas')
    this.sheet.className = 'reach'
    this.paths = []
    this.draw = () => this.paint()
  }

  // [geometries] in degrees and [metres] round them; none takes the sheet away.
  show(geometries, metres) {
    this.map.off('render', this.draw)
    this.sheet.remove()
    this.paths = []
    if (!geometries?.length) return
    this.metres = metres
    for (const g of geometries) this.read(g)
    this.map.getCanvasContainer().insertBefore(this.sheet, this.map.getCanvas().nextSibling)
    this.map.on('render', this.draw)
    this.paint()
  }

  read({ type, coordinates: c }) {
    const path = (line) => this.paths.push([this.line(line)])
    const read = { Point: () => path([c]), MultiPoint: () => c.forEach((p) => path([p])), LineString: () => path(c), MultiLineString: () => c.forEach(path), Polygon: () => this.paths.push(c.map((r) => this.line(r, true))), MultiPolygon: () => c.forEach((p) => this.paths.push(p.map((r) => this.line(r, true)))) }
    read[type]?.()
  }

  line(points, closed) {
    return { xy: points.map(([lon, lat]) => [across(lon), down(lat)]), wide: 1 / (EARTH * Math.cos((points[0]?.[1] ?? 0) * RAD)), closed }
  }

  paint() {
    const { map, sheet } = this
    const [w, h] = [map.getCanvas().clientWidth, map.getCanvas().clientHeight]
    const ratio = Math.min(2, window.devicePixelRatio || 1)
    if (sheet.width !== Math.round(w * ratio) || sheet.height !== Math.round(h * ratio)) {
      sheet.width = Math.round(w * ratio)
      sheet.height = Math.round(h * ratio)
      sheet.style.width = `${w}px`
      sheet.style.height = `${h}px`
    }
    const pen = sheet.getContext('2d')
    const world = 512 * 2 ** map.getZoom()
    const centre = map.getCenter()
    const [cx, cy] = [across(centre.lng), down(centre.lat)]
    const turn = -map.getBearing() * RAD
    const [cos, sin] = [Math.cos(turn), Math.sin(turn)]
    // The map keeps its centre where its padding leaves the middle.
    const middle = map.project(centre)
    pen.setTransform(ratio, 0, 0, ratio, 0, 0)
    pen.clearRect(0, 0, w, h)
    pen.fillStyle = pen.strokeStyle = getComputedStyle(sheet).color
    pen.lineCap = pen.lineJoin = 'round'
    for (const lines of this.paths) {
      pen.beginPath()
      for (const { xy, closed } of lines) {
        xy.forEach(([x, y], i) => {
          const [dx, dy] = [(x - cx) * world, (y - cy) * world]
          const at = [middle.x + dx * cos - dy * sin, middle.y + dx * sin + dy * cos]
          if (i) pen.lineTo(...at)
          else pen.moveTo(...at)
          // A line of no length has no round ends in some browsers.
          if (xy.length === 1) pen.lineTo(at[0] + 0.01, at[1])
        })
        if (closed) pen.closePath()
      }
      pen.lineWidth = 2 * this.metres * lines[0].wide * world
      if (lines[0].closed) pen.fill('evenodd')
      pen.stroke()
    }
  }
}

// From few to many: see-through, then light to dark in one run of colours that also differ in how light they are.
export const HEAT = ['#ffffb2', '#fecc5c', '#fd8d3c', '#f03b20', '#bd0026']
const BIGGEST = 160 // pixels: a point's reach grows with the map no further than this

// Shows how thick [points] ({ at: [lon, lat], weight 0–1 }) lie, each reaching [metres] far; null takes it away.
export function heat(map, points, metres) {
  if (map.getLayer('heat')) map.removeLayer('heat')
  if (map.getSource('heat')) map.removeSource('heat')
  if (!points?.length) return
  map.addSource('heat', { type: 'geojson', data: { type: 'FeatureCollection', features: points.map(({ at, weight }) => ({ type: 'Feature', geometry: { type: 'Point', coordinates: at }, properties: { weight } })) } })
  const lat = points[Math.floor(points.length / 2)].at[1]
  const at0 = (metres * 512) / (EARTH * Math.cos(lat * RAD))
  const last = Math.min(22, Math.max(1, Math.log2(BIGGEST / at0)))
  map.addLayer({
    id: 'heat', type: 'heatmap', source: 'heat',
    paint: {
      'heatmap-weight': ['get', 'weight'],
      'heatmap-radius': ['interpolate', ['exponential', 2], ['zoom'], 0, Math.max(1, at0), last, Math.max(1, at0 * 2 ** last)],
      'heatmap-opacity': 0.75,
      'heatmap-color': ['interpolate', ['linear'], ['heatmap-density'], 0, 'rgba(255,255,178,0)', ...HEAT.flatMap((c, i) => [0.1 + i * 0.2, css(c)])],
    },
  }, 'shelf-lines')
}
