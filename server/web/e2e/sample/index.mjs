// The sample team every browser walk starts from: people, layers with rows, photos, chat. Each part is a file of its own;
// a new feature adds one (tasks, calls for help, reviews…) and lists it in PARTS after what it needs.
import { randomUUID } from 'node:crypto'
import { chat } from './chat.mjs'
import { layers } from './layers.mjs'
import { people } from './people.mjs'
import { photos } from './photos.mjs'
import { projected } from './projected.mjs'
import { tasks } from './tasks.mjs'

const PARTS = [people, layers, projected, photos, chat, tasks]

// The field's clock, whatever the computer's: eight hours ahead of UTC.
const ZONE = 8 * 3600e3

// Makes a team on the server at [url] and says what is in it (see README.md). A walk that changes things makes its own.
export async function makeSample(url, { name = '西山填图 2026', parts = PARTS } = {}) {
  const ids = {}
  const today = Math.floor((Date.now() + ZONE) / 86400e3) * 86400e3 - ZONE
  const s = {
    url,
    name,
    // The id of a thing by a name of our own, the same each time it is asked for: id('point:3').
    id: (key) => (ids[key] ??= randomUUID()),
    // The time [days] from today (−1 is yesterday) at [hour] in the field; one still to come counts as now when pushed.
    at: (days, hour = 9) => new Date(today + days * 86400e3 + hour * 3600e3),
    // The date in the field at [time], as a date field holds it.
    day: (time) => new Date(time.getTime() + ZONE).toISOString().slice(0, 10),
  }
  for (const part of parts) await part(s)
  return s
}
