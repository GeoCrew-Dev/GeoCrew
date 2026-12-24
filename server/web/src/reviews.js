// Reviews as the console keeps them (protocol v1 15). Pure.

// [layers] are the ids of those under review, [byRow] the reviews by row, [after] how far they were read.
export const noReviews = { layers: [], byRow: {}, after: 0 }

// [known] with a page of GET /reviews, or the answer to a review ({ reviews }), put in. An older one never takes the
// place of a newer.
export function withReviews(known, page) {
  const byRow = { ...known.byRow }
  for (const r of page.reviews ?? []) if (!byRow[r.row] || byRow[r.row].seq <= r.seq) byRow[r.row] = r
  return { ...known, byRow, layers: page.layers ?? known.layers }
}

// A row nobody reviewed is still to be reviewed: the server keeps no record of it.
export const stateOf = (reviews, id) => reviews.byRow[id]?.state ?? 'pending'

// What to say of a row: { state, verdict }, null when its layer is not under review. With [state] pending, a verdict is
// the one before the row was changed.
export function reviewOf(reviews, row) {
  if (!reviews.layers.includes(row.layer)) return null
  return { state: stateOf(reviews, row.id), verdict: reviews.byRow[row.id]?.verdict ?? null }
}

// The rows to go through one by one, by state: layer after layer, what was collected first comes first. [layers] are
// { id, rows } in the order of the list of layers.
export function queues(reviews, layers) {
  const out = { pending: [], returned: [], passed: [] }
  for (const l of layers) {
    if (!reviews.layers.includes(l.id)) continue
    const of = { pending: [], returned: [], passed: [] }
    for (const r of l.rows) of[stateOf(reviews, r.id)]?.push(r)
    for (const k in of) out[k].push(...of[k].sort((a, b) => (a.made || 0) - (b.made || 0) || (a.id < b.id ? -1 : 1)))
  }
  return out
}

// Where to go in [list] from the row [id] that stood at [index]: by [step], and staying where it was, on what moved up,
// when that row has left the list. Null at the ends.
export function beside(list, id, index, step) {
  const at = list.findIndex((r) => r.id === id)
  const to = at >= 0 ? at + step : step > 0 ? index : index - 1
  return list[to] ?? null
}
