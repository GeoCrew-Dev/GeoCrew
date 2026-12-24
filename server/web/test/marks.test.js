import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import { marksAlong, markHeight } from '../src/marks.js'
import { ROCKS, tileOf } from '../src/rocks.js'
import { lookOf, styleOf } from '../src/style.js'

const read = (name) => JSON.parse(readFileSync(new URL(`../../../protocol/testdata/styles/${name}`, import.meta.url), 'utf8'))
const { cases, marks } = read('marks.json')

for (const c of cases) {
  test(`what fills areas and stands along lines: ${c.name}`, () => {
    const s = styleOf({ style: c.style, fields: c.fields }, c.made)
    for (const { properties, ...want } of c.rows) {
      const { pattern, mark, markLeft } = lookOf(s, s.classOf(Object.fromEntries(c.fields.map((f) => [f.id, properties[f.name]]))))
      assert.deepEqual({ pattern, mark, mark_left: markLeft }, want, JSON.stringify(properties))
    }
  })
}

test('marks stand where the phone puts them', () => {
  for (const m of marks) {
    const got = marksAlong(m.mark, m.line, m.high, m.left)
    assert.equal(got.length, m.count, JSON.stringify(m))
    m.first?.flat().forEach((v, i) => assert.ok(Math.abs(got[0].ring.flat()[i] - v) < 1e-4, `${JSON.stringify(m)}: ${got[0].ring}`))
  }
})

test('awkward lines are no trouble', () => {
  assert.equal(marksAlong('thrust', [[0, 0], [36, 0]], 0).length, 0)
  assert.equal(marksAlong('thrust', [[1, 1]], 1).length, 0)
  assert.equal(marksAlong('normal', [[0, 0], [1e6, 0]], 1).length, 5000)
  // Round a corner, with a doubled point: a tooth's foot stays by the line.
  for (const { ring } of marksAlong('thrust', [[0, 0], [10, 0], [10, 0], [10, 10]], 1)) assert.ok(ring.every(([x, y]) => x > -0.01 && x < 11 && y > -1.1 && y < 10.01), String(ring))
  assert.ok(marksAlong('thrust', [[0, 0], [10, 0], [0, 0]], 1).every(({ ring }) => ring.flat().every(Number.isFinite)))
  assert.deepEqual([markHeight(1), markHeight(10)], [7, 22])
})

test("rocks' patterns are those of the phone", () => {
  const { patterns } = read('patterns.json')
  assert.deepEqual(ROCKS, Object.fromEntries(patterns.map(({ id, width, height, strokes }) => [id, { width, height, strokes }])))
  // What a tile is laid out of covers what comes in from beside it: nothing reaches further than one tile.
  for (const [id, rock] of Object.entries(ROCKS)) {
    assert.equal(tileOf(rock).length, 9 * rock.strokes.length)
    for (const s of rock.strokes) {
      const at = s.line ?? s.patch ?? [s.dot ?? s.ring]
      assert.ok(at.every(([x, y]) => x >= -rock.width && x <= 2 * rock.width && y >= -rock.height && y <= 2 * rock.height), id)
    }
  }
})
