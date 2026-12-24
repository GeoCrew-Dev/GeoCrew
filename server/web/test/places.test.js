import assert from 'node:assert/strict'
import { test } from 'node:test'
import { crsName, drawable, offEarth, placeOf } from '../src/places.js'

const row = (geom) => ({ fields: { geom } })
const point = (...c) => row({ type: 'Point', coordinates: c })

test('a row is where its layer says it is, worked out once', () => {
  const layer = { crs: 'EPSG:4547', geometry: 'Point' }
  const r = point(662253.557, 4431258.647)
  const at = placeOf(layer, r)
  assert.ok(Math.abs(at.coordinates[0] - 115.9) < 1e-7 && Math.abs(at.coordinates[1] - 40) < 1e-7)
  assert.equal(placeOf(layer, r), at)
  assert.equal(placeOf(layer, row(null)), null)
  assert.equal(placeOf({ crs: 'EPSG:27700', geometry: 'Point' }, point(1, 2)), null)
})

test('only rows with a position off the earth are counted, not those without one', () => {
  const degrees = { crs: 'EPSG:4490', geometry: 'Point' }
  const rows = [point(116, 40), point(662253, 4431258), row(null), row(undefined), row({ type: 'MultiPoint', coordinates: [] })]
  assert.equal(offEarth(degrees, rows), 1)
  assert.equal(offEarth({ crs: 'EPSG:27700', geometry: 'Point' }, rows), 0, 'the layer says so itself')
  assert.equal(drawable({ crs: 'EPSG:4490', geometry: 'None' }), false)
})

test('a coordinate system by the name people know', () => {
  assert.equal(crsName('EPSG:27700'), 'EPSG:27700')
  assert.equal(crsName('PROJCRS["矿区 115.5",BASEGEOGCRS["China"]]'), '矿区 115.5')
  assert.equal(crsName('BOUNDCRS[SOURCECRS[PROJCRS["unknown",'), 'unknown')
})
