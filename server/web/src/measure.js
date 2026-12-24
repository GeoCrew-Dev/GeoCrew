// How far, how big and which way on the ellipsoid (GRS 80, as CGCS2000 and WGS 84 have it). Pure; coordinates are degrees.
// test/measure.test.js holds it against GeographicLib by way of pyproj.
const A = 6378137
const F = 1 / 298.257222101
const B = A * (1 - F)
const E2 = F * (2 - F)
const E = Math.sqrt(E2)
const RAD = Math.PI / 180

// The way from [p] to [q]: { metres, bearing } with the bearing in degrees from north, by Vincenty's inverse formula. Where it
// does not settle, at places almost opposite each other on the earth, the sphere's answer has to do.
export function wayTo([lon1, lat1], [lon2, lat2]) {
  const L = (((lon2 - lon1 + 540) % 360) - 180) * RAD
  const [u1, u2] = [Math.atan((1 - F) * Math.tan(lat1 * RAD)), Math.atan((1 - F) * Math.tan(lat2 * RAD))]
  const [s1, c1, s2, c2] = [Math.sin(u1), Math.cos(u1), Math.sin(u2), Math.cos(u2)]
  let lambda = L
  for (let i = 0; i < 100; i++) {
    const [sl, cl] = [Math.sin(lambda), Math.cos(lambda)]
    const sinSigma = Math.hypot(c2 * sl, c1 * s2 - s1 * c2 * cl)
    if (sinSigma === 0) return { metres: 0, bearing: 0 }
    const cosSigma = s1 * s2 + c1 * c2 * cl
    const sigma = Math.atan2(sinSigma, cosSigma)
    const sinAlpha = (c1 * c2 * sl) / sinSigma
    const cos2 = 1 - sinAlpha ** 2
    const mid = cos2 === 0 ? 0 : cosSigma - (2 * s1 * s2) / cos2
    const C = (F / 16) * cos2 * (4 + F * (4 - 3 * cos2))
    const before = lambda
    lambda = L + (1 - C) * F * sinAlpha * (sigma + C * sinSigma * (mid + C * cosSigma * (2 * mid ** 2 - 1)))
    if (Math.abs(lambda - before) > 1e-12) continue
    const k = (cos2 * (A ** 2 - B ** 2)) / B ** 2
    const a = 1 + (k / 16384) * (4096 + k * (-768 + k * (320 - 175 * k)))
    const b = (k / 1024) * (256 + k * (-128 + k * (74 - 47 * k)))
    const d = b * sinSigma * (mid + (b / 4) * (cosSigma * (2 * mid ** 2 - 1) - (b / 6) * mid * (4 * sinSigma ** 2 - 3) * (4 * mid ** 2 - 3)))
    const bearing = Math.atan2(c2 * Math.sin(lambda), c1 * s2 - s1 * c2 * Math.cos(lambda)) / RAD
    return { metres: B * a * (sigma - d), bearing: (bearing + 360) % 360 }
  }
  const h = Math.sin(((lat2 - lat1) * RAD) / 2) ** 2 + Math.cos(lat1 * RAD) * Math.cos(lat2 * RAD) * Math.sin(L / 2) ** 2
  return { metres: 2 * 6371008.8 * Math.asin(Math.min(1, Math.sqrt(h))), bearing: 0 }
}

export const pathLength = (points) => points.slice(1).reduce((sum, p, i) => sum + wayTo(points[i], p).metres, 0)

// Half of the authalic latitude's tangent: areas on the sphere of the ellipsoid's area are the ellipsoid's.
const q = (lat) => {
  const s = Math.sin(lat * RAD)
  return (1 - E2) * (s / (1 - E2 * s * s) - Math.log((1 - E * s) / (1 + E * s)) / (2 * E))
}
const POLE = q(90)
const R2 = (A * A * POLE) / 2

// The area inside a ring of corners, in square metres, whichever way round they go and whether or not the first comes again.
export function ringArea(ring) {
  let excess = 0
  for (let i = 0; i < ring.length; i++) {
    const [[x1, y1], [x2, y2]] = [ring[i], ring[(i + 1) % ring.length]]
    const [t1, t2] = [y1, y2].map((y) => Math.tan(Math.asin(Math.max(-1, Math.min(1, q(y) / POLE))) / 2))
    const dx = (((x2 - x1 + 540) % 360) - 180) * RAD
    excess += 2 * Math.atan2(Math.tan(dx / 2) * (t1 + t2), 1 + t1 * t2)
  }
  return Math.abs(excess) * R2
}

// Whether the way round [ring] crosses itself: the area of such a one says nothing. Corners that only touch do not cross.
export function crosses(ring) {
  const near = ring[0]?.[0] ?? 0
  const all = ring.map(([x, y]) => [((((x - near + 540) % 360) + 360) % 360) - 180, y])
  const p = all.filter((c, i) => { const q = all[(i + 1) % all.length]; return c[0] !== q[0] || c[1] !== q[1] })
  const side = ([ax, ay], [bx, by], [cx, cy]) => Math.sign((bx - ax) * (cy - ay) - (by - ay) * (cx - ax))
  for (let i = 0; i < p.length; i++) {
    const [a, b] = [p[i], p[(i + 1) % p.length]]
    for (let j = i + 2; j < p.length; j++) {
      const [c, d] = [p[j], p[(j + 1) % p.length]]
      if (side(a, b, c) * side(a, b, d) < 0 && side(c, d, a) * side(c, d, b) < 0) return true
    }
  }
  return false
}

const round = (n, digits) => Number(n.toFixed(digits))
// Whole and half things as people say them: { n, unit } with the unit a word's name.
export function lengthIn(metres) {
  if (metres < 1000) return { n: round(metres, metres < 10 ? 2 : 1), unit: 'metres' }
  return { n: round(metres / 1000, metres < 100e3 ? 3 : 1), unit: 'kilometres' }
}

// Fields and plots go by the hectare; a map sheet by the square kilometre.
export function areaIn(m2) {
  if (m2 < 10e3) return [{ n: round(m2, m2 < 100 ? 1 : 0), unit: 'squareMetres' }]
  if (m2 < 1e6) return [{ n: round(m2 / 10e3, 3), unit: 'hectares' }, { n: Math.round(m2), unit: 'squareMetres' }]
  return [{ n: round(m2 / 1e6, 3), unit: 'squareKilometres' }, { n: round(m2 / 10e3, 1), unit: 'hectares' }]
}
