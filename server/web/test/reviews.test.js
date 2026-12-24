import assert from 'node:assert/strict'
import { test } from 'node:test'
import { beside, noReviews, queues, reviewOf, stateOf, withReviews } from '../src/reviews.js'

const review = (row, seq, state, verdict = null) => ({ layer: 'a', row, seq, state, verdict })
const row = (id, made, layer = 'a') => ({ id, layer, made })

test('a row without a review is still to be reviewed; an older answer does not undo a newer one', () => {
  let known = withReviews(noReviews, { layers: ['a'], reviews: [review('r1', 4, 'returned', { state: 'returned', note: '缺产状' })] })
  assert.equal(stateOf(known, 'r1'), 'returned')
  assert.equal(stateOf(known, 'r2'), 'pending')
  known = withReviews(known, { reviews: [review('r1', 9, 'pending', { state: 'returned', note: '缺产状' })] })
  known = withReviews(known, { layers: ['a', 'b'], reviews: [review('r1', 7, 'passed')] })
  assert.deepEqual(reviewOf(known, row('r1')), { state: 'pending', verdict: { state: 'returned', note: '缺产状' } })
  assert.deepEqual(known.layers, ['a', 'b'])
  assert.equal(reviewOf(known, row('x', 0, 'c')), null, 'a layer nobody reviews has no reviews to show')
  assert.deepEqual(noReviews.byRow, {}, 'what was there before is left as it was')
})

test('rows are gone through layer after layer, the first collected first, those without a time at the start', () => {
  const known = withReviews(noReviews, { layers: ['a', 'b'], reviews: [review('r2', 1, 'passed'), review('r3', 2, 'returned')] })
  const lists = queues(known, [
    { id: 'b', rows: [row('q1', 5, 'b')] },
    { id: 'c', rows: [row('off', 1, 'c')] },
    { id: 'a', rows: [row('r1', 30), row('r2', 10), row('r3', 5), row('r4', 20), row('r5', NaN)] },
  ])
  assert.deepEqual(lists.pending.map((r) => r.id), ['q1', 'r5', 'r4', 'r1'])
  assert.deepEqual(lists.passed.map((r) => r.id), ['r2'])
  assert.deepEqual(lists.returned.map((r) => r.id), ['r3'])
})

test('going on from a row that has left the list lands on what moved up into its place', () => {
  const list = ['a', 'b', 'd', 'e'].map((id) => row(id))
  assert.equal(beside(list, 'b', 1, 1).id, 'd')
  assert.equal(beside(list, 'c', 2, 1).id, 'd')
  assert.equal(beside(list, 'c', 2, -1).id, 'b')
  assert.equal(beside(list, 'e', 3, 1), null)
  assert.equal(beside(list, 'a', 0, -1), null)
  assert.equal(beside([], 'z', 0, 1), null)
})
