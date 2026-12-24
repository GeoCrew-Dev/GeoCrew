import assert from 'node:assert/strict'
import { test } from 'node:test'
import { byDay, photosOf } from '../src/photos.js'
import { applyChanges, emptyTeam } from '../src/team.js'

const f = (value) => ({ value, by: 'm1', at: '2026-12-24T01:00:00Z', seq: 1 })
const row = (id, layer, fields, more) => ({ id, layer, owner: 'li', seq: 1, deleted: f(false), fields, ...more })
const photo = (id, on, made_at, more = {}) => row(id, 'attachments', { target_layer: f(on[0]), target_row: f(on), file: f(id), thumb: f(null), type: f('image/jpeg'), size: f(1), name: f(id), ...more }, { made_at, owner: 'zhang' })

test('the photos of the rows that are there, newest first, with who took them and what they hang on', () => {
  const team = emptyTeam()
  applyChanges(team, {
    seq: 1,
    layers: [{ id: 'a', seq: 1 }, { id: 'b', seq: 1 }].map((l) => ({ ...l, name: f(l.id), geometry_type: 'Point', crs: 'EPSG:4326', fields: [], deleted: f(false) })),
    rows: [
      row('a1', 'a', {}), row('b1', 'b', {}), row('a2', 'a', {}, { deleted: f(true) }),
      photo('old', 'a1', '2026-12-01T04:00:00Z'), photo('new', 'b1', '2026-12-03T04:00:00Z'),
      photo('sound', 'a1', '2026-12-03T04:00:00Z', { type: f('audio/mp4') }),
      photo('on a deleted row', 'a2', '2026-12-03T04:00:00Z'), photo('same day', 'a1', '2026-12-03T03:00:00Z'),
    ],
  })
  const all = photosOf(team, ['a', 'b'])
  assert.deepEqual(all.map((p) => [p.id, p.owner, p.layer, p.row]), [['new', 'zhang', 'b', 'b1'], ['same day', 'zhang', 'a', 'a1'], ['old', 'zhang', 'a', 'a1']])
  assert.deepEqual(photosOf(team, ['a']).map((p) => p.id), ['same day', 'old'])
  assert.deepEqual(byDay(all).map((d) => d.photos.length), [2, 1])
})

test('a photo without a time comes last, under no day', () => {
  assert.deepEqual(byDay([{ id: 'x', made: Date.UTC(2026, 11, 3, 12) }, { id: 'y', made: NaN }]).map((d) => d.day), ['2026-12-03', ''])
})
