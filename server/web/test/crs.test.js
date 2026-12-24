import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import { parametersOf, projection, toMap } from '../src/crs.js'

const { cases } = JSON.parse(readFileSync(new URL('data/crs.json', import.meta.url), 'utf8'))

// How far apart two places are, in metres, near enough for millimetres.
function metres([x1, y1], [x2, y2]) {
  const r = Math.PI / 180
  return Math.hypot((x1 - x2) * Math.cos(y1 * r), y1 - y2) * 111320
}

test('every system lies where PROJ has it, as on the phone, to a centimetre', () => {
  assert.ok(cases.length > 250)
  for (const { name, crs, points } of cases) {
    const p = projection(crs)
    assert.ok(p, `${name} can be drawn`)
    for (const [xy, lonLat] of points) {
      const off = metres(p.forward(xy), lonLat)
      assert.ok(off < 0.01, `${name} at ${lonLat}: ${off} m off`)
      const back = p.inverse(lonLat)
      const away = p.degrees || Math.abs(xy[0]) <= 360 ? metres(back, xy) : Math.hypot(back[0] - xy[0], back[1] - xy[1])
      assert.ok(away < 0.02, `${name} back at ${lonLat}: ${away} m off`)
    }
  }
})

test('the runs of codes end where they end', () => {
  assert.match(parametersOf(4533), /lon_0=135 .*x_0=45500000 /)
  assert.match(parametersOf(4534), /lon_0=75 .*x_0=500000 /)
  assert.match(parametersOf(4512), /lon_0=135 .*x_0=500000 /)
  assert.match(parametersOf(2390), /lon_0=135 .*a=6378140 /)
  for (const code of [4651, 4657, 4801, 4811, 2391, 2443, 2326 + 3000, 21424, 21464, 32600, 32661, 0]) assert.equal(parametersOf(code), null, String(code))
})

test('what is not known is not guessed', () => {
  assert.equal(projection('EPSG:27700'), null)
  assert.equal(projection(''), null)
  assert.equal(projection(undefined), null)
  assert.equal(projection('矿区坐标系'), null)
  assert.equal(projection('LOCAL_CS["Nonearth",UNIT["Meter",1.0]]'), null)
  assert.equal(projection('ENGCRS["site",EDATUM["site"],CS[Cartesian,2],AXIS["x",east],AXIS["y",north],LENGTHUNIT["metre",1]]'), null)
  // On a datum of its own, with no word of how to get to WGS 84: Indian 1975 lies some 800 m off.
  assert.equal(projection('GEOGCS["Indian 1975",DATUM["Indian_1975",SPHEROID["Everest 1830",6377276.345,300.8017]],PRIMEM["Greenwich",0],UNIT["degree",0.0174532925199433]]'), null)
})

test('a geometry goes over whole, or not at all', () => {
  const { forward } = projection('EPSG:4547')
  const zone = { type: 'MultiPolygon', coordinates: [[[[500000, 4e6, 52], [501000, 4e6, 52], [501000, 4001000, 52], [500000, 4e6, 52]]]] }
  const there = toMap(zone, forward)
  assert.equal(there.type, 'MultiPolygon')
  assert.deepEqual(there.coordinates[0][0].map((p) => p.length), [2, 2, 2, 2])
  assert.ok(metres(there.coordinates[0][0][0], [114, 36.1303]) < 100)
  assert.deepEqual(zone.coordinates[0][0][0], [500000, 4e6, 52], 'the row keeps its own coordinates')

  const { forward: asIs } = projection('EPSG:4490')
  assert.equal(toMap({ type: 'LineString', coordinates: [[116, 40], [500000, 4430000]] }, asIs), null, 'metres taken for degrees')
  assert.equal(toMap({ type: 'Point', coordinates: [] }, asIs), null)
  assert.equal(toMap({ type: 'MultiPoint', coordinates: [] }, asIs), null)
  assert.equal(toMap({ type: 'Point', coordinates: [NaN, 3] }, asIs), null)
  assert.equal(toMap({ type: 'Point', coordinates: null }, asIs), null)
  assert.deepEqual(toMap({ type: 'GeometryCollection', geometries: [{ type: 'Point', coordinates: [1, 2, 3] }] }, asIs), { type: 'GeometryCollection', geometries: [{ type: 'Point', coordinates: [1, 2] }] })
})
