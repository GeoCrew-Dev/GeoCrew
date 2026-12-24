import assert from 'node:assert/strict'
import { test } from 'node:test'
import { flagAt, fromField, groupOf, isLate, putAside, sketched, sortedTasks, toField, withTasks } from '../src/tasks.js'

const task = (id, states, more = {}) => ({ id, seq: 1, due: null, cancelled_at: null, assignees: Object.entries(states).map(([member, state]) => ({ member, state })), ...more })

test('a page is put in: newer ones replace, older ones do not, those gone go', () => {
  const known = withTasks({}, { tasks: [task('a', { m: 'sent' }, { seq: 5 }), task('b', { m: 'sent' }, { seq: 6 })] })
  const next = withTasks(known, { tasks: [task('a', { m: 'done' }, { seq: 9 }), task('b', { m: 'done' }, { seq: 2 })], gone: ['x'] })
  assert.equal(next.a.assignees[0].state, 'done')
  assert.equal(next.b.assignees[0].state, 'sent')
  assert.deepEqual(Object.keys(withTasks(next, { tasks: [], gone: ['a'] })), ['b'])
  assert.equal(known.a.seq, 5)
})

test('a task is mine until I have done it, and over when all have or it is cancelled', () => {
  assert.equal(groupOf(task('a', { me: 'sent', you: 'done' }), 'me'), 'mine')
  assert.equal(groupOf(task('a', { me: 'done', you: 'doing' }), 'me'), 'others')
  assert.equal(groupOf(task('a', { you: 'seen' }), 'me'), 'others')
  assert.equal(groupOf(task('a', { me: 'done', you: 'done' }), 'me'), 'over')
  assert.equal(groupOf(task('a', { me: 'sent' }, { cancelled_at: '2026-12-24T00:00:00Z' }), 'me'), 'over')
})

test('late is past due and not over', () => {
  const now = Date.parse('2026-12-24T10:00:00Z')
  const due = '2026-12-24T09:59:00Z'
  assert.equal(isLate(task('a', { m: 'doing' }, { due }), now), true)
  assert.equal(isLate(task('a', { m: 'done' }, { due }), now), false)
  assert.equal(isLate(task('a', { m: 'doing' }), now), false)
})

test('due first, then without a time; over, the latest first', () => {
  const list = [task('none', {}, { seq: 9 }), task('late', {}, { due: '2026-12-25T00:00:00Z' }), task('soon', {}, { due: '2026-12-24T00:00:00+08:00' })]
  assert.deepEqual(sortedTasks(list, 'others').map((t) => t.id), ['soon', 'late', 'none'])
  assert.equal(sortedTasks(list, 'over')[0].id, 'none')
})

test('clicks become a geometry once there are enough', () => {
  assert.equal(sketched('Point', []), null)
  assert.deepEqual(sketched('Point', [[1, 2], [3, 4]]).coordinates, [3, 4])
  assert.equal(sketched('LineString', [[1, 2]]), null)
  assert.equal(sketched('Polygon', [[0, 0], [1, 0]]), null)
  assert.deepEqual(sketched('Polygon', [[0, 0], [1, 0], [1, 1]]).coordinates, [[[0, 0], [1, 0], [1, 1], [0, 0]]])
})

test('the flag stands on the middle of a line by length, not by corners', () => {
  assert.deepEqual(flagAt({ type: 'LineString', coordinates: [[0, 0], [0, 1], [0, 2], [0, 10]] }), [0, 5])
  assert.deepEqual(flagAt({ type: 'MultiLineString', coordinates: [[[5, 5], [5, 5]], [[0, 0], [0, 4]]] }), [0, 2])
  // A line of one place twice, as a slip of the finger makes.
  assert.deepEqual(flagAt({ type: 'LineString', coordinates: [[7, 7], [7, 7]] }), [7, 7])
  assert.deepEqual(flagAt({ type: 'Polygon', coordinates: [[[0, 0], [4, 0], [4, 2], [0, 2], [0, 0]]] }), [2, 1])
  assert.deepEqual(flagAt({ type: 'MultiPolygon', coordinates: [[[[9, 9], [9, 10], [10, 10], [9, 9]]], [[[0, 0], [4, 0], [4, 2], [0, 2], [0, 0]]]] }), [2, 1])
  assert.equal(flagAt(null), null)
})

test('a due time goes to the field and back in the computer\'s own time', () => {
  assert.equal(fromField(toField('2026-12-24T09:05:00.000Z')), '2026-12-24T09:05:00.000Z')
  assert.equal(toField(null), '')
  assert.equal(fromField(''), null)
})

test('a task being written is kept when something else is looked at, unless nothing was written', () => {
  const blank = { step: 'place', kind: 'Point', points: [[1, 2]], text: '', who: [], due: '' }
  assert.equal(putAside(null), null)
  assert.equal(putAside(blank), null)
  assert.deepEqual(putAside({ ...blank, text: 'x' }), { ...blank, text: 'x', aside: true })
  const was = { text: 'a', who: ['m', 'n'], due: '2026-12-24T10:00' }
  assert.equal(putAside({ ...blank, id: '1', ...was, who: ['n', 'm'], was }), null)
  assert.ok(putAside({ ...blank, id: '1', ...was, who: ['m', 'o'], was }).aside)
  assert.ok(putAside({ ...blank, id: '1', ...was, due: '', was }).aside)
})
