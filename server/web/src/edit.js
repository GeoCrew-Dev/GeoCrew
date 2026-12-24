// Changing rows (protocol v1 6 and 8.1): what a form's texts mean for a field, what of a row changed, how to take it back.
// Pure. Only fields that changed are sent, against the state the row was in when the change was begun, so that the server
// merges it field by field with what others did meanwhile, as it does a phone's.

export const same = (a, b) => canon(a ?? null) === canon(b ?? null)
// The keys of an object in one order: the server may give them in another.
const canon = (v) => JSON.stringify(v, (_, x) => (x && typeof x === 'object' && !Array.isArray(x) ? Object.fromEntries(Object.keys(x).sort().map((k) => [k, x[k]])) : x))

const two = (n) => String(n).padStart(2, '0')

// The text a form begins with for [value] of [field].
export function textOf(field, value) {
  if (value === null || value === undefined) return ''
  if (field.type === 'datetime') {
    const d = new Date(value)
    if (Number.isNaN(d.getTime())) return String(value)
    return `${d.getFullYear()}-${two(d.getMonth() + 1)}-${two(d.getDate())}T${two(d.getHours())}:${two(d.getMinutes())}`
  }
  return typeof value === 'object' ? JSON.stringify(value) : String(value)
}

// What [text] typed for [field] is worth: { value }, or { wrong } with the name of the words that say why not.
export function valueOf(field, text) {
  const words = field.type === 'string' ? text : text.trim()
  if (words === '') return { value: null }
  switch (field.type) {
    case 'integer': {
      const n = Number(words)
      if (!/^[+-]?\d+$/.test(words)) return { wrong: 'needInteger' }
      return Number.isSafeInteger(n) ? { value: n } : { wrong: 'tooLongNumber' }
    }
    case 'real':
      return /^[+-]?(\d+\.?\d*|\.\d+)(e[+-]?\d+)?$/i.test(words) && Number.isFinite(Number(words)) ? { value: Number(words) } : { wrong: 'needNumber' }
    case 'boolean':
      return { value: words === 'true' }
    case 'date':
      return /^\d{4}-\d\d-\d\d$/.test(words) ? { value: words } : { wrong: 'needDate' }
    case 'datetime': {
      const d = new Date(words)
      return Number.isNaN(d.getTime()) ? { wrong: 'needDate' } : { value: d.toISOString() }
    }
    default:
      return { value: words }
  }
}

// What of [fields] the form's [texts] change from [before] (values by field id): { set, wrong }, each by field id. A field
// whose text was not touched is left as it is, even one the form cannot hold exactly (seconds of a time, an odd number).
export function changesOf(fields, before, texts) {
  const set = {}
  const wrong = {}
  for (const f of fields) {
    if (!(f.id in texts) || f.type === 'json' || texts[f.id] === textOf(f, before[f.id])) continue
    const v = valueOf(f, texts[f.id])
    if (v.wrong) wrong[f.id] = v.wrong
    else if (!same(v.value, before[f.id])) set[f.id] = v.value
  }
  return { set, wrong }
}

// Whether a member may change ('edit_rows') or delete ('delete_rows') a row of [owner] on layer [id]: [access] is what
// GET /access says (5.8); [owner] left out asks for a new row, one's own.
export function may(access, what, id, me, owner = me) {
  if (!access) return false
  if (access.leader) return true
  const level = access.layers?.[id]?.[what] ?? 'none'
  return level === 'all' || (level === 'own' && owner === me)
}

// How to take back a change: { set } as the row was in [before], for the fields where [now] is still what the change made
// it ([set]); [kept] are those someone has changed since, which stay.
export function backOf(before, set, now) {
  const back = {}
  const kept = []
  for (const id in set) {
    if (same(now[id], set[id])) back[id] = before[id] ?? null
    else kept.push(id)
  }
  return { set: back, kept }
}
