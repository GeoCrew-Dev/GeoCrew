import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import { condition, SqlError, textOf, valueOf } from '../src/sql.js'

const shared = JSON.parse(readFileSync(new URL('../../../protocol/testdata/styles/rules.json', import.meta.url), 'utf8'))

for (const { where, meets } of shared.cases) {
  test(`as SQLite has it: ${where}`, () => {
    const holds = condition(where, shared.fields)
    assert.deepEqual(shared.rows.map((r, i) => (holds(r) ? i : -1)).filter((i) => i >= 0), meets)
  })
}

test('what cannot be used says why', () => {
  for (const where of shared.unusable) assert.throws(() => condition(where, shared.fields), SqlError, where)
  const why = (where) => {
    try {
      condition(where, shared.fields)
    } catch (e) {
      return e.why
    }
  }
  assert.equal(why('"没有的字段" > 1'), 'field')
  // The phone can work these out and the web page cannot: the page has to say so, not draw them as if they were wrong.
  for (const where of ["date(\"日期\") > '2026-01-01'", 'fid = 1', '"日期" < CURRENT_DATE', '"深度" IN (1) OR "Rock" REGEXP \'x\'', '"深度" > (SELECT 1)']) assert.equal(why(where), 'web', where)
  assert.equal(why('"深度" >'), 'broken')
  // Names every object has are no functions.
  assert.equal(why('constructor("深度")'), 'web')
})

test('numbers as SQLite writes them', () => {
  // From sqlite3: SELECT CAST(x AS TEXT).
  for (const [v, text] of [[5, '5.0'], [0.1 + 0.2, '0.3'], [1e15, '1.0e+15'], [123456789012345, '123456789012345.0'], [0.00001, '1.0e-05'], [0.0001, '0.0001'], [-2.5, '-2.5'], [1.5e300, '1.5e+300'], [7n, '7'], [0, '0.0']]) {
    assert.equal(textOf(v), text)
  }
  assert.equal(valueOf('9223372036854775807 + 1', [], {}), 9223372036854775808)
  assert.equal(valueOf('7 / 2', [], {}), 3n)
  assert.equal(valueOf('-7 / 2.0', [], {}), -3.5)
})
