// Which rows are looked at, and in what order: the filters by person and time that hold for the map and the tables alike,
// and a table's own search, column filters and sorting. Pure, and made for a hundred thousand rows.
import { appLanguage } from './language.js'

// The rows of [rows] that [filter] lets through: { people: member ids or null for all, from, to: times in milliseconds or
// null }, [from] in and [to] out. Without a filter, [rows] itself.
export function among(rows, filter) {
  const people = filter.people?.length ? new Set(filter.people) : null
  const { from = null, to = null } = filter
  if (!people && from === null && to === null) return rows
  return rows.filter((r) => (!people || people.has(r.owner)) && (from === null || r.made >= from) && (to === null || r.made < to))
}

export const filtering = (filter) => !!filter.people?.length || filter.from != null || filter.to != null

// The times a choice of days means now: { from, to } for 'today', 'yesterday', 'week' (today and the six days before), or
// { first, last } as dates (YYYY-MM-DD, either may be empty). Days begin at midnight where the browser is.
export function daysOf(choice, now = new Date()) {
  const midnight = (back) => new Date(now.getFullYear(), now.getMonth(), now.getDate() - back).getTime()
  if (choice === 'today') return { from: midnight(0), to: midnight(-1) }
  if (choice === 'yesterday') return { from: midnight(1), to: midnight(0) }
  if (choice === 'week') return { from: midnight(6), to: midnight(-1) }
  const day = (text, more) => {
    const m = /^(\d{4,6})-(\d\d)-(\d\d)$/.exec(text ?? '')
    return m ? new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]) + more).getTime() : null
  }
  return { from: day(choice?.first, 0), to: day(choice?.last, 1) }
}

const pad = (n) => String(n).padStart(2, '0')

