import { kindOf } from './chat.js'
import { filesOf, rowsOf } from './team.js'
import { timeText } from './rows.js'

// What the wall shows of a file: a photo, a film or a recording; null for any other.
const KINDS = { image: 'photo', video: 'video', voice: 'sound' }
export const mediumOf = (f) => KINDS[kindOf(f)] ?? (/^audio\//.test(f.type) ? 'sound' : null)

// The photos, films and recordings on the rows that are there, of [layers] by id, the newest first: each is its file with
// what it is ([kind]), the row and the layer it hangs on.
export function photosOf(team, layers) {
  const out = []
  for (const layer of layers) {
    for (const row of rowsOf(team, layer)) {
      for (const f of filesOf(team, row.id)) {
        const kind = mediumOf(f)
        if (kind) out.push({ ...f, kind, row: row.id, layer })
      }
    }
  }
  // One without a time comes last, not anywhere.
  const at = (p) => (Number.isFinite(p.made) ? p.made : -Infinity)
  return out.sort((a, b) => (at(a) === at(b) ? (a.id < b.id ? -1 : 1) : at(b) - at(a)))
}

// Photos in order, parted by the day they were taken where the browser is: [{ day: 'YYYY-MM-DD' or '', photos }].
export function byDay(photos) {
  const out = []
  for (const p of photos) {
    const day = timeText(p.made).slice(0, 10)
    if (out.at(-1)?.day !== day) out.push({ day, photos: [] })
    out.at(-1).photos.push(p)
  }
  return out
}
