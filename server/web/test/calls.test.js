import assert from 'node:assert/strict'
import { test } from 'node:test'
import { ago, answerOf, dues, helpFor, lateFor, ordered, withCalls, wrongDue } from '../src/calls.js'

const call = (id, author, more = {}, seq = 1) => ({ id, seq, author, call: { kind: 'help', ended_at: null, answers: [], ...more } })

test('only others\' open calls for help are shown, the latest first', () => {
  const calls = withCalls({}, [
    call('a', 'li'), call('b', 'zhao', {}, 9), call('mine', 'me'), call('over', 'li', { ended_at: '2026-12-24T00:00:00Z' }), call('roll', 'li', { kind: 'rollcall' }),
    { id: 'talk', seq: 3, author: 'li', text: 'hello' },
  ])
  assert.deepEqual(helpFor(calls, 'me').map((m) => m.id), ['b', 'a'])
  assert.equal(calls.talk, undefined)
  const ended = withCalls(calls, [call('b', 'zhao', { ended_at: '2026-12-24T00:00:00Z' }, 9), { id: 'a', seq: 1, author: 'li', deleted: true }])
  assert.deepEqual(helpFor(ended, 'me'), [])
})

test('my answer is found among the others', () => {
  const m = call('a', 'li', { answers: [{ member: 'x', state: 'coming' }, { member: 'me', state: 'seen' }] })
  assert.equal(answerOf(m, 'me'), 'seen')
  assert.equal(answerOf(m, 'you'), null)
})

test('how long ago', () => {
  const now = Date.parse('2026-12-24T10:00:00Z')
  assert.deepEqual(ago('2026-12-24T09:59:01Z', now), { n: 0, unit: 'justNow' })
  assert.deepEqual(ago('2026-12-24T10:05:00Z', now), { n: 0, unit: 'justNow' })
  assert.deepEqual(ago('2026-12-24T09:59:00Z', now), { n: 1, unit: 'minutesAgo' })
  assert.deepEqual(ago('2026-12-24T09:00:00Z', now), { n: 1, unit: 'hoursAgo' })
  assert.deepEqual(ago('2026-12-21T09:00:00Z', now), { n: 3, unit: 'daysAgo' })
})

const now = Date.parse('2026-12-24T10:00:00Z')
const at = (minutes) => new Date(now + minutes * 60e3).toISOString()
const roll = (id, author, waiting, due, seq, more) => call(id, author, { kind: 'rollcall', waiting, due: at(due), ...more }, seq)
const out = (id, author, due, seq, more) => call(id, author, { kind: 'outing', due: at(due), ...more }, seq)

test('calls come in the order they matter', () => {
  const calls = withCalls({}, [
    roll('done', 'li', [], -60, 9, { ended_at: at(-1) }), out('fine', 'li', 60, 8), roll('answer', 'li', ['me'], 5, 3), roll('other', 'li', ['you'], 5, 7), out('late', 'li', -5, 2), call('help', 'li', {}, 1),
  ])
  assert.deepEqual(ordered(calls, 'me', now).map((m) => m.id), ['help', 'late', 'answer', 'fine', 'other', 'done'])
})

test('others not back are told of once the server says so, the longest first, and not when they are', () => {
  const calls = withCalls({}, [
    out('a', 'li', -5, 1, { late_at: at(-4) }), out('b', 'zhao', -50, 2, { late_at: at(-49) }), out('mine', 'me', -5, 3, { late_at: at(-4) }), out('soon', 'li', -1, 4), out('back', 'li', -9, 5, { late_at: at(-8), ended_at: at(0) }),
  ])
  assert.deepEqual(lateFor(calls, 'me').map((m) => m.id), ['b', 'a'])
})

test('what is mine to do: answer a roll call, look who is missing, say I am back', () => {
  const calls = withCalls({}, [
    roll('answer', 'li', ['you', 'me'], 5, 1), roll('answered', 'li', ['you'], 5, 2), roll('mine', 'me', ['you'], -1, 3), roll('running', 'me', ['you'], 1, 4), roll('all', 'me', [], -1, 5),
    out('gone', 'me', -1, 6), out('out', 'me', 1, 7), out('theirs', 'li', -1, 8, { late_at: at(0) }), roll('over', 'li', ['me'], -9, 9, { ended_at: at(0) }),
  ])
  assert.deepEqual(dues(calls, 'me', now).map(({ m, what }) => [m.id, what]), [['gone', 'back'], ['answer', 'here'], ['mine', 'missing']])
})

test('a time to be back by is ahead, within seven days', () => {
  assert.equal(wrongDue(NaN, now), 'dueNone')
  assert.equal(wrongDue(Date.parse('2026-12-24T08:00:00Z'), now), 'duePast')
  assert.equal(wrongDue(now, now), 'duePast')
  assert.equal(wrongDue(now + 7 * 86400e3 + 1, now), 'dueFar')
  assert.equal(wrongDue(now + 60e3, now), null)
})
