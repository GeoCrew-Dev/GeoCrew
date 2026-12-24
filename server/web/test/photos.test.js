import assert from 'node:assert/strict'
import { test } from 'node:test'
import { playTime } from '../src/chat.js'
import { byDay, photosOf } from '../src/photos.js'
import { applyChanges, emptyTeam } from '../src/team.js'

const f = (value) => ({ value, by: 'm1', at: '2026-12-24T01:00:00Z', seq: 1 })
const row = (id, layer, fields, more) => ({ id, layer, owner: 'li', seq: 1, deleted: f(false), fields, ...more })
const photo = (id, on, made_at, more = {}) => row(id, 'attachments', { target_layer: f(on[0]), target_row: f(on), file: f(id), thumb: f(null), type: f('image/jpeg'), size: f(1), name: f(id), ...more }, { made_at, owner: 'zhang' })

test('the photos of the rows that are there, newest first, with what each is, who took it and what it hangs on', () => {
  const team = emptyTeam()
  applyChanges(team, {
    seq: 1,
    layers: [{ id: 'a', seq: 1 }, { id: 'b', seq: 1 }].map((l) => ({ ...l, name: f(l.id), geometry_type: 'Point', crs: 'EPSG:4326', fields: [], deleted: f(false) })),
    rows: [
      row('a1', 'a', {}), row('b1', 'b', {}), row('a2', 'a', {}, { deleted: f(true) }),
      photo('old', 'a1', '2026-12-01T04:00:00Z'), photo('new', 'b1', '2026-12-03T04:00:00Z'),
      photo('sound', 'a1', '2026-12-03T04:00:00Z', { type: f('audio/mp4') }),
      photo('film', 'a1', '2026-12-01T05:00:00Z', { type: f('video/mp4') }), photo('paper', 'a1', '2026-12-01T05:00:00Z', { type: f('application/pdf') }),
      photo('on a deleted row', 'a2', '2026-12-03T04:00:00Z'), photo('same day', 'a1', '2026-12-03T03:00:00Z'),
    ],
  })
  const all = photosOf(team, ['a', 'b'])
  assert.deepEqual(all.map((p) => [p.id, p.kind, p.owner, p.layer, p.row]), [
    ['new', 'photo', 'zhang', 'b', 'b1'], ['sound', 'sound', 'zhang', 'a', 'a1'], ['same day', 'photo', 'zhang', 'a', 'a1'], ['film', 'video', 'zhang', 'a', 'a1'], ['old', 'photo', 'zhang', 'a', 'a1'],
  ])
  assert.deepEqual(photosOf(team, ['a']).map((p) => p.id), ['sound', 'same day', 'film', 'old'])
  assert.deepEqual(byDay(all).map((d) => d.photos.length), [3, 2])
})

test('a photo without a time comes last, under no day', () => {
  assert.deepEqual(byDay([{ id: 'x', made: Date.UTC(2026, 11, 3, 12) }, { id: 'y', made: NaN }]).map((d) => d.day), ['2026-12-03', ''])
})

test('how long something plays', () => {
  assert.deepEqual([400, 6400, 59_700, 725_000].map(playTime), ['0:00', '0:06', '1:00', '12:05'])
})
