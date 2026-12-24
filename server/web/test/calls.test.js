import assert from 'node:assert/strict'
import { test } from 'node:test'
import { ago, answerOf, helpFor, withCalls } from '../src/calls.js'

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
