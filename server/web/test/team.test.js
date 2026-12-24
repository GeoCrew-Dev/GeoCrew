import assert from 'node:assert/strict'
import { test } from 'node:test'
import { applyChanges, countOf, emptyTeam, filesOf, layersOf, madeOf, rowsOf, stampOf } from '../src/team.js'

const f = (value) => ({ value, by: 'm1', at: '2026-12-24T01:00:00Z', seq: 1 })
const layer = (id, name, order, more = {}) => ({ id, name: f(name), order: order === undefined ? undefined : f(order), crs: 'EPSG:4490', geometry_type: 'Point', fields: [], ...more })
const row = (id, l, fields, more = {}) => ({ id, layer: l, owner: 'm1', fields, deleted: null, ...more })

test('a page of changes becomes layers and rows; a later one changes, deletes and brings back', () => {
  const team = emptyTeam()
  const came = applyChanges(team, {
    seq: 3, more: false, layers: [layer('a', '地质点')],
    rows: [row('r1', 'a', { no: f('D1'), geom: f(null) }), row('r2', 'a', { no: f('D2') }), row('p1', 'attachments', { file: f('ab') })],
  })
  assert.deepEqual(came, ['r1', 'r2'], 'photos are not rows of a layer')
  assert.equal(team.seq, 3)
  assert.deepEqual(team.rows.r1.fields, { no: 'D1', geom: null })
  assert.equal(countOf(team, 'a'), 2)

  applyChanges(team, { seq: 5, rows: [row('r1', 'a', { no: f('D1') }, { deleted: f(true) }), row('r2', 'a', { no: f('D2b') })] })
  assert.deepEqual(rowsOf(team, 'a').map((r) => r.fields.no), ['D2b'])
  applyChanges(team, { seq: 6, rows: [row('r1', 'a', { no: f('D1') }, { deleted: f(false) })] })
  assert.equal(countOf(team, 'a'), 2)
  assert.equal(countOf(team, 'nothing here'), 0)
})

test("layers go by the team's order, the first on top; those without a place last, the first made first", () => {
  const team = emptyTeam()
  const at = (l, seq) => ({ ...l, name: { ...l.name, seq }, order: l.order && { ...l.order, seq } })
  applyChanges(team, { seq: 1, layers: [at(layer('c', 'c', 2), 4), at(layer('b', 'b'), 9), at(layer('a', 'a'), 7), at(layer('d', 'd', 1), 5), at(layer('x', 'x', 0, { deleted: f(true) }), 2)] })
  assert.deepEqual(layersOf(team).map((l) => l.id), ['d', 'c', 'a', 'b'])
  assert.deepEqual(madeOf(team), { x: 0, c: 1, d: 2, a: 3, b: 4 })
  // Renamed later, it keeps its colour.
  applyChanges(team, { seq: 12, layers: [at(layer('d', 'D', 1), 12)] })
  assert.equal(madeOf(team).d, 2)
})

test('a change to a layer or its rows is counted, others are not', () => {
  const team = emptyTeam()
  applyChanges(team, { seq: 1, layers: [layer('a', 'a'), layer('b', 'b')] })
  const before = stampOf(team, 'b')
  applyChanges(team, { seq: 2, rows: [row('r', 'a', {})] })
  assert.equal(stampOf(team, 'a'), 2)
  assert.equal(stampOf(team, 'b'), before)
})

test('a row knows when it was collected, from the server or as near as its fields tell', () => {
  const team = emptyTeam()
  const at = (value, time) => ({ value, at: time })
  applyChanges(team, { seq: 1, layers: [], rows: [
    { id: 'told', layer: 'l', owner: 'm', made_at: '2026-12-01T01:00:00Z', fields: { a: at(1, '2026-12-05T00:00:00Z') } },
    { id: 'guessed', layer: 'l', owner: 'm', fields: { a: at(1, '2026-12-05T00:00:00Z'), b: at(2, '2026-12-03T00:00:00Z') } },
  ] })
  assert.equal(team.rows.told.made, Date.parse('2026-12-01T01:00:00Z'))
  assert.equal(team.rows.guessed.made, Date.parse('2026-12-03T00:00:00Z'))
})

test('photos go with the row they hang on, whichever comes first, and go when they are deleted', () => {
  const team = emptyTeam()
  const photo = (id, name, more) => row(id, 'attachments', { target_layer: f('a'), target_row: f('r1'), file: f('ab12'), thumb: f(null), type: f('image/jpeg'), size: f(9), name: f(name), meta: f(null) }, more)
  applyChanges(team, { seq: 1, rows: [photo('p1', 'IMG_1.jpg'), photo('p2', 'IMG_2.jpg')] })
  applyChanges(team, { seq: 2, layers: [layer('a', 'a')], rows: [row('r1', 'a', {})] })
  assert.deepEqual(filesOf(team, 'r1').map((x) => x.name), ['IMG_1.jpg', 'IMG_2.jpg'])
  assert.equal(filesOf(team, 'r1')[0].sha256, 'ab12')
  applyChanges(team, { seq: 3, rows: [photo('p1', 'IMG_1.jpg', { deleted: f(true) })] })
  assert.deepEqual(filesOf(team, 'r1').map((x) => x.name), ['IMG_2.jpg'])
  assert.deepEqual(filesOf(team, 'nothing here'), [])
})
