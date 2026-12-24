// Where rows lie on the web map: their geometry in longitude and latitude. Pure.
import { projection, toMap } from './crs.js'

// Worked out once for each row; a row that changes comes as a new object (team.js).
const found = new WeakMap()

export function drawable(layer) {
  return layer.geometry !== 'None' && projection(layer.crs) !== null
}

// The geometry of [row] of [layer] on the map; null for one without a place, or with one off the earth.
export function placeOf(layer, row) {
  let g = found.get(row)
  if (g === undefined) {
    const p = row.fields.geom ? projection(layer.crs) : null
    g = p ? toMap(row.fields.geom, p.forward) : null
    found.set(row, g)
  }
  return g
}

// How many of [rows] have a position that cannot be on the earth, so that the map leaves them out.
export function offEarth(layer, rows) {
  if (!drawable(layer)) return 0
  let n = 0
  for (const r of rows) if (hasPosition(r.fields.geom) && !placeOf(layer, r)) n++
  return n
}

function hasPosition(g) {
  if (!g) return false
  if (g.geometries) return g.geometries.some(hasPosition)
  return Array.isArray(g.coordinates) && g.coordinates.length > 0
}

// What to call a coordinate system: its code, or the name its WKT begins with.
export function crsName(crs) {
  const text = String(crs ?? '')
  return (text.includes('[') && /"([^"]+)"/.exec(text)?.[1]) || text.slice(0, 40)
}
