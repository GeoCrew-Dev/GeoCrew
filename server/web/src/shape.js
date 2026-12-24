// A geometry being changed on the map, as its corners. Pure. A corner that is not moved keeps the coordinates it came with
// to the last digit, and its height; only moved and new ones go through the coordinate system.

// The least corners of a line and of a ring (its closing one not counted).
const LEAST = { point: 1, line: 2, ring: 3 }

// [geometry] in the layer's coordinates as { type, paths }: each path { kind: 'point' | 'line' | 'ring', part, corners }, a
// corner { at: [lon, lat], raw }. A ring's last position, the first again, is left out. null for a type that is not known.
export function shapeOf(geometry, projection) {
  const corner = (raw) => ({ at: projection.forward(raw).slice(0, 2), raw })
  const line = (c, part = 0) => ({ kind: 'line', part, corners: c.map(corner) })
  const ring = (c, part = 0) => ({ kind: 'ring', part, corners: (closed(c) ? c.slice(0, -1) : c).map(corner) })
  const c = geometry.coordinates
  const paths = {
    Point: () => [{ kind: 'point', part: 0, corners: [corner(c)] }],
    MultiPoint: () => c.map((p, i) => ({ kind: 'point', part: i, corners: [corner(p)] })),
    LineString: () => [line(c)],
    MultiLineString: () => c.map(line),
    Polygon: () => c.map((r) => ring(r)),
    MultiPolygon: () => c.flatMap((p, i) => p.map((r) => ring(r, i))),
  }[geometry.type]
  return paths ? { type: geometry.type, paths: paths() } : null
}

const closed = (c) => c.length > 1 && c[0][0] === c.at(-1)[0] && c[0][1] === c.at(-1)[1]

// A new shape of [type], with nothing drawn yet.
export const blank = (type) => ({ type, paths: [{ kind: /Point$/.test(type) ? 'point' : /LineString$/.test(type) ? 'line' : 'ring', part: 0, corners: [] }] })

export const complete = (shape) => shape.paths.length > 0 && shape.paths.every((p) => p.corners.length >= LEAST[p.kind])

// The shape as GeoJSON: in the layer's coordinates, or on the map with [projection] left out. null while it is not whole.
export function geometryOf(shape, projection) {
  if (!complete(shape)) return null
  const place = (k, i, all) => {
    if (!projection) return k.at
    if (k.raw) return k.raw
    const [x, y] = projection.inverse(k.at)
    const round = (v) => Number(v.toFixed(projection.degrees ? 9 : 4))
    const high = k.high ?? heightAt(all, i)
    return high === null ? [round(x), round(y)] : [round(x), round(y), high]
  }
  const line = (p) => p.corners.map(place)
  const ring = (p) => {
    const c = line(p)
    return [...c, [...c[0]]]
  }
  const { type, paths } = shape
  if (type === 'Point') return { type, coordinates: line(paths[0])[0] }
  if (type === 'MultiPoint') return { type, coordinates: paths.map((p) => line(p)[0]) }
  if (type === 'LineString') return { type, coordinates: line(paths[0]) }
  if (type === 'MultiLineString') return { type, coordinates: paths.map(line) }
  if (type === 'Polygon') return { type, coordinates: paths.map(ring) }
  const parts = []
  for (const p of paths) (parts[p.part] ??= []).push(ring(p))
  return { type, coordinates: parts.filter(Boolean) }
}

// The height of a new corner between others that have one: that of the one before it, or after.
function heightAt(corners, i) {
  for (const j of [i - 1, i + 1]) if (corners[j]?.raw?.length > 2) return corners[j].raw[2]
  return null
}

const withPath = (shape, i, corners) => ({ ...shape, paths: shape.paths.map((p, j) => (j === i ? { ...p, corners } : p)) })

// The shape with corner [k] of path [i] at a longitude and latitude: it keeps its height.
export function moved(shape, i, k, at) {
  return withPath(shape, i, shape.paths[i].corners.map((c, j) => (j === k ? { at, high: c.raw?.[2] ?? c.high } : c)))
}

// The shape with a new corner before [k] of path [i]; past the last is at its end.
export function inserted(shape, i, k, at) {
  const c = shape.paths[i].corners
  return withPath(shape, i, [...c.slice(0, k), { at }, ...c.slice(k)])
}

// The shape without corner [k] of path [i]; null when the path would be no line or ring any more.
export function without(shape, i, k) {
  const p = shape.paths[i]
  return p.corners.length > LEAST[p.kind] ? withPath(shape, i, p.corners.filter((_, j) => j !== k)) : null
}

// Halfway along each stretch, where a corner can be put in: { path, before, at }.
export function middles(shape) {
  return shape.paths.flatMap((p, path) => {
    if (p.kind === 'point') return []
    const n = p.corners.length
    return p.corners.flatMap((c, i) => {
      const next = p.corners[i + 1] ?? (p.kind === 'ring' && n > 2 ? p.corners[0] : null)
      return next ? [{ path, before: i + 1, at: [(c.at[0] + next.at[0]) / 2, (c.at[1] + next.at[1]) / 2] }] : []
    })
  })
}

// What there is to take hold of, in the order one comes to it along each path: its corners, and halfway to each from the one
// before it the place where a new one would be the [k]th: { kind: 'corner' | 'middle', path, k, at }.
export function handlesOf(shape) {
  const between = middles(shape)
  return shape.paths.flatMap((p, path) => {
    const own = between.filter((m) => m.path === path)
    return p.corners.flatMap((c, k) => [{ kind: 'corner', path, k, at: c.at }, ...own.filter((m) => m.before === k + 1).map((m) => ({ kind: 'middle', path, k: m.before, at: m.at }))])
  })
}

// Whether a ring crosses itself: such an area has no inside to speak of, and tools go wrong on it.
export function crosses(shape) {
  return shape.paths.some(({ kind, corners }) => {
    if (kind !== 'ring') return false
    const n = corners.length
    const p = corners.map((c) => c.at)
    for (let i = 0; i < n; i++)
      for (let j = i + 1; j < n; j++) {
        if (j === i || (j + 1) % n === i || (i + 1) % n === j) continue
        if (meet(p[i], p[(i + 1) % n], p[j], p[(j + 1) % n])) return true
      }
    return false
  })
}

const side = (a, b, c) => Math.sign((b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]))
const meet = (a, b, c, d) => side(a, b, c) !== side(a, b, d) && side(c, d, a) !== side(c, d, b)
