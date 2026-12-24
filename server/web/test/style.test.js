import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import { attitudeOf, boundText, css, haloOf, labelOf, lookOf, styleOf, writtenBy } from '../src/style.js'

const { cases } = JSON.parse(readFileSync(new URL('../../../protocol/testdata/styles/looks.json', import.meta.url), 'utf8'))

for (const c of cases) {
  test(`as on the phone: ${c.name}`, () => {
    const s = styleOf({ style: c.style, fields: c.fields }, c.made)
    assert.deepEqual({ fill: s.fill, shape: s.shape, zoom: s.zoom, label_size: s.labelSize, label_color: s.labelColor, label_zoom: s.labelZoom }, c.layer)
    for (const row of c.rows) {
      const values = Object.fromEntries(c.fields.filter((f) => f.name in row.properties).map((f) => [f.id, row.properties[f.name]]))
      const place = s.classOf(values)
      const { color, size, width } = lookOf(s, place)
      const got = { color, size, width, label: labelOf(s, values) }
      const about = JSON.stringify(row.properties)
      assert.deepEqual(got, { color: row.color, size: row.size, width: row.width, label: row.label }, about)
      if (c.style?.rules) assert.equal(place, row.rule ?? null, about)
      const a = attitudeOf(s, values)
      assert.deepEqual(a && [a.direction, a.dip], row.attitude ?? null, about)
    }
  })
}

const { cases: newer } = JSON.parse(readFileSync(new URL('../../../protocol/testdata/styles/lines.json', import.meta.url), 'utf8'))
for (const c of newer) {
  test(`the newer keys: ${c.name}`, () => {
    const s = styleOf({ style: c.style, fields: c.fields }, c.made)
    assert.deepEqual({ line: s.line, stroke: s.stroke, label_halo: s.labelHalo, label_offset: s.labelOffset }, c.layer)
    for (const { properties, ...want } of c.rows) {
      const values = Object.fromEntries(c.fields.filter((f) => f.name in properties).map((f) => [f.id, properties[f.name]]))
      const { pattern, mark, markLeft, ...look } = lookOf(s, s.classOf(values))
      assert.deepEqual({ ...look, label: labelOf(s, values) }, want, JSON.stringify(properties))
      assert.deepEqual([pattern, mark, markLeft], [null, null, false])
    }
  })
}

test('a rule that cannot be used says which and why', () => {
  const fields = [{ id: 'a', name: '深度', type: 'real' }]
  const { classes } = styleOf({ fields, style: { rules: [{ where: '"深度" > 1' }, { where: '"没了" > 1' }, { where: "date('now') > '2026'" }] } }, 0)
  assert.deepEqual(classes.map((r) => r.why), [undefined, 'field', 'web'])
  assert.equal(classes[2].what, 'date()')
})

test('styles that are no styles do no harm', () => {
  for (const style of [undefined, null, [], 'red', 7, { rules: [] }, { rules: [null] }, { field: '深度', ranges: [null, {}] }, { field: null, classes: 3 }, { classes: [] }]) {
    const s = styleOf({ fields: [{ id: 'a', name: '深度', type: 'real' }], style }, 0)
    assert.equal(lookOf(s, s.classOf({ a: 5 })).color, '#e53935')
  }
})

test('colours, halos and bounds as they are written', () => {
  assert.equal(css('#1e88e5'), '#1e88e5')
  assert.equal(css('#1e88e580'), 'rgba(30, 136, 229, 0.502)')
  assert.equal(haloOf('#ffffff'), '#000000')
  assert.equal(haloOf('#1565c0'), '#ffffff')
  assert.deepEqual([0, 20.5, 1234567.8, 0.00001234567, -3].map(boundText), ['0', '20.5', '1234570', '0.0000123457', '-3'])
})

test("the phone editor's conditions are read back", () => {
  assert.deepEqual(writtenBy(`"深度" > 10 AND "岩 ""性""" LIKE '%50\\%''s%' ESCAPE '\\'`), { conditions: [['深度', '>', '10'], ['岩 "性"', 'contains', "50%'s"]], all: true })
  assert.deepEqual(writtenBy(`("a" IS NULL OR "a" <> '灰岩') OR ("b" IS NULL OR trim("b") = '')`), { conditions: [['a', 'not', '灰岩'], ['b', 'empty', '']], all: false })
  assert.deepEqual(writtenBy('(CAST(trim("Au") AS REAL) = trim("Au") AND CAST(trim("Au") AS REAL) > 3.5)'), { conditions: [['Au', '>', '3.5']], all: true })
  assert.equal(writtenBy('"a" > 1 AND "b" > 2 OR "c" > 3'), null)
  assert.equal(writtenBy('length("a") > 3'), null)
})
