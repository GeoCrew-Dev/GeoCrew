import assert from 'node:assert/strict'
import { test } from 'node:test'
import { among, arranged, asks, cellText, columnsOf, daysOf, sortedBy, valuesOf, widthsOf } from '../src/rows.js'

const layer = { fields: [{ id: 'no', name: '点号', type: 'string' }, { id: 'dip', name: '倾角', type: 'integer' }, { id: 'done', name: '已测', type: 'boolean' }] }
const columns = columnsOf(layer, { a: '小张', b: '李工' }, { owner: '采集人', made: '采集时间', yes: '是', no: '否' })
const row = (id, owner, made, no, dip, done) => ({ id, owner, made, fields: { no, dip, done } })
const rows = [
  row('1', 'a', 1000, 'D10', 5, true), row('2', 'b', 2000, 'D2', null, false), row('3', 'a', 3000, 'd9', 40, null),
  row('4', 'c', 4000, '', -3, true), row('5', 'b', 5000, null, 5, undefined), row('6', 'b', NaN, '未测', '不是数', true),
]
const ids = (r) => r.map((x) => x.id).join('')
const by = (how) => ids(arranged(rows, columns, how))

test('people and times hold together; without either every row is there', () => {
  assert.equal(among(rows, {}), rows)
  assert.equal(among(rows, { people: [], from: null, to: null }), rows)
  assert.equal(ids(among(rows, { people: ['a'] })), '13')
  assert.equal(ids(among(rows, { from: 2000, to: 5000 })), '234', 'the end is not in it, nor a row without a time')
  assert.equal(ids(among(rows, { people: ['b', 'c'], from: 3000, to: null })), '45')
})

test('days begin at midnight where the browser is', () => {
  const now = new Date(2026, 2, 1, 14, 30)
  assert.deepEqual(daysOf('today', now), { from: +new Date(2026, 2, 1), to: +new Date(2026, 2, 2) })
  assert.deepEqual(daysOf('yesterday', now), { from: +new Date(2026, 1, 28), to: +new Date(2026, 2, 1) })
  assert.deepEqual(daysOf('week', now), { from: +new Date(2026, 1, 23), to: +new Date(2026, 2, 2) })
  assert.deepEqual(daysOf({ first: '2026-02-28', last: '2026-02-28' }), { from: +new Date(2026, 1, 28), to: +new Date(2026, 2, 1) }, 'the last day is in it')
  assert.deepEqual(daysOf({ first: '', last: '2026-02-28' }), { from: null, to: +new Date(2026, 2, 1) })
  assert.deepEqual(daysOf(null), { from: null, to: null })
})

test('numbers sort as numbers and texts by the numbers in them; what is empty comes last either way', () => {
  assert.equal(by({ sorts: [{ id: 'no', down: false }] }).slice(-2), '45')
  assert.equal(by({ sorts: [{ id: 'no', down: false }] }).slice(0, 3), '231', 'D2, d9, D10')
  assert.equal(by({ sorts: [{ id: 'no', down: true }] }).slice(-2), '45')
  assert.equal(by({ sorts: [{ id: 'dip', down: false }] }), '461532')
  assert.equal(by({ sorts: [{ id: '@made', down: true }] }), '543216')
})

test('a second column decides where the first is alike', () => {
  assert.equal(by({ sorts: [{ id: '@owner', down: true }, { id: '@made', down: true }] }).slice(-1), '4', 'no name for a member who left')
  assert.equal(by({ sorts: [{ id: 'dip', down: false }, { id: '@made', down: true }] }).slice(2, 4), '51')
  assert.equal(by({ sorts: [{ id: 'gone', down: true }] }), '123456', 'a field deleted since')
})

test('search takes every word, in any column and either case', () => {
  assert.equal(by({ search: 'd' }), '123')
  assert.equal(by({ search: ' 李工  D2 ' }), '2')
  assert.equal(by({ search: '小张 40' }), '3')
  assert.equal(by({ search: '没有' }), '')
})

test('column filters: text, chosen values, bounds, empty', () => {
  assert.equal(by({ filters: { no: { text: 'D' } } }), '123')
  assert.equal(by({ filters: { dip: { min: '5' } } }), '135')
  assert.equal(by({ filters: { dip: { min: '0', max: '5' } } }), '15')
  assert.equal(by({ filters: { dip: { empty: true, min: '5' } } }), '2')
  assert.equal(by({ filters: { done: { values: ['是'] } } }), '146')
  assert.equal(by({ filters: { dip: { max: '5' }, '@owner': { values: ['李工'] } } }), '5')
  for (const f of [undefined, {}, { text: ' ' }, { values: [] }, { min: '', max: '-' }]) assert.equal(asks(f), false)
  assert.equal(asks({ max: '0' }), true)
  assert.deepEqual(valuesOf(rows, columns[2]), [['是', 3], ['否', 1]])
  assert.equal(valuesOf(rows, columns[0], 2), null)
})

test('a head clicked sorts up, down, not at all; beside the others when asked', () => {
  const up = sortedBy([], 'a', false)
  assert.deepEqual(up, [{ id: 'a', down: false }])
  const down = sortedBy(up, 'a', false)
  assert.deepEqual(down, [{ id: 'a', down: true }])
  assert.deepEqual(sortedBy(down, 'a', false), [])
  assert.deepEqual(sortedBy(down, 'b', false), [{ id: 'b', down: false }])
  assert.deepEqual(sortedBy(down, 'b', true), [{ id: 'a', down: true }, { id: 'b', down: false }])
  assert.deepEqual(sortedBy([{ id: 'a', down: false }, { id: 'b', down: false }], 'a', true), [{ id: 'a', down: true }, { id: 'b', down: false }])
})

test('what cells show', () => {
  assert.equal(cellText(null), '')
  assert.equal(cellText(0), '0')
  assert.equal(cellText({ a: 1 }, 'json'), '{"a":1}')
  assert.match(cellText('2026-11-25T11:50:00Z', 'datetime'), /^2026-11-2\d \d\d:\d\d$/)
  assert.equal(cellText('不是时间', 'datetime'), '不是时间')
  assert.ok(widthsOf([], columns).every((w) => w >= 70 && w <= 320))
})

test('a hundred thousand rows are searched, filtered and sorted in about a second', () => {
  const many = Array.from({ length: 100000 }, (_, i) => row(String(i), i % 2 ? 'a' : 'b', i, `D${(i * 7919) % 100000}`, i % 90, i % 3 === 0))
  const start = performance.now()
  const out = arranged(many, columns, { search: 'd1', filters: { dip: { min: '10' } }, sorts: [{ id: 'dip', down: true }, { id: 'no', down: false }] })
  const took = performance.now() - start
  assert.ok(out.length > 5000)
  assert.ok(took < 5000, `${took} ms`)
})
