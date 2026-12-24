import assert from 'node:assert/strict'
import { test } from 'node:test'
import { boxOf, mainBox } from '../src/bounds.js'

test('the box of any geometry, and none for an empty one or one with no numbers', () => {
  assert.deepEqual(boxOf({ type: 'Point', coordinates: [116, 40, 52] }), [116, 40, 116, 40])
  assert.deepEqual(boxOf({ type: 'MultiPolygon', coordinates: [[[[1, 2], [3, 2], [3, 5], [1, 2]]], [[[-4, 0], [-3, 0], [-3, 1], [-4, 0]]]] }), [-4, 0, 3, 5])
  assert.deepEqual(boxOf({ type: 'GeometryCollection', geometries: [{ type: 'Point', coordinates: [1, 1] }, { type: 'Point', coordinates: [2, 3] }] }), [1, 1, 2, 3])
  for (const empty of [null, undefined, { type: 'MultiPoint', coordinates: [] }, { type: 'Point', coordinates: [NaN, 1] }, { type: 'Point', coordinates: [500000, 4430000] }]) assert.equal(boxOf(empty), null)
})

test('a point left at 0°, 0° does not shrink the survey to a dot', () => {
  const survey = Array.from({ length: 20 }, (_, i) => [115 + i / 64, 40, 115 + i / 64, 40 + i / 64])
  assert.deepEqual(mainBox([...survey, [0, 0, 0, 0], null]), [115, 40, 115.296875, 40.296875])
})

test('two areas worked in turn both count, and so does everything when there is little', () => {
  const north = Array.from({ length: 10 }, (_, i) => [115 + i / 64, 40, 115 + i / 64, 40])
  const south = Array.from({ length: 10 }, (_, i) => [113 + i / 64, 25, 113 + i / 64, 25])
  assert.deepEqual(mainBox([...north, ...south]), [113, 25, 115.140625, 40])
  assert.deepEqual(mainBox([[0, 0, 0, 0], [116, 40, 116, 40]]), [0, 0, 116, 40])
  assert.equal(mainBox([]), null)
  assert.equal(mainBox([null]), null)
  // Points all in one place are not far from themselves.
  assert.deepEqual(mainBox(Array(9).fill([1, 1, 1, 1])), [1, 1, 1, 1])
})
