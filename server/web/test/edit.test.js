import assert from 'node:assert/strict'
import { test } from 'node:test'
import { projection } from '../src/crs.js'
import { backOf, changesOf, may, same, textOf, valueOf } from '../src/edit.js'
import { blank, complete, crosses, geometryOf, handlesOf, inserted, middles, moved, shapeOf, without } from '../src/shape.js'

const f = (id, type) => ({ id, type })

test('what is typed becomes a value of the field, or says why not', () => {
  const v = (type, text) => valueOf(f('x', type), text)
  assert.deepEqual([v('integer', ' 12 '), v('integer', '1.5'), v('integer', '12D'), v('integer', '99999999999999999'), v('integer', '')], [{ value: 12 }, { wrong: 'needInteger' }, { wrong: 'needInteger' }, { wrong: 'tooLongNumber' }, { value: null }])
  assert.deepEqual([v('real', '-0.05'), v('real', '1e3'), v('real', '<0.05'), v('real', '1,5'), v('real', '0x10'), v('real', '.')], [{ value: -0.05 }, { value: 1000 }, { wrong: 'needNumber' }, { wrong: 'needNumber' }, { wrong: 'needNumber' }, { wrong: 'needNumber' }])
  assert.deepEqual([v('string', ' 两头有空格 '), v('string', ''), v('boolean', 'false'), v('date', '2026-02-03'), v('date', '3 Feb')], [{ value: ' 两头有空格 ' }, { value: null }, { value: false }, { value: '2026-02-03' }, { wrong: 'needDate' }])
})

test('only what was changed is sent, and what the form cannot hold is not touched', () => {
  const fields = [f('a', 'string'), f('n', 'integer'), f('t', 'datetime'), f('j', 'json'), f('odd', 'real')]
  const before = { a: '灰岩', n: null, t: '2026-12-24T03:04:05.678Z', j: { b: 1, a: 2 }, odd: '12D' }
  const texts = Object.fromEntries(fields.map((x) => [x.id, textOf(x, before[x.id])]))
  assert.deepEqual(changesOf(fields, before, texts), { set: {}, wrong: {} })
  assert.deepEqual(changesOf(fields, before, { ...texts, a: '', n: '7' }), { set: { a: null, n: 7 }, wrong: {} })
  assert.deepEqual(changesOf(fields, before, { ...texts, a: '砂岩', n: 'x' }), { set: { a: '砂岩' }, wrong: { n: 'needInteger' } })
  // Written the other way round, it is the same number.
  assert.deepEqual(changesOf([f('r', 'real')], { r: 1000 }, { r: '1e3' }).set, {})
  assert.ok(same({ a: 1, b: [1, { c: 2, d: 3 }] }, { b: [1, { d: 3, c: 2 }], a: 1 }))
  assert.ok(same(undefined, null) && !same('1', 1))
})

test('who may change a row', () => {
  const access = { leader: false, layers: { l: { edit_rows: 'own', delete_rows: 'none' }, m: { edit_rows: 'all' } } }
  assert.deepEqual([may(access, 'edit_rows', 'l', 'me', 'me'), may(access, 'edit_rows', 'l', 'me', 'li'), may(access, 'edit_rows', 'l', 'me'), may(access, 'delete_rows', 'l', 'me', 'me'), may(access, 'edit_rows', 'm', 'me', 'li'), may(access, 'edit_rows', 'gone', 'me'), may(null, 'edit_rows', 'l', 'me')], [true, false, true, false, true, false, false])
  assert.ok(may({ leader: true, layers: {} }, 'delete_rows', 'l', 'me', 'li'))
})

test('a change is taken back but for what someone changed since', () => {
  assert.deepEqual(backOf({ a: '灰岩', b: 1 }, { a: '砂岩', b: 2, c: 'new' }, { a: '砂岩', b: 3, c: 'new' }), { set: { a: '灰岩', c: null }, kept: ['b'] })
})

const plain = { forward: (p) => [p[0], p[1]], inverse: (p) => p, degrees: true }
const near = (a, b, d) => assert.ok(Math.hypot(a[0] - b[0], a[1] - b[1]) < d, `${a} is not ${b}`)

