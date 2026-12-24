import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import { areaIn, crosses, lengthIn, pathLength, ringArea, wayTo } from '../src/measure.js'
import { within } from '../src/near.js'
import { fileName, geoJsonOf, mayTake, namesOf, tableOf, taken, takesAllSeen } from '../src/take.js'

const data = (name) => JSON.parse(readFileSync(new URL(`data/${name}.json`, import.meta.url), 'utf8'))

test('lengths and bearings are what GeographicLib gives, to a millimetre in a hundred kilometres', () => {
  for (const { from, to, metres, bearing } of data('geod').ways) {
    const way = wayTo(from, to)
    assert.ok(Math.abs(way.metres - metres) < 0.001 + metres * 1e-8, `${way.metres} for ${metres}`)
    assert.ok(Math.abs(way.bearing - bearing) < 1e-3, `${way.bearing} for ${bearing}`)
  }
  assert.deepEqual(wayTo([108, 34], [108, 34]), { metres: 0, bearing: 0 })
  assert.equal(pathLength([[108, 34]]), 0)
  assert.ok(wayTo([0, 0], [179.9, 0.1]).metres > 19.9e6)
})

test('areas are what GeographicLib gives, across the date line and near the pole too', () => {
  for (const { ring, area } of data('geod').rings) {
    assert.ok(Math.abs(ringArea(ring) - area) < Math.max(0.01, area * 2e-5), `${ringArea(ring)} for ${area}`)
    assert.ok(Math.abs(ringArea([...ring].reverse()) - ringArea([...ring, ring[0]])) < area * 1e-9)
  }
  assert.equal(ringArea([[1, 1], [2, 2]]), 0)
})

test('edges that cross are found, however the corners go; touching, doubled and dented ones do not cross', () => {
  const box = [[108, 34], [108.01, 34], [108.01, 34.01], [108, 34.01]]
  assert.equal(crosses(box), false)
  assert.equal(crosses([box[0], box[2], box[1], box[3]]), true)
  assert.equal(crosses([box[0], box[1], box[3], box[2]]), true)
  assert.equal(crosses([box[0], box[0], box[1], box[2], box[2], box[3], box[0]]), false)
  assert.equal(crosses([box[0], box[1], [108.005, 34.004], box[2], box[3]]), false)
  // Across the date line, and a loop far along a long edge.
  assert.equal(crosses([[179.9, 0], [-179.9, 0], [-179.9, 1], [179.9, 1]]), false)
  assert.equal(crosses([[179.9, 0], [-179.9, 1], [-179.9, 0], [179.9, 1]]), true)
  assert.equal(crosses([[0, 0], [10, 0], [10, 5], [9, 5], [9, -1], [8, -1], [8, 5], [0, 5]]), true)
})

test('lengths and areas in the units people use', () => {
  assert.deepEqual([3.456, 456.78, 1234.5678, 123456.78].map(lengthIn), [{ n: 3.46, unit: 'metres' }, { n: 456.8, unit: 'metres' }, { n: 1.235, unit: 'kilometres' }, { n: 123.5, unit: 'kilometres' }])
  assert.deepEqual(areaIn(123456.7), [{ n: 12.346, unit: 'hectares' }, { n: 123457, unit: 'squareMetres' }])
  assert.deepEqual(areaIn(2.5e6), [{ n: 2.5, unit: 'squareKilometres' }, { n: 250, unit: 'hectares' }])
})

test('what lies within a distance is what shapely finds: points, lines, areas with holes and in parts', () => {
  const { shapes, cases } = data('near')
  const rows = shapes.map((geometry, id) => ({ id, geometry }))
  for (const { metres, near, unsure } of cases) {
    assert.ok(near.length > 0 && near.length < 60)
    const sure = (ids) => ids.filter((id) => !unsure.includes(id))
    assert.deepEqual(sure(within(rows.slice(0, 12), rows.slice(12), metres)), sure(near), `${metres} m`)
  }
})

test('a row is not near itself, one inside an area is near it, and ten thousand each way are quick', () => {
  const at = (id, x, y) => ({ id, geometry: { type: 'Point', coordinates: [x, y] } })
  assert.deepEqual(within([at('a', 1, 1)], [at('a', 1, 1), at('b', 1, 1)], 1), ['b'])
  const area = { id: 'z', geometry: { type: 'Polygon', coordinates: [[[0, 0], [1, 0], [1, 1], [0, 1], [0, 0]]] } }
  assert.deepEqual(within([area], [at('in', 0.5, 0.5), at('out', 1.5, 0.5)], 10), ['in'])
  assert.deepEqual(within([at('in', 0.5, 0.5)], [area], 10), ['z'])
  const many = (seed) => Array.from({ length: 1e4 }, (_, i) => at(`${seed}${i}`, 108 + ((i * 7919 + seed) % 10007) / 1e4, 34 + ((i * 104729 + seed) % 10009) / 1e4))
  const start = performance.now()
  within(many(1), many(2), 500)
  assert.ok(performance.now() - start < 3000)
})

