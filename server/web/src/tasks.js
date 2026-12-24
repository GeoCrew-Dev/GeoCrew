// The team's tasks as the console keeps them (protocol v1 14). Pure.

// [known] by id with a page of GET /tasks put in.
export function withTasks(known, page) {
  const out = { ...known }
  for (const task of page.tasks ?? []) if (!out[task.id] || out[task.id].seq <= task.seq) out[task.id] = task
  for (const id of page.gone ?? []) delete out[id]
  return out
}

export const doneBy = (task) => task.assignees.filter((a) => a.state === 'done').length
export const isOver = (task) => !!task.cancelled_at || doneBy(task) === task.assignees.length
export const isLate = (task, now = Date.now()) => !!task.due && !isOver(task) && Date.parse(task.due) < now

// Which list a task is in: mine to do, someone else's, or over with.
export function groupOf(task, me) {
  if (isOver(task)) return 'over'
  const mine = task.assignees.find((a) => a.member === me)
  return mine && mine.state !== 'done' ? 'mine' : 'others'
}

// What is due first comes first, what has no due time after it; what is over, the latest first.
export function sortedTasks(tasks, group) {
  const due = (t) => (t.due ? Date.parse(t.due) : Infinity)
  return [...tasks].sort(group === 'over' ? (a, b) => b.seq - a.seq : (a, b) => (due(a) === due(b) ? b.seq - a.seq : due(a) - due(b)))
}

// The geometry of [points] clicked on the map as a point, a line or an area; null while there are too few.
export function sketched(kind, points) {
  if (kind === 'Point') return points.length ? { type: 'Point', coordinates: points.at(-1) } : null
  if (kind === 'LineString') return points.length > 1 ? { type: 'LineString', coordinates: points } : null
  return points.length > 2 ? { type: 'Polygon', coordinates: [[...points, points[0]]] } : null
}

// What becomes of a task being written when something else is looked at: kept, to go on with, unless nothing was written.
export function putAside(giving) {
  if (!giving) return null
  const { text = '', who = [], due = '' } = giving.was ?? {}
  const same = giving.text === text && giving.due === due && giving.who.length === who.length && giving.who.every((m) => who.includes(m))
  return same ? null : { ...giving, aside: true }
}

// Where a task's flag stands: at a point, on the middle of the longest line, in the middle of the largest ring's box.
export function flagAt(geometry) {
  if (!geometry) return null
  const { type, coordinates: c } = geometry
  if (type === 'Point') return c
  if (type === 'MultiPoint') return c[0]
  const lines = type === 'LineString' ? [c] : type === 'MultiLineString' ? c : null
  if (lines) return halfway(largest(lines))
  const rings = type === 'Polygon' ? [c[0]] : c.map((p) => p[0])
  const ring = largest(rings)
  const xs = ring.map((p) => p[0])
  const ys = ring.map((p) => p[1])
  return [(Math.min(...xs) + Math.max(...xs)) / 2, (Math.min(...ys) + Math.max(...ys)) / 2]
}

const span = (a, b) => Math.hypot((b[0] - a[0]) * Math.cos((a[1] * Math.PI) / 180), b[1] - a[1])
const length = (line) => line.reduce((n, p, i) => n + (i ? span(line[i - 1], p) : 0), 0)
const largest = (lines) => lines.reduce((best, l) => (length(l) > length(best) ? l : best))

function halfway(line) {
  let left = length(line) / 2
  for (let i = 1; i < line.length; i++) {
    const d = span(line[i - 1], line[i])
    if (d && left <= d) return [0, 1].map((k) => line[i - 1][k] + ((line[i][k] - line[i - 1][k]) * left) / d)
    left -= d
  }
  return line.at(-1)
}

// A due time as a datetime-local field holds it, in this computer's time; and back.
export function toField(iso) {
  if (!iso) return ''
  const d = new Date(iso)
  const two = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${two(d.getMonth() + 1)}-${two(d.getDate())}T${two(d.getHours())}:${two(d.getMinutes())}`
}
export const fromField = (value) => (value ? new Date(value).toISOString() : null)
