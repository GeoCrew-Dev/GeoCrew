import assert from 'node:assert/strict'
import { test } from 'node:test'
import { anchorsOf, inside, repeatsAlong } from '../src/labels.js'

const near = (got, want, by = 1e-9) => got.forEach((v, i) => assert.ok(Math.abs(v - want[i]) < by, `${got} for ${want}`))

test('a short line is labelled in the middle of its length, turned with it and the right way up', () => {
  // On the equator, where a degree is as long either way: 0.003° then 0.001°, so the middle is on the first side.
  const [a, ...more] = anchorsOf({ type: 'LineString', coordinates: [[0, 0], [0.003, 0], [0.003, 0.001]] })
  assert.equal(more.length, 0)
  near(a.at, [0.002, 0])
  assert.equal(a.rotate, -0)
  assert.equal(anchorsOf({ type: 'LineString', coordinates: [[0.001, 0.001], [0, 0]] })[0].rotate.toFixed(3), '-45.000', 'drawn from right to left it still reads from the left')
})

test('a long line has its label again about every two kilometres, the middle first', () => {
  assert.deepEqual(repeatsAlong(500), [0.5])
  assert.deepEqual(repeatsAlong(4500), [0.5])
  assert.deepEqual(repeatsAlong(6100).map((x) => x.toFixed(3)), ['0.500', '0.167', '0.833'])
  assert.equal(repeatsAlong(1e6).length, 7)
})

test('an area is labelled inside itself: not in its hole, nor beside a bend; the largest part of several', () => {
  const box = (x, y, w, h) => [[x, y], [x + w, y], [x + w, y + h], [x, y + h], [x, y]]
  near(anchorsOf({ type: 'Polygon', coordinates: [box(115.9, 40, 0.2, 0.1)] })[0].at, [116, 40.05])
  const ring = { type: 'Polygon', coordinates: [box(0, 0, 9, 9), box(2, 2, 5, 5)] }
  assert.ok(inside(ring.coordinates, anchorsOf(ring)[0].at))
  const bent = { type: 'Polygon', coordinates: [[[0, 0], [10, 0], [10, 10], [9, 10], [9, 1], [0, 1], [0, 0]]] }
  assert.ok(inside(bent.coordinates, anchorsOf(bent)[0].at))
  const two = { type: 'MultiPolygon', coordinates: [[box(0, 0, 1, 1)], [box(5, 5, 3, 3)]] }
  near(anchorsOf(two)[0].at, [6.5, 6.5])
})

test('what has no inside or no length does no harm', () => {
  assert.deepEqual(anchorsOf({ type: 'LineString', coordinates: [[1, 1], [1, 1]] }), [])
  near(anchorsOf({ type: 'Polygon', coordinates: [[[0, 0], [1, 1], [2, 2], [0, 0]]] })[0].at, [0.75, 0.75])
  assert.deepEqual(anchorsOf({ type: 'MultiPolygon', coordinates: [] }), [])
  assert.deepEqual(anchorsOf({ type: 'Point', coordinates: [1, 1] }), [])
  assert.deepEqual(anchorsOf(null), [])
})