test('every kind of geometry comes back as it was, to the last digit', () => {
  const square = [[0, 0, 5], [4, 0, 5], [4, 4, 5], [0, 4, 5], [0, 0, 5]]
  const hole = [[1, 1, 5], [2, 1, 5], [2, 2, 5], [1, 1, 5]]
  for (const g of [
    { type: 'Point', coordinates: [115.123456789012, 40.1, 900] },
    { type: 'MultiPoint', coordinates: [[1, 2], [3, 4]] },
    { type: 'LineString', coordinates: [[1, 2], [3, 4], [1, 2]] },
    { type: 'MultiLineString', coordinates: [[[1, 2], [3, 4]], [[5, 6], [7, 8], [9, 9]]] },
    { type: 'Polygon', coordinates: [square, hole] },
    { type: 'MultiPolygon', coordinates: [[square, hole], [[[7, 7], [8, 7], [8, 8], [7, 7]]]] },
  ]) assert.deepEqual(geometryOf(shapeOf(g, plain), plain), g)
  assert.equal(shapeOf({ type: 'GeometryCollection', geometries: [] }, plain), null)
})

test('a corner moved, put in and taken out; the others are left alone', () => {
  const gauss = projection('EPSG:4547')
  const line = { type: 'LineString', coordinates: [[662073.29071234, 4431699.18, 812], [662421.99, 4431373.33, 820], [662673.44, 4431600.9, 830]] }
  const shape = shapeOf(line, gauss)
  near(shape.paths[0].corners[0].at, [115.898, 40.004], 1e-6)
  const out = geometryOf(moved(shape, 0, 1, [115.9025, 40.0]), gauss)
  assert.deepEqual([out.coordinates[0], out.coordinates[2]], [line.coordinates[0], line.coordinates[2]])
  // By PROJ (pyproj, EPSG:4490 to EPSG:4547).
  near(out.coordinates[1], [662467.0621, 4431263.2026], 0.002)
  assert.equal(out.coordinates[1][2], 820)
  const more = inserted(shape, 0, 3, [115.91, 40.0])
  assert.equal(geometryOf(more, gauss).coordinates[3][2], 830)
  assert.equal(geometryOf(without(more, 0, 0), gauss).coordinates.length, 3)
  assert.equal(without(without(shape, 0, 0), 0, 0), null)

  const ring = shapeOf({ type: 'Polygon', coordinates: [[[0, 0], [4, 0], [4, 4], [0, 0]]] }, plain)
  // The first corner is the last one too.
  assert.deepEqual(geometryOf(moved(ring, 0, 0, [1, 1]), plain).coordinates[0], [[1, 1], [4, 0], [4, 4], [1, 1]])
  assert.deepEqual(middles(ring).map((m) => [m.before, m.at]), [[1, [2, 0]], [2, [4, 2]], [3, [2, 2]]])
  assert.equal(without(ring, 0, 1), null)
})

test('the handles come in the order of the path: a corner, the place between, the next corner', () => {
  const degrees = projection('EPSG:4490')
  const names = (geometry) => handlesOf(shapeOf(geometry, degrees)).map((h) => `${h.kind[0]}${h.path}.${h.k}`).join(' ')
  assert.equal(names({ type: 'LineString', coordinates: [[0, 0], [1, 0], [1, 1]] }), 'c0.0 m0.1 c0.1 m0.2 c0.2')
  // The last side of a ring goes back to its first corner; a hole is a path of its own.
  assert.equal(names({ type: 'Polygon', coordinates: [[[0, 0], [9, 0], [9, 9], [0, 0]], [[1, 1], [2, 1], [2, 2], [1, 1]]] }), 'c0.0 m0.1 c0.1 m0.2 c0.2 m0.3 c1.0 m1.1 c1.1 m1.2 c1.2 m1.3')
  assert.equal(names({ type: 'MultiPoint', coordinates: [[0, 0], [1, 1]] }), 'c0.0 c1.0')
})

test('a new shape is whole once it has corners enough, and an area does not cross itself', () => {
  let s = blank('MultiPolygon')
  for (const [i, at] of [[0, 0], [4, 0], [4, 4]].entries()) {
    assert.equal(complete(s), false)
    assert.equal(geometryOf(s, plain), null)
    s = inserted(s, 0, i, at)
  }
  assert.deepEqual(geometryOf(s, plain), { type: 'MultiPolygon', coordinates: [[[[0, 0], [4, 0], [4, 4], [0, 0]]]] })
  assert.equal(crosses(s), false)
  assert.equal(crosses(inserted(s, 0, 3, [2, -2])), true)
  assert.equal(crosses(inserted(s, 0, 3, [0, 4])), false)
  assert.equal(crosses(shapeOf({ type: 'LineString', coordinates: [[0, 0], [2, 2], [0, 2], [2, 0]] }, plain)), false)
})
