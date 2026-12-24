// Sums and pictures of the team's work, from the cells of GET /stats (protocol v1 16): { day, member, layer, value, other,
// rows, metres }. Pure. Every chart and the file are added up from the same cells, so their totals agree.

const DAY = 86400e3
// Days are dates without a time: counted in UTC, where each is as long as the next.
const numberOf = (day) => Date.parse(`${day}T00:00:00Z`) / DAY
const dayOf = (n) => new Date(n * DAY).toISOString().slice(0, 10)

// The first and last day a choice means on [today] (YYYY-MM-DD, where the browser is): '7', '30', 'all', or { first, last },
// either of which may be empty. null for no end.
export function rangeOf(choice, today) {
  if (choice === 'all') return { from: null, to: null }
  if (typeof choice === 'string') return { from: dayOf(numberOf(today) - Number(choice) + 1), to: today }
  return { from: choice.first || null, to: choice.last || null }
}

// The columns of a chart over time, from [first] to [last], the days with nothing in them too: days, or weeks (from
// Monday) and months when there would be too many. Each: { key, from, to }.
export function columnsOver(first, last) {
  const [a, b] = [numberOf(first), numberOf(last)]
  if (!(a <= b)) return { unit: 'day', columns: [] }
  const unit = b - a < 62 ? 'day' : b - a < 420 ? 'week' : 'month'
  const columns = []
  for (let n = a; n <= b; ) {
    let next = n + 1
    if (unit === 'week') next = n + 7 - ((n + 3) % 7) // 1970-01-01 was a Thursday
    if (unit === 'month') {
      const d = new Date(n * DAY)
      next = Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + 1, 1) / DAY
    }
    columns.push({ key: dayOf(n), from: dayOf(n), to: dayOf(Math.min(b, next - 1)) })
    n = next
  }
  return { unit, columns }
}

// The cells summed by what [by] gives for each: a Map of { rows, metres }, metres null where no lines are.
export function sumBy(cells, by) {
  const out = new Map()
  for (const c of cells) {
    const key = by(c)
    const s = out.get(key) ?? { rows: 0, metres: null }
    s.rows += c.rows
    if (c.metres !== undefined) s.metres = (s.metres ?? 0) + c.metres
    out.set(key, s)
  }
  return out
}

// Everyone who shows in [cells], in the order their colours go by: the team's ([here], those who left after). When there are
// more of them than [most] colours, those who collected most come first, still in that order among themselves.
export function inOrder(cells, here, most) {
  const sums = sumBy(cells, (c) => c.member)
  const all = [...here, ...[...sums.keys()].filter((m) => !here.includes(m)).sort()]
  if (here.length <= most) return all
  const top = new Set([...sums].sort((a, b) => b[1].rows - a[1].rows).slice(0, most).map(([m]) => m))
  return [...all.filter((m) => top.has(m)), ...all.filter((m) => sums.has(m) && !top.has(m))]
}

// The key of a cell's value: apart for text and numbers that look the same, for none, and for the rest.
export const valueKey = (c) => (c.other ? 'other' : c.value === null || c.value === undefined ? 'none' : JSON.stringify(c.value))

// Columns of people on top of one another: for each of [columns], what each of [members] (in this order) has there, and
// those past the first [most] together under null.
export function stacked(cells, columns, members, most) {
  const own = members.slice(0, most)
  const place = new Map(own.map((m, i) => [m, i]))
  const out = columns.map((c) => ({ ...c, parts: Array(own.length + (members.length > most ? 1 : 0)).fill(0), total: 0 }))
  for (const c of cells) {
    // The column that holds the day: the last that begins on it or before.
    let [lo, hi] = [0, out.length - 1]
    while (lo < hi) {
      const mid = (lo + hi + 1) >> 1
      if (out[mid].from <= c.day) lo = mid
      else hi = mid - 1
    }
    const column = out[lo]
    if (!column || c.day < column.from || c.day > column.to) continue
    column.parts[place.get(c.member) ?? own.length] += c.rows
    column.total += c.rows
  }
  return out
}

// Round steps for an axis from 0 to [max] of whole things: at most [most] steps.
export function stepsOf(max, most = 4) {
  if (!(max > 0)) return [0, 1]
  const rough = max / most
  const size = 10 ** Math.floor(Math.log10(rough))
  const step = Math.max(1, [1, 2, 5, 10].map((n) => n * size).find((n) => n >= rough))
  return Array.from({ length: Math.ceil(max / step) + 1 }, (_, i) => i * step)
}

// A file of rows for a spreadsheet, which Excel reads as UTF-8 by the mark in front. A text a spreadsheet would take for a
// formula ("=1+1", a name that begins with @) has a ' before it.
export function csvOf(rows) {
  const cell = (v) => {
    if (v === null || v === undefined) return ''
    if (typeof v === 'number') return String(v)
    // A number written as text, such as an assay's -0.05, is no formula and stays as it is.
    const text = /^[=+\-@\t\r]/.test(String(v)) && !/^[+-]?\d*\.?\d+$/.test(String(v)) ? `'${v}` : String(v)
    return /[",\r\n]/.test(text) ? `"${text.replaceAll('"', '""')}"` : text
  }
  return `\ufeff${rows.map((r) => r.map(cell).join(',')).join('\r\n')}\r\n`
}