test('who may take what out: all, their own, or nothing', () => {
  const access = (out, keep) => ({ leader: false, permissions: { export_data: out }, layers: { l: { keep_rows: keep } } })
  assert.deepEqual(['all', 'team', 'own', 'none'].map((k) => mayTake(access(true, k), 'l')), ['all', 'own', 'own', 'none'])
  assert.equal(mayTake(access(false, 'all'), 'l'), 'none')
  assert.equal(mayTake(access(true, 'all'), 'another'), 'none')
  assert.equal(mayTake(null, 'l'), 'none')
  assert.equal(mayTake({ leader: true }, 'l'), 'all')
  // What they see is only theirs: nothing is kept from them, however little keep_rows says.
  const sees = (view, keep) => ({ permissions: { export_data: true }, layers: { l: { view_rows: view, keep_rows: keep } } })
  assert.deepEqual([['all', 'all'], ['all', 'own'], ['own', 'own'], ['own', 'team'], ['own', 'none']].map((x) => takesAllSeen(sees(...x), 'l')), [true, false, true, true, false])
  assert.equal(takesAllSeen(null, 'l'), false)
  assert.deepEqual(taken(access(true, 'team'), 'l', [{ owner: 'me' }, { owner: 'you' }], 'me'), [{ owner: 'me' }])
})

const layer = { name: '采样/点', geometry: 'Point', fields: [{ id: 'a', name: '编号', type: 'string' }, { id: 'b', name: 'Au', type: 'real' }, { id: 'c', name: '编号', type: 'string' }, { id: 'd', name: '采集人', type: 'boolean' }, { id: 'e', name: '照片', type: 'json' }] }
const words = { owner: '采集人', made: '采集时间', lon: '经度', lat: '纬度', height: '高程', yes: '是', no: '否' }
const rows = [
  { id: '1', owner: 'x', made: Date.UTC(2026, 11, 1), fields: { a: '=1+1', b: 1.5, c: '-0.05', d: true, e: { k: 1 } }, at: { type: 'Point', coordinates: [108.5, 34] } },
  { id: '2', owner: 'gone', made: NaN, fields: { a: '甲,"乙"\n丙' }, at: null },
]
const how = { placeOf: (_, r) => r.at, words, names: { x: '李工' }, timeText: (ms) => (Number.isFinite(ms) ? new Date(ms).toISOString() : '') }

test('a table: names told apart, no formula, numbers left as they are, no place for a row without one', () => {
  const text = tableOf(layer, rows, how)
  const lines = text.slice(1).trimEnd().split('\r\n')
  assert.equal(lines[0], '编号,Au,编号_2,采集人_2,照片,采集人,采集时间,经度,纬度')
  assert.equal(lines[1], `'=1+1,1.5,-0.05,是,"{""k"":1}",李工,2026-12-01T00:00:00.000Z,108.5,34`)
  assert.equal(lines[2], '"甲,""乙""\n丙",,,,,,,,')
})

test('GeoJSON: outlines the way round RFC 7946 asks for, holes the other way, values as they are', () => {
  const box = (x, s, back) => { const r = [[x, 34], [x + s, 34], [x + s, 34 + s], [x, 34 + s], [x, 34]]; return back ? r.reverse() : r }
  const got = JSON.parse(geoJsonOf({ ...layer, geometry: 'Polygon' }, [{ ...rows[0], at: { type: 'Polygon', coordinates: [box(108, 1, true), box(108.2, 0.1)] } }, rows[1]], how))
  assert.deepEqual(got.features[0].geometry.coordinates, [box(108, 1), box(108.2, 0.1, true)])
  assert.deepEqual(got.features[0].properties, { 编号: '=1+1', Au: 1.5, 编号_2: '-0.05', 采集人_2: true, 照片: { k: 1 }, 采集人: '李工', 采集时间: '2026-12-01T00:00:00.000Z' })
  assert.equal(got.features[1].geometry, null)
})

test('heights that were collected go into files as they are, and nothing is added where there are none', () => {
  const three = { ...rows[0], fields: { ...rows[0].fields, geom: { type: 'Point', coordinates: [500000, 3765000, 1234.5] } } }
  const text = tableOf(layer, [three, rows[1]], how).trimEnd().split('\r\n')
  assert.match(text[0], /经度,纬度,高程$/)
  assert.match(text[1], /,108\.5,34,1234\.5$/)
  assert.match(text[2], /,,,$/)
  assert.deepEqual(JSON.parse(geoJsonOf(layer, [three], how)).features[0].geometry.coordinates, [108.5, 34, 1234.5])
  // An outline turned the other way keeps each corner's own height; a corner without one stays flat.
  const ring = [[0, 0, 1], [0, 10, 2], [10, 10], [0, 0, 1]]
  const area = { id: 'z', fields: { geom: { type: 'MultiPolygon', coordinates: [[ring]] } }, at: { type: 'MultiPolygon', coordinates: [[[[108, 34], [108, 35], [109, 35], [108, 34]]]] } }
  assert.deepEqual(JSON.parse(geoJsonOf({ ...layer, geometry: 'MultiPolygon' }, [area], how)).features[0].geometry.coordinates, [[[[108, 34, 1], [109, 35], [108, 35, 2], [108, 34, 1]]]])
})

test('names of fields and files', () => {
  assert.deepEqual(namesOf([{ id: 1, name: 'Name' }, { id: 2, name: 'name' }, { id: 3, name: 'name_2' }], []), { 1: 'Name', 2: 'name_2', 3: 'name_2_2' })
  assert.equal(fileName('a/b:c', 'csv'), 'a_b_c.csv')
  assert.equal(fileName('  ', 'csv'), 'geocrew.csv')
})
