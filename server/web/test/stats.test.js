import assert from 'node:assert/strict'
import { test } from 'node:test'
import { columnsOver, csvOf, rangeOf, stacked, stepsOf, sumBy, valueKey, inOrder } from '../src/stats.js'

const cell = (day, member, rows, more = {}) => ({ day, member, layer: 'l', rows, ...more })

test('a choice of days', () => {
  assert.deepEqual(rangeOf('7', '2027-01-03'), { from: '2026-12-28', to: '2027-01-03' })
  assert.deepEqual(rangeOf('all', '2027-01-03'), { from: null, to: null })
  assert.deepEqual(rangeOf({ first: '2026-12-01', last: '' }, 'x'), { from: '2026-12-01', to: null })
})

test('columns over time leave no day out: days, weeks from Monday, months', () => {
  const days = columnsOver('2026-12-29', '2027-01-02')
  assert.deepEqual([days.unit, days.columns.map((c) => c.key)], ['day', ['2026-12-29', '2026-12-30', '2026-12-31', '2027-01-01', '2027-01-02']])
  // 2026-12-24 is a Thursday.
  const weeks = columnsOver('2026-09-10', '2026-12-24')
  assert.equal(weeks.unit, 'week')
  assert.deepEqual(weeks.columns[0], { key: '2026-09-10', from: '2026-09-10', to: '2026-09-13' })
  assert.deepEqual(weeks.columns.at(-1), { key: '2026-12-21', from: '2026-12-21', to: '2026-12-24' })
  for (const [i, c] of weeks.columns.entries()) if (i) assert.equal(new Date(`${c.from}T00:00:00Z`).getUTCDay(), 1)
  const months = columnsOver('2024-01-31', '2026-02-03')
  assert.deepEqual([months.unit, months.columns.length, months.columns[1].from, months.columns[1].to], ['month', 26, '2024-02-01', '2024-02-29'])
  assert.deepEqual(columnsOver('2026-12-02', '2026-12-01').columns, [])
})

test('cells are summed, lines apart from what has none', () => {
  const cells = [cell('2026-12-01', 'a', 2), cell('2026-12-02', 'a', 3, { metres: 10.5 }), cell('2026-12-02', 'b', 1, { metres: 0 })]
  assert.deepEqual([...sumBy(cells, (c) => c.member)], [['a', { rows: 5, metres: 10.5 }], ['b', { rows: 1, metres: 0 }]])
  assert.equal(sumBy(cells, (c) => c.day).get('2026-12-01').metres, null)
  assert.deepEqual([{ value: 'none' }, { value: null }, { value: null, other: true }, { value: 1 }, { value: '1' }].map(valueKey), ['"none"', 'none', 'other', '1', '"1"'])
})

test('people on top of one another, those past the last colour together, nothing lost', () => {
  const { columns } = columnsOver('2026-12-01', '2026-12-03')
  const cells = [cell('2026-12-01', 'a', 2), cell('2026-12-03', 'b', 3), cell('2026-12-03', 'c', 1), cell('2026-12-03', 'd', 4), cell('2026-12-09', 'a', 100)]
  const out = stacked(cells, columns, ['a', 'b', 'c', 'd'], 2)
  assert.deepEqual(out.map((c) => c.parts), [[2, 0, 0], [0, 0, 0], [0, 3, 5]])
  assert.deepEqual(out.map((c) => c.total), [2, 0, 8])
  const weeks = stacked([cell('2026-12-20', 'a', 1), cell('2026-12-21', 'a', 1)], columnsOver('2026-09-10', '2026-12-24').columns, ['a'], 7)
  assert.deepEqual(weeks.slice(-2).map((c) => c.total), [1, 1])
})

test('an axis has round steps of whole things and reaches the top', () => {
  assert.deepEqual(stepsOf(3), [0, 1, 2, 3])
  assert.deepEqual(stepsOf(37), [0, 10, 20, 30, 40])
  assert.deepEqual(stepsOf(0), [0, 1])
  for (const max of [1, 7, 99, 101, 12345, 1e6]) {
    const s = stepsOf(max)
    assert.ok(s.at(-1) >= max && s.length <= 6, `${max}: ${s}`)
  }
})

test('a file for a spreadsheet: quotes, new lines, no formulas', () => {
  assert.equal(csvOf([['日期', '人'], ['2026-12-24', '王,"队"'], [-1.5, null], ['=1+1', '两\n行'], ['-O₂', 'a']]), '\ufeff日期,人\r\n2026-12-24,"王,""队"""\r\n-1.5,\r\n\'=1+1,"两\n行"\r\n\'-O₂,a\r\n')
})

test('with more people than colours, those who collected most have one', () => {
  const cells = [['a', 1], ['b', 9], ['c', 2], ['d', 30], ['e', 4], ['gone', 50]].map(([member, rows]) => ({ day: '2026-12-01', member, layer: 'l', rows }))
  assert.deepEqual(inOrder(cells, ['a', 'b', 'c', 'd', 'e', 'idle'], 3), ['b', 'd', 'gone', 'a', 'c', 'e'])
  // Colours enough: everyone keeps theirs, whatever is counted.
  assert.deepEqual(inOrder(cells.slice(1, 2), ['a', 'b', 'c'], 3), ['a', 'b', 'c'])
})
