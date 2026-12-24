// A team's data as the console keeps it (protocol v1 8.2): layers and rows by id, each field's value only. Pure: what
// comes in is what the server sent, and nothing here goes into the browser's storage (12.3).

// Rows of these are the server's own, not a layer's.
const SYSTEM_TABLES = new Set(['layers', 'attachments'])

export function emptyTeam() {
  return { seq: 0, layers: {}, rows: {}, byLayer: {}, stamps: {}, conflicts: {}, files: {} }
}

function value(f) {
  return f && typeof f === 'object' && 'value' in f ? f.value : undefined
}

// Puts one page of changes into [team] and returns the ids of the rows that came in.
export function applyChanges(team, page) {
  const came = []
  for (const l of page.layers || []) {
    team.layers[l.id] = {
      id: l.id,
      name: value(l.name) || '',
      crs: l.crs,
      geometry: l.geometry_type,
      fields: l.fields || [],
      style: value(l.style),
      order: value(l.order),
      deleted: value(l.deleted) === true,
      // When it was made, near enough: what was set on it first and not set again since.
      first: Math.min(...[l.name, l.style, l.form, l.order].map((f) => f?.seq ?? Infinity), team.layers[l.id]?.first ?? Infinity),
    }
    touch(team, l.id)
  }
  for (const r of page.rows || []) {
    if (r.layer === 'attachments') putFile(team, r)
    if (SYSTEM_TABLES.has(r.layer)) continue
    const fields = {}
    // When it was collected (8.2); from a server that does not say, the earliest of the times its fields were written.
    let made = Infinity
    for (const k in r.fields) {
      fields[k] = value(r.fields[k])
      const at = Date.parse(r.fields[k]?.at)
      if (at < made) made = at
    }
    const row = { id: r.id, layer: r.layer, owner: r.owner, seq: r.seq, made: Date.parse(r.made_at) || (made === Infinity ? NaN : made), fields, deleted: value(r.deleted) === true }
    team.rows[r.id] = row
    const of = (team.byLayer[r.layer] ??= new Map())
    if (row.deleted) of.delete(r.id)
    else of.set(r.id, row)
    touch(team, r.layer)
    came.push(r.id)
  }
  // Those nobody has settled (6.5, 8.2).
  for (const c of page.conflicts || []) {
    if (c.resolved) delete team.conflicts[c.id]
    else team.conflicts[c.id] = c
  }
  team.seq = page.seq
  return came
}

// An attachment (9.1) goes with the row it hangs on, as chat shows a file: { id, sha256, thumb, type, size, name },
// and who attached it and when.
function putFile(team, r) {
  const at = (k) => value(r.fields[k])
  const of = (team.files[at('target_row')] ??= new Map())
  if (value(r.deleted) === true) return void of.delete(r.id)
  of.set(r.id, { id: r.id, sha256: at('file'), thumb: at('thumb') ?? null, type: at('type') || '', size: at('size') || 0, name: at('name') || '', duration_ms: at('meta')?.duration_ms, owner: r.owner, made: Date.parse(r.made_at ?? r.fields.file?.at) })
}

// The photos, recordings and other files of row [id].
export function filesOf(team, id) {
  return [...(team.files[id]?.values() ?? [])]
}

// Counts the changes to a layer, so that what is worked out of it is worked out again only after one.
function touch(team, id) {
  team.stamps[id] = (team.stamps[id] ?? 0) + 1
}

export const stampOf = (team, id) => team.stamps[id] ?? 0

// The rows of layer [id] that are there, deleted ones left out.
export function rowsOf(team, id) {
  return [...(team.byLayer[id]?.values() ?? [])]
}

export function countOf(team, id) {
  return team.byLayer[id]?.size ?? 0
}

// The layers that are there, in the team's order: the first is drawn on top (7.1), those without a place last.
export function layersOf(team) {
  return Object.values(team.layers)
    .filter((l) => !l.deleted)
    .sort((a, b) => compare(a.order ?? Infinity, b.order ?? Infinity) || compare(a.first, b.first) || (a.id < b.id ? -1 : 1))
}

// The place of each layer among the team's in the order they were made, by id: the colour of one without a style.
export function madeOf(team) {
  const made = {}
  Object.values(team.layers)
    .sort((a, b) => compare(a.first, b.first) || (a.id < b.id ? -1 : 1))
    .forEach((l, i) => (made[l.id] = i))
  return made
}

// Infinity minus itself is no number to sort by.
const compare = (a, b) => (a === b ? 0 : a < b ? -1 : 1)
