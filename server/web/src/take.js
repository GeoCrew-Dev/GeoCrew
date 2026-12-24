// What may be taken out of the team's data into a file or onto paper (protocol v1 4.9), and the files. Pure.
import { csvOf } from './stats.js'

// Whose rows of layer [id] a member may take: 'all', 'own' or 'none'. Without export_data nothing; else what their phone
// may keep for good: everything, or only what they collected themselves.
export function mayTake(access, id) {
  if (!access) return 'none'
  if (access.leader) return 'all'
  if (access.permissions?.export_data !== true) return 'none'
  return { all: 'all', team: 'own', own: 'own' }[access.layers?.[id]?.keep_rows] ?? 'none'
}

// Whether what a member sees of a layer is all theirs to take: everything, or their own when they see no one else's.
export const takesAllSeen = (access, id) => mayTake(access, id) === 'all' || (mayTake(access, id) === 'own' && access.layers[id].view_rows === 'own')

export const taken = (access, id, rows, me) => ({ all: rows, own: rows.filter((r) => r.owner === me), none: [] })[mayTake(access, id)]

// The names fields go by in a file, by id: as they are, and told apart where two are called the same or as one of [more].
export function namesOf(fields, more) {
  const used = new Set(more.map((n) => n.toLowerCase()))
  const out = {}
  for (const f of fields) {
    let name = f.name
    for (let i = 2; used.has(name.toLowerCase()); i++) name = `${f.name}_${i}`
    used.add(name.toLowerCase())
    out[f.id] = name
  }
  return out
}

const time = (ms) => (Number.isFinite(ms) ? new Date(ms).toISOString() : null)

// A row's place in degrees with the heights it was collected with, which the map leaves out.
function risen(layer, row, placeOf) {
  const place = placeOf(layer, row)
  const lift = (to, from) => (typeof to[0] === 'number' ? (Number.isFinite(from?.[2]) ? [to[0], to[1], from[2]] : to) : to.map((c, i) => lift(c, from?.[i])))
  const turn = (g, from) => (g.geometries ? { ...g, geometries: g.geometries.map((x, i) => turn(x, from?.geometries?.[i])) } : { ...g, coordinates: lift(g.coordinates, from?.coordinates) })
  return place && turn(place, row.fields.geom)
}

// Rows as GeoJSON (RFC 7946: longitude and latitude, outlines against the clock), a value of each field under its name.
// [placeOf] gives a row's geometry in degrees, [words] the names of who collected it and when, [names] the members.
export function geoJsonOf(layer, rows, { placeOf, words, names }) {
  const called = namesOf(layer.fields, [words.owner, words.made])
  return JSON.stringify({
    type: 'FeatureCollection',
    name: layer.name,
    features: rows.map((r) => ({
      type: 'Feature',
      id: r.id,
      geometry: rightHanded(risen(layer, r, placeOf)),
      properties: { ...Object.fromEntries(layer.fields.map((f) => [called[f.id], r.fields[f.id] ?? null])), [words.owner]: names[r.owner] ?? null, [words.made]: time(r.made) },
    })),
  })
}

function rightHanded(g) {
  if (!g) return null
  const wind = (rings) => rings.map((ring, i) => (area(ring) > 0 === (i === 0) ? ring : [...ring].reverse()))
  if (g.type === 'Polygon') return { ...g, coordinates: wind(g.coordinates) }
  if (g.type === 'MultiPolygon') return { ...g, coordinates: g.coordinates.map(wind) }
  return g
}
// Counted from a corner, as the products are large and their differences small.
const area = (ring) => ring.reduce((sum, [x, y], i) => { const [u, v] = ring[(i + 1) % ring.length]; const [a, b] = ring[0]; return sum + (x - a) * (v - b) - (u - a) * (y - b) }, 0)

// Rows as a table for a spreadsheet: every field, who and when, and for points their longitude and latitude,
// and height when any has one.
export function tableOf(layer, rows, { placeOf, words, names, timeText }) {
  const points = /^Point$/.test(layer.geometry)
  const high = points && rows.some((r) => risen(layer, r, placeOf)?.coordinates.length > 2)
  const more = [words.owner, words.made, ...(points ? [words.lon, words.lat] : []), ...(high ? [words.height] : [])]
  const called = namesOf(layer.fields, more)
  const cell = (f, v) => (v === null || v === undefined ? null : typeof v === 'object' ? JSON.stringify(v) : typeof v === 'boolean' ? (v ? words.yes : words.no) : f.type === 'datetime' && !Number.isNaN(Date.parse(v)) ? timeText(Date.parse(v)) : v)
  return csvOf([
    [...layer.fields.map((f) => called[f.id]), ...more],
    ...rows.map((r) => {
      const at = points ? risen(layer, r, placeOf)?.coordinates : null
      return [...layer.fields.map((f) => cell(f, r.fields[f.id])), names[r.owner] ?? null, timeText(r.made), ...(points ? [at?.[0] ?? null, at?.[1] ?? null] : []), ...(high ? [at?.[2] ?? null] : [])]
    }),
  ])
}

// A name a file can have on any computer.
export const fileName = (name, end) => `${name.replace(/[\\/:*?"<>|\u0000-\u001f]/g, '_').trim().slice(0, 80) || 'geocrew'}.${end}`

export function saveAs(text, type, name) {
  const a = document.createElement('a')
  a.href = URL.createObjectURL(new Blob([text], { type }))
  a.download = name
  a.click()
  setTimeout(() => URL.revokeObjectURL(a.href), 1000)
}
