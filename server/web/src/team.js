// A team's data as the console keeps it (protocol v1 8.2): layers and rows by id, each field's value only. Pure: what
// comes in is what the server sent, and nothing here goes into the browser's storage (12.3).

// Rows of these are the server's own, not a layer's.
const SYSTEM_TABLES = new Set(['layers', 'attachments'])

export function emptyTeam() {
  return { seq: 0, layers: {}, rows: {}, byLayer: {} }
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
    }
  }
  for (const r of page.rows || []) {
    if (SYSTEM_TABLES.has(r.layer)) continue
    const fields = {}
    for (const k in r.fields) fields[k] = value(r.fields[k])
    const row = { id: r.id, layer: r.layer, owner: r.owner, fields, deleted: value(r.deleted) === true }
    team.rows[r.id] = row
    const of = (team.byLayer[r.layer] ??= new Map())
    if (row.deleted) of.delete(r.id)
    else of.set(r.id, row)
    came.push(r.id)
  }
  team.seq = page.seq
  return came
}

// The rows of layer [id] that are there, deleted ones left out.
export function rowsOf(team, id) {
  return [...(team.byLayer[id]?.values() ?? [])]
}

export function countOf(team, id) {
  return team.byLayer[id]?.size ?? 0
}

// The layers that are there, in the team's order: the first is drawn at the bottom.
export function layersOf(team) {
  return Object.values(team.layers)
    .filter((l) => !l.deleted)
    .sort((a, b) => (a.order ?? 0) - (b.order ?? 0) || a.name.localeCompare(b.name) || (a.id < b.id ? -1 : 1))
}
