import assert from 'node:assert/strict'
import { test } from 'node:test'
import { barFor, dms, scaleFor, zoomFor } from '../src/paper.js'

test('the scale of a sheet', () => {
  // 8 km by 5 km on 211 by 168 mm: 1 : 37 915 for the width, the next usual one up.
  assert.equal(scaleFor({ width: 8000, height: 5000 }, 211, 168), 50000)
  assert.equal(scaleFor({ width: 10, height: 10 }, 211, 168), 500)
  assert.equal(scaleFor({ width: 1e9, height: 1 }, 211, 168), 5e6)
  // On the equator a pixel at zoom 0 is a 512th of 40 075.017 km: 78 271.517 m; at 1 : 10 000 it is 2.645833 m.
  assert.ok(Math.abs(zoomFor(10000, 0) - Math.log2(78271.517 / 2.6458333)) < 1e-6)
  for (const [scale, metres, mm] of [[500, 20, 40], [10000, 500, 50], [25000, 1000, 40], [50000, 2000, 40], [5e6, 200000, 40]]) assert.deepEqual(barFor(scale), { metres, mm })
})

test('degrees along the edge', () => {
  assert.equal(dms(108.501389, true), '108°30′05″ E')
  assert.equal(dms(-33.99999), '34°00′00″ S')
  assert.equal(dms(0), '0°00′00″')
})
