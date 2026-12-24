import assert from 'node:assert/strict'
import { test } from 'node:test'
import { badge, breaks, editable, kindOf, mayKeep, mentionsIn, pieces, putMessages, sizeText, sortedChannels, unreadOf, withMessage } from '../src/chat.js'

const m = (id, seq, more = {}) => ({ id, seq, author: 'a', at: '2026-12-24T01:00:00Z', text: id, ...more })

test('messages keep their order whenever they come, and a changed one takes the place of the old', () => {
  const list = putMessages([m('b', 2), m('d', 4)], [m('c', 3), m('a', 1), m('b', 2, { text: 'changed' })])
  assert.deepEqual(list.map((x) => x.text), ['a', 'changed', 'c', 'd'])
})

test('a new message is unread unless it is mine or being read; one heard twice counts once', () => {
  const channels = [{ id: 'lobby', last_seq: 5, unread: 1 }, { id: 'x', last_seq: 0, unread: 0 }]
  const once = withMessage(channels, 'lobby', m('n', 6), 'me', false)
  assert.equal(once[0].unread, 2)
  assert.equal(withMessage(once, 'lobby', m('n', 6), 'me', false)[0].unread, 2)
  assert.equal(withMessage(channels, 'lobby', m('n', 6, { author: 'me' }), 'me', false)[0].unread, 1)
  assert.equal(withMessage(channels, 'lobby', m('n', 6), 'me', true)[0].last_seq, 6)
  assert.equal(unreadOf(once), 2)
  assert.equal(badge(100), '99+')
})

test('the lobby is first, direct messages last, the latest of them on top', () => {
  const channels = [{ id: 'd1', kind: 'dm', last_seq: 3 }, { id: 'z', kind: 'channel', last_seq: 9 }, { id: 'd2', kind: 'dm', last_seq: 8 }, { id: 'lobby', kind: 'channel', last_seq: 0 }, { id: 'a', kind: 'channel', last_seq: 0 }]
  assert.deepEqual(sortedChannels(channels, (c) => c.id).map((c) => c.id), ['lobby', 'a', 'z', 'd2', 'd1'])
})

test('only people picked and still named are mentioned, the longer name before one it begins with', () => {
  const names = { a: '小张', b: '小张三', c: '李工' }
  assert.deepEqual(mentionsIn('@小张三 过来', ['b', 'c', 'b'], names), ['b'])
  assert.deepEqual(pieces('@小张三 和 @李工，@小张', ['a', 'b'], names), [{ text: '@小张三', member: 'b' }, { text: ' 和 @李工，' }, { text: '@小张', member: 'a' }])
  assert.deepEqual(pieces('没有人', undefined, names), [{ text: '没有人' }])
})

test('my own text can be changed for five minutes', () => {
  const now = Date.parse('2026-12-24T01:04:59Z')
  assert.equal(editable(m('x', 1), 'a', now), true)
  assert.equal(editable(m('x', 1), 'a', now + 2000), false)
  assert.equal(editable(m('x', 1), 'b', now), false)
  assert.equal(editable(m('x', 1, { text: undefined }), 'a', now), false)
})

test('files by what a browser can do with them', () => {
  assert.equal(kindOf({ type: 'audio/mp4', duration_ms: 3000 }), 'voice')
  assert.equal(kindOf({ type: 'audio/mp4' }), 'file')
  assert.equal(kindOf({ type: 'image/jpeg' }), 'image')
  assert.equal(kindOf({ type: 'image/svg+xml' }), 'file', 'it can hold scripts')
  assert.equal(kindOf({ type: 'image/heic' }), 'file')
  assert.equal(kindOf({ type: 'video/mp4' }), 'video')
  assert.deepEqual([500, 1024, 1536 * 1024, 200 * 1024 * 1024, 1048575].map(sizeText), ['500 B', '1.0 KB', '1.5 MB', '200 MB', '1.0 MB'])
})

test('names and times are written where they change', () => {
  assert.deepEqual(breaks(null, m('a', 1)), { time: true, name: true })
  assert.deepEqual(breaks(m('a', 1), m('b', 2, { at: '2026-12-24T01:05:00Z' })), { time: false, name: false })
  assert.deepEqual(breaks(m('a', 1), m('b', 2, { author: 'b' })), { time: false, name: true })
  assert.deepEqual(breaks(m('a', 1), m('b', 2, { at: '2026-12-24T01:30:00Z' })), { time: true, name: true })
})

test('files leave the page only where everything may stay with the member', () => {
  assert.equal(mayKeep(null), false)
  assert.equal(mayKeep({ leader: true, permissions: {}, layers: {} }), true)
  assert.equal(mayKeep({ leader: false, permissions: { keep_rows: 'all' }, layers: { a: { keep_rows: 'all' } } }), true)
  assert.equal(mayKeep({ leader: false, permissions: { keep_rows: 'all' }, layers: { a: { keep_rows: 'own' } } }), false)
  assert.equal(mayKeep({ leader: false, permissions: { keep_rows: 'team' }, layers: {} }), false)
})
