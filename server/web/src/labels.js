// Where the labels of lines and areas go, as the phone places them (MapLabels.kt). Pure; coordinates are degrees.

const REPEAT_METRES = 2000
const MOST_REPEATS = 7
const METRES_PER_DEGREE = 111320

// Lengths in degrees, the longitude shrunk by the latitude's cosine: near enough to choose and place by.
function shrink(line) {
  return Math.cos(((line.reduce((sum, p) => sum + p[1], 0) / line.length) * Math.PI) / 180)
}

function lengthOf(line) {
  const k = shrink(line)
  let sum = 0
  for (let i = 1; i < line.length; i++) sum += Math.hypot((line[i][0] - line[i - 1][0]) * k, line[i][1] - line[i - 1][1])
  return sum
}

function signedArea(ring) {
  let sum = 0
  for (let i = 0; i < ring.length; i++) {
    const [a, b] = [ring[i], ring[(i + 1) % ring.length]]
    sum += a[0] * b[1] - b[0] * a[1]
  }
  return sum / 2
}

const largest = (parts, by) => parts.reduce((best, p) => (best && by(best) >= by(p) ? best : p), null)

// Where along a line [metres] long its labels go, as shares of it: the middle alone for a short one, an odd number spread
// evenly for a long one, the middle first.
export function repeatsAlong(metres) {
  let n = Math.min(MOST_REPEATS, Math.max(1, Math.trunc(metres / REPEAT_METRES)))
  if (n % 2 === 0) n--
  const middle = (n - 1) / 2
  return Array.from({ length: n }, (_, i) => i)
    .sort((a, b) => Math.abs(a - middle) - Math.abs(b - middle) || a - b)
    .map((i) => (i + 0.5) / n)
}

function alongLine(line) {
  const k = shrink(line)
  const total = lengthOf(line)
  if (!(total > 0)) return []
  return repeatsAlong(total * METRES_PER_DEGREE).flatMap((share) => {
    let left = total * share
    for (let i = 1; i < line.length; i++) {
      const [a, b] = [line[i - 1], line[i]]
      const step = Math.hypot((b[0] - a[0]) * k, b[1] - a[1])
      if (step >= left && step > 0) {
        const t = left / step
        // The side runs at this angle from east, against the clock; the map turns with it.
        let rotate = (-Math.atan2(b[1] - a[1], (b[0] - a[0]) * k) * 180) / Math.PI
        if (rotate > 90) rotate -= 180
        if (rotate < -90) rotate += 180
        return [{ at: [a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t], rotate, kind: 'line' }]
      }
      left -= step
    }
    return []
  })
}

export function inside(rings, [x, y]) {
  let crossings = 0
  for (const ring of rings) {
    for (let i = 0; i < ring.length; i++) {
      const [a, b] = [ring[i], ring[(i + 1) % ring.length]]
      if (a[1] > y !== b[1] > y && x < a[0] + ((y - a[1]) * (b[0] - a[0])) / (b[1] - a[1])) crossings++
    }
  }
  return crossings % 2 === 1
}

// The middle of the widest stretch inside [rings] along the line halfway up the outline, as GEOS finds an inner point.
function pointInside(rings) {
  const heights = rings[0].map((p) => p[1])
  const y = (heights.reduce((a, b) => Math.min(a, b)) + heights.reduce((a, b) => Math.max(a, b))) / 2
  const xs = []
  for (const ring of rings) {
    for (let i = 0; i < ring.length; i++) {
      const [a, b] = [ring[i], ring[(i + 1) % ring.length]]
      if (a[1] > y !== b[1] > y) xs.push(a[0] + ((y - a[1]) * (b[0] - a[0])) / (b[1] - a[1]))
    }
  }
  xs.sort((a, b) => a - b)
  let best = null
  for (let i = 0; i + 1 < xs.length; i += 2) if (!best || xs[i + 1] - xs[i] > best[1] - best[0]) best = [xs[i], xs[i + 1]]
  return best && [(best[0] + best[1]) / 2, y]
}

function inArea(rings) {
  const ring = rings[0] ?? []
  if (ring.length < 3) return []
  // Counted from a corner: far from 0°, 0° the products are big and their differences are lost.
  const [x0, y0] = ring[0]
  const near = ring.map(([x, y]) => [x - x0, y - y0])
  const area = signedArea(near)
  if (area === 0) return [{ at: [x0 + near.reduce((s, p) => s + p[0], 0) / near.length, y0 + near.reduce((s, p) => s + p[1], 0) / near.length], rotate: 0, kind: 'area' }]
  let [cx, cy] = [0, 0]
  for (let i = 0; i < near.length; i++) {
    const [a, b] = [near[i], near[(i + 1) % near.length]]
    const cross = a[0] * b[1] - b[0] * a[1]
    cx += (a[0] + b[0]) * cross
    cy += (a[1] + b[1]) * cross
  }
  const centre = [x0 + cx / (6 * area), y0 + cy / (6 * area)]
  // The centre of a bent area may lie outside it, or in a hole.
  return [{ at: inside(rings, centre) ? centre : (pointInside(rings) ?? centre), rotate: 0, kind: 'area' }]
}

// Where the labels of [geometry] go: [{ at, rotate (degrees clockwise), kind: 'line' or 'area' }], the main one first; a
// geometry in parts is labelled on its longest or largest; none for points.
export function anchorsOf(geometry) {
  switch (geometry?.type) {
    case 'LineString':
      return geometry.coordinates.length > 1 ? alongLine(geometry.coordinates) : []
    case 'MultiLineString': {
      const line = largest(geometry.coordinates.filter((l) => l.length > 1), lengthOf)
      return line ? alongLine(line) : []
    }
    case 'Polygon':
      return inArea(geometry.coordinates)
    case 'MultiPolygon':
      return inArea(largest(geometry.coordinates, (p) => Math.abs(signedArea((p[0] ?? []).map(([x, y]) => [x - p[0][0][0], y - p[0][0][1]])))) ?? [])
    default:
      return []
  }
}
