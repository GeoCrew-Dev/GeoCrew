import assert from 'node:assert/strict'
import { test } from 'node:test'
import { applyChanges, countOf, emptyTeam, layersOf, rowsOf } from '../src/team.js'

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

test("layers go by the team's order, then by name; deleted ones are left out", () => {
  const team = emptyTeam()
  applyChanges(team, { seq: 1, layers: [layer('c', 'c', 2), layer('b', 'b'), layer('a', 'a'), layer('d', 'd', 1), layer('x', 'x', 0, { deleted: f(true) })] })
  assert.deepEqual(layersOf(team).map((l) => l.id), ['a', 'b', 'd', 'c'])
})
