// Coordinate systems (ADR 0023): from a layer's own coordinates, east then north (protocol v1 7.1), to the longitude and
// latitude the web map draws in, and back. The phone does this with PROJ; test/crs.test.js holds this against it.
import proj4 from 'proj4'

const LONLAT = '+proj=longlat +ellps=GRS80 +no_defs'

// Longitude and latitude that go onto the map as they are, as on the phone: CGCS2000 and what is within a metre of it, and
// the two old Chinese datums, for which PROJ knows no shift that holds beyond a few places.
const DEGREES = new Set([4326, 4490, 4610, 4214, 4555, 4269, 4258, 3824])

// The Gauss-Krüger systems of China, by datum, as runs of EPSG codes: [first code, how many, first meridian, degrees from
// one to the next, first zone where the easting has the zone in front].
const GAUSS = [
  // CGCS2000
  ['+ellps=GRS80', [4491, 11, 75, 6, 13], [4502, 11, 75, 6], [4513, 21, 75, 3, 25], [4534, 21, 75, 3]],
  // Xian 1980
  ['+a=6378140 +rf=298.257', [2327, 11, 75, 6, 13], [2338, 11, 75, 6], [2349, 21, 75, 3, 25], [2370, 21, 75, 3]],
  // Beijing 1954, then New Beijing
  ['+ellps=krass', [21413, 11, 75, 6, 13], [21453, 11, 75, 6], [2401, 21, 75, 3, 25], [2422, 21, 75, 3]],
  ['+ellps=krass', [4568, 11, 75, 6, 13], [4579, 11, 75, 6], [4652, 5, 75, 3, 25], [4766, 16, 90, 3, 30], [4782, 19, 75, 3], [4812, 1, 132, 3], [4822, 1, 135, 3]],
]

const HONG_KONG = '+ellps=intl +towgs84=-162.619,-276.959,-161.764,0.067753,-2.24365,-1.15883,-1.09425'

const OTHERS = {
  3857: '+proj=merc +a=6378137 +b=6378137 +lat_ts=0 +lon_0=0 +x_0=0 +y_0=0 +k=1',
  3395: '+proj=merc +lon_0=0 +k=1 +x_0=0 +y_0=0 +ellps=WGS84',
  4611: `+proj=longlat ${HONG_KONG}`,
  2326: `+proj=tmerc +lat_0=22.31213333333334 +lon_0=114.1785555555556 +k=1 +x_0=836694.05 +y_0=819069.8 ${HONG_KONG}`,
  3825: '+proj=tmerc +lat_0=0 +lon_0=119 +k=0.9999 +x_0=250000 +y_0=0 +ellps=GRS80',
  3826: '+proj=tmerc +lat_0=0 +lon_0=121 +k=0.9999 +x_0=250000 +y_0=0 +ellps=GRS80',
}

// What EPSG:[code] is, as proj4 reads it; null for one that is not known here.
export function parametersOf(code) {
  if (DEGREES.has(code)) return LONLAT
  if (OTHERS[code]) return OTHERS[code]
  if ((code > 32600 && code <= 32660) || (code > 32700 && code <= 32760)) return `+proj=utm +zone=${code % 100}${code > 32700 ? ' +south' : ''} +ellps=WGS84`
  for (const [ellipsoid, ...runs] of GAUSS) {
    for (const [first, count, meridian, step, zone] of runs) {
      const n = code - first
      if (n < 0 || n >= count) continue
      return `+proj=tmerc +lat_0=0 +lon_0=${meridian + n * step} +k=1 +x_0=${zone ? (zone + n) * 1e6 + 500000 : 500000} +y_0=0 ${ellipsoid}`
    }
  }
  return null
}

// The datums a WKT may be on: those the map takes as they are. One on another datum lies some hundred metres off unless it
// says how to get to WGS 84 itself, so it is not drawn rather than drawn in the wrong place.
const KNOWN_DATUM = /^(D_)?(unknown|China[ _]?(Geodetic|2000)|CGCS[ _]?2000|WGS[ _]?(19)?84|World Geodetic System 1984|ITRF|Taiwan Datum 1997|TWD97|ETRS|European Terrestrial|(New )?Beijing|Xian)/i
const OWN_SHIFTS = /TOWGS84\s*\[|^\s*BOUNDCRS\s*\[/i

function readable(wkt) {
  if (OWN_SHIFTS.test(wkt)) return true
  const datum = /(?:DATUM|ENSEMBLE)\s*\[\s*"([^"]*)"/i.exec(wkt)
  return !!datum && KNOWN_DATUM.test(datum[1])
}

const known = new Map()

// How to go between the coordinates of [crs] ("EPSG:4547", or WKT) and longitude and latitude: { forward, inverse, degrees },
// each taking [x, y] and giving [x, y]; null for a system that cannot be drawn here.
export function projection(crs) {
  const key = String(crs ?? '').trim()
  if (known.has(key)) return known.get(key)
  let found = null
  const code = /^EPSG:(\d+)$/i.exec(key)
  if (code || /^OGC:CRS84$/i.test(key)) {
    const text = code ? parametersOf(Number(code[1])) : LONLAT
    if (text === LONLAT) found = { forward: ([x, y]) => [x, y], inverse: ([x, y]) => [x, y], degrees: true }
    else if (text) found = through(text)
  } else if (readable(key)) {
    try {
      found = through(key)
      // One that can be read may still name a projection that comes to nothing.
      if (!found.inverse([105, 35]).every(Number.isFinite)) found = null
    } catch {
      found = null
    }
  }
  known.set(key, found)
  return found
}

function through(text) {
  // proj4 leaves the shifts out unless both ends have them: this end is WGS 84, a few centimetres from CGCS2000.
  const p = proj4(text, 'WGS84')
  return { forward: (xy) => p.forward([xy[0], xy[1]]), inverse: (xy) => p.inverse([xy[0], xy[1]]), degrees: false }
}

// [geometry] with every position through [move], heights left out; null for one that is empty or has a position off the
// earth, as metres taken for degrees are.
export function toMap(geometry, move) {
  let any = false
  const walk = (c) => {
    if (!Array.isArray(c)) throw OFF
    if (c.length && typeof c[0] !== 'object') {
      const [x, y] = move(c)
      if (!(Math.abs(x) <= 360 && Math.abs(y) <= 90)) throw OFF
      any = true
      return [x, y]
    }
    return c.map(walk)
  }
  const turn = (g) => (g.geometries ? { type: g.type, geometries: g.geometries.map(turn) } : { type: g.type, coordinates: walk(g.coordinates) })
  try {
    const out = turn(geometry)
    return any ? out : null
  } catch (e) {
    if (e !== OFF) throw e
    return null
  }
}

const OFF = new Error('off the earth')