// A time as a table shows it, where the browser is.
export function timeText(ms) {
  if (!Number.isFinite(ms)) return ''
  const d = new Date(ms)
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

export function cellText(v, type) {
  if (v === null || v === undefined || v === '') return ''
  if (type === 'time') return timeText(v)
  if (type === 'datetime') {
    const at = Date.parse(v)
    return Number.isNaN(at) ? String(v) : timeText(at)
  }
  return typeof v === 'object' ? JSON.stringify(v) : String(v)
}

// The columns of a layer's table: its fields, who collected a row and when. [names] are the members by id, [words] the
// names of the last two and of yes and no.
export function columnsOf(layer, names, words) {
  const yesNo = (v) => (v === true ? words.yes : v === false ? words.no : v)
  return [
    ...layer.fields.map((f) => ({ id: f.id, name: f.name, type: f.type, get: f.type === 'boolean' ? (r) => yesNo(r.fields[f.id]) : (r) => r.fields[f.id] })),
    { id: '@owner', name: words.owner, type: 'string', get: (r) => names[r.owner] ?? '' },
    { id: '@made', name: words.made, type: 'time', get: (r) => r.made },
  ]
}

const isNumber = (column) => column.type === 'integer' || column.type === 'real'
const isEmpty = (v) => v === null || v === undefined || v === '' || (typeof v === 'number' && Number.isNaN(v))

// Whether a column's filter { text, values, min, max, empty } asks for anything.
export function asks(f) {
  return !!f && (!!f.text?.trim() || !!f.values?.length || bound(f.min) !== null || bound(f.max) !== null || !!f.empty)
}

const bound = (v) => (v === undefined || v === null || v === '' || !Number.isFinite(Number(v)) ? null : Number(v))

function tester(column, f) {
  const { get, type } = column
  if (f.empty) return (r) => isEmpty(get(r))
  const tests = []
  if (f.text?.trim()) {
    const wanted = f.text.trim().toLowerCase()
    tests.push((r) => cellText(get(r), type).toLowerCase().includes(wanted))
  }
  if (f.values?.length) {
    const wanted = new Set(f.values)
    tests.push((r) => wanted.has(cellText(get(r), type)))
  }
  const [min, max] = [bound(f.min), bound(f.max)]
  if (min !== null || max !== null) {
    tests.push((r) => {
      const v = get(r)
      return typeof v === 'number' && (min === null || v >= min) && (max === null || v <= max)
    })
  }
  return (r) => tests.every((t) => t(r))
}

// The rows a table shows, in its order: those with every word of [search] somewhere in them, that pass the column
// [filters] (by column id), sorted by [sorts] ([{ id, down }], the first counts most). Rows without a value come last
// whichever way a column is sorted; rows that are alike stay as they were.
export function arranged(rows, columns, { search = '', filters = {}, sorts = [] }) {
  const byId = new Map(columns.map((c) => [c.id, c]))
  const tests = Object.entries(filters).filter(([id, f]) => byId.has(id) && asks(f)).map(([id, f]) => tester(byId.get(id), f))
  const words = search.toLowerCase().split(/\s+/).filter(Boolean)
  if (words.length) {
    tests.push((r) => {
      const text = columns.map((c) => cellText(c.get(r), c.type)).join('\n').toLowerCase()
      return words.every((w) => text.includes(w))
    })
  }
  const out = tests.length ? rows.filter((r) => tests.every((t) => t(r))) : rows
  const keys = sorts.filter((s) => byId.has(s.id)).map((s) => ({ ...sortKeys(out, byId.get(s.id)), down: s.down }))
  if (!keys.length) return out
  const places = out.map((_, i) => i)
  places.sort((a, b) => {
    for (const { empty, order, down } of keys) {
      if (empty[a] !== empty[b]) return empty[a] - empty[b]
      if (order[a] !== order[b]) return down ? order[b] - order[a] : order[a] - order[b]
    }
    return a - b
  })
  return places.map((i) => out[i])
}

// A number for each row that sorts as its value does: comparing texts costs, so each different one is placed once.
function sortKeys(rows, column) {
  const values = rows.map(column.get)
  const empty = values.map((v) => (isEmpty(v) ? 1 : 0))
  if (isNumber(column) || column.type === 'time') return { empty, order: values.map((v) => (typeof v === 'number' && !Number.isNaN(v) ? v : 0)) }
  const texts = values.map((v) => cellText(v, column.type))
  const place = new Map([...new Set(texts)].sort(collator().compare).map((text, i) => [text, i]))
  return { empty, order: texts.map((text) => place.get(text)) }
}

let own = null
// D2 before D10, 中文 by pinyin.
const collator = () => (own ??= new Intl.Collator(appLanguage(), { numeric: true }))

// The different texts of a column with how many rows have each, the commonest first; null when there are more than
// [most], too many to choose from.
export function valuesOf(rows, column, most = 30) {
  const counts = new Map()
  for (const r of rows) {
    const text = cellText(column.get(r), column.type)
    if (text === '') continue
    counts.set(text, (counts.get(text) ?? 0) + 1)
    if (counts.size > most) return null
  }
  return [...counts].sort((a, b) => b[1] - a[1] || collator().compare(a[0], b[0]))
}

// What a click on a column's head makes of [sorts]: up, then down, then not at all; with [more], beside the others.
export function sortedBy(sorts, id, more) {
  const was = sorts.find((s) => s.id === id)
  const next = !was ? { id, down: false } : !was.down ? { id, down: true } : null
  if (!more) return next ? [next] : []
  return was ? sorts.flatMap((s) => (s.id === id ? (next ? [next] : []) : [s])) : [...sorts, next]
}

// How wide each column is, in pixels, by its head and its first rows: Chinese characters count double.
export function widthsOf(rows, columns) {
  const wide = (text) => [...text].reduce((n, c) => n + (c > '\u2e7f' ? 14 : 8), 0)
  const some = rows.slice(0, 200)
  return columns.map((c) => Math.min(320, Math.max(wide(c.name) + 72, 70, ...some.map((r) => wide(cellText(c.get(r), c.type).slice(0, 40)) + 22))))
}
