// Where the map looks first. Pure: boxes are [west, south, east, north] in degrees.

export function boxOf(geometry) {
  let box = null
  const walk = (c) => {
    if (!Array.isArray(c)) return
    if (typeof c[0] === 'number') {
      const [x, y] = c
      if (!Number.isFinite(x) || !Number.isFinite(y) || Math.abs(x) > 180 || Math.abs(y) > 90) return
      if (!box) box = [x, y, x, y]
      else box = [Math.min(box[0], x), Math.min(box[1], y), Math.max(box[2], x), Math.max(box[3], y)]
    } else for (const x of c) walk(x)
  }
  if (geometry?.coordinates) walk(geometry.coordinates)
  for (const g of geometry?.geometries || []) box = join(box, boxOf(g))
  return box
}

export function join(a, b) {
  if (!a || !b) return a || b
  return [Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.max(a[2], b[2]), Math.max(a[3], b[3])]
}

// The box that shows [boxes], one for each feature, leaving out the few that lie far off: a point saved without a fix
// sits at 0°, 0°, and showing it too would leave the survey a dot. Far off is over ten times the reach of the middle
// nine tenths away from them; with fewer than five features none is left out.
export function mainBox(boxes) {
  const all = boxes.filter(Boolean)
  if (all.length < 5) return all.reduce(join, null)
  const spread = (lo, hi) => {
    const mid = all.map((b) => (b[lo] + b[hi]) / 2).sort((a, b) => a - b)
    const at = (q) => mid[Math.round(q * (mid.length - 1))]
    const reach = Math.max(at(0.95) - at(0.05), 0.01) * 10
    return [at(0.05) - reach, at(0.95) + reach]
  }
  const [west, east] = spread(0, 2)
  const [south, north] = spread(1, 3)
  const near = all.filter((b) => {
    const x = (b[0] + b[2]) / 2
    const y = (b[1] + b[3]) / 2
    return x >= west && x <= east && y >= south && y <= north
  })
  return (near.length ? near : all).reduce(join, null)
}
