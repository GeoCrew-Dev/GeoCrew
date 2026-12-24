// Which rows lie within a distance of others: a buffer without its outline. Pure. Each pair is measured in a plane laid at
// the latitude of the one looked from, which over the distances asked for here (most MOST metres) is off by less than a
// thousandth.
import { inside } from './labels.js'

export const MOST = 50e3
const RAD = Math.PI / 180

// Metres in a degree of latitude and of longitude, at latitude [lat].
export function degreeAt(lat) {
  const s = Math.sin(lat * RAD)
  const w = Math.sqrt(1 - 0.0066943800229 * s * s)
  return { x: ((6378137 * Math.cos(lat * RAD)) / w) * RAD, y: ((6378137 * (1 - 0.0066943800229)) / w ** 3) * RAD }
}

// A geometry as its sides (a point is a side of no length), its areas, and where each of its parts begins: a part that no
// side comes near is wholly inside or wholly outside, and so is any corner of it.
function partsOf(g) {
  const [sides, areas, starts] = [[], [], []]
  const path = (line) => {
    starts.push(line[0])
    if (line.length === 1) sides.push([line[0], line[0]])
    for (let i = 1; i < line.length; i++) sides.push([line[i - 1], line[i]])
  }
  const polygon = (rings) => {
    if (!rings[0]?.length) return
    areas.push(rings)
    rings.forEach(path)
  }
  const c = g.coordinates
  const each = { Point: () => path([c]), MultiPoint: () => c.forEach((p) => path([p])), LineString: () => path(c), MultiLineString: () => c.forEach(path), Polygon: () => polygon(c), MultiPolygon: () => c.forEach(polygon) }[g.type]
  each?.()
  return { sides, areas, starts }
}

function pointToSide(p, a, b) {
  const [dx, dy] = [b[0] - a[0], b[1] - a[1]]
  const long = dx * dx + dy * dy
  const t = long === 0 ? 0 : Math.max(0, Math.min(1, ((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / long))
  return Math.hypot(p[0] - a[0] - t * dx, p[1] - a[1] - t * dy)
}

const turn = (a, b, c) => (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0])
const cross = (a, b, c, d) => turn(a, b, c) * turn(a, b, d) < 0 && turn(c, d, a) * turn(c, d, b) < 0

// How far apart two sides are, in metres.
function between([a, b], [c, d]) {
  const m = degreeAt((a[1] + b[1]) / 2)
  // From one corner on, or small differences drown in large numbers.
  const flat = ([x, y]) => [(x - a[0]) * m.x, (y - a[1]) * m.y]
  const [p, q, r, s] = [a, b, c, d].map(flat)
  if (cross(p, q, r, s)) return 0
  return Math.min(pointToSide(p, r, s), pointToSide(q, r, s), pointToSide(r, p, q), pointToSide(s, p, q))
}

// The rows among [others] within [metres] of any of [from]: both lists of { id, geometry }. The ids found; a row is not near itself.
export function within(from, others, metres) {
  const cell = Math.max(0.0005, (metres / 111e3) * 1.01)
  const grid = new Map()
  const wide = [] // sides over too many cells to note in each
  const areas = []
  const starts = []
  for (const { id, geometry } of from) {
    const parts = partsOf(geometry)
    for (const at of parts.starts) starts.push({ id, at })
    for (const rings of parts.areas) areas.push({ id, rings, box: boxOf(rings[0]) })
    for (const side of parts.sides) {
      const [x1, y1, x2, y2] = cells(side, cell, metres)
      if ((x2 - x1 + 1) * (y2 - y1 + 1) > 400) wide.push({ id, side })
      else
        for (let x = x1; x <= x2; x++)
          for (let y = y1; y <= y2; y++) {
            const key = `${x},${y}`
            const list = grid.get(key)
            if (list) list.push({ id, side })
            else grid.set(key, [{ id, side }])
          }
    }
  }
  const found = []
  for (const { id, geometry } of others) {
    const parts = partsOf(geometry)
    if (near(id, parts)) found.push(id)
  }
  return found

  function near(id, parts) {
    // Inside an area, or an area round something looked from: near, however far its edge is.
    if (areas.some((a) => a.id !== id && parts.starts.some((at) => holds(a.box, at) && inside(a.rings, at)))) return true
    if (parts.areas.some((rings) => { const box = boxOf(rings[0]); return starts.some((s) => s.id !== id && holds(box, s.at) && inside(rings, s.at)) })) return true
    for (const side of parts.sides) {
      const close = (c) => c.id !== id && between(c.side, side) <= metres
      if (wide.some(close)) return true
      const [x1, y1, x2, y2] = cells(side, cell, 0)
      if ((x2 - x1 + 1) * (y2 - y1 + 1) > grid.size) {
        for (const list of grid.values()) if (list.some(close)) return true
      } else for (let x = x1; x <= x2; x++) for (let y = y1; y <= y2; y++) if (grid.get(`${x},${y}`)?.some(close)) return true
    }
    return false
  }
}

function boxOf(ring) {
  return ring.reduce((b, [x, y]) => [Math.min(b[0], x), Math.min(b[1], y), Math.max(b[2], x), Math.max(b[3], y)], [Infinity, Infinity, -Infinity, -Infinity])
}
const holds = (b, p) => p[0] >= b[0] && p[0] <= b[2] && p[1] >= b[1] && p[1] <= b[3]

// The cells a side touches, with [metres] of room round it.
function cells([a, b], cell, metres) {
  const lat = Math.min(89, Math.max(Math.abs(a[1]), Math.abs(b[1])) + metres / 111e3)
  const m = degreeAt(lat)
  const [dx, dy] = [metres / m.x, (metres / m.y) * 1.01]
  return [Math.min(a[0], b[0]) - dx, Math.min(a[1], b[1]) - dy, Math.max(a[0], b[0]) + dx, Math.max(a[1], b[1]) + dy].map((v) => Math.floor(v / cell))
}
