import assert from 'node:assert/strict'
import { beforeEach, mock, test } from 'node:test'
import { follow } from '../src/data.js'

// A browser with as much as the realtime channel needs, whose sockets do what a test says.
let sockets, page, doc
beforeEach(() => {
  sockets = []
  page = new EventTarget()
  doc = Object.assign(new EventTarget(), { hidden: false })
  globalThis.WebSocket = class {
    constructor(url) {
      Object.assign(this, { url, sent: [], readyState: 1 })
      sockets.push(this)
    }
    send(text) { this.sent.push(text) }
    close() { this.closed = true }
    say(m) { this.onmessage?.({ data: JSON.stringify(m) }) }
  }
  Object.assign(globalThis, { document: doc, location: { protocol: 'https:', host: 'h' }, addEventListener: page.addEventListener.bind(page), removeEventListener: page.removeEventListener.bind(page) })
  mock.timers.reset()
  mock.timers.enable({ apis: ['setTimeout', 'setInterval', 'Date'], now: 1e12 })
})

const started = () => {
  const heard = []
  const stop = follow('w', (m) => heard.push(m.type))
  return { heard, stop }
}

test('a line that goes says so, and is opened again', () => {
  const { heard, stop } = started()
  sockets[0].say({ type: 'hello' })
  sockets[0].onclose({ code: 1006 })
  assert.deepEqual(heard, ['hello', 'lost'])
  mock.timers.tick(1300)
  assert.equal(sockets.length, 2)
  sockets[1].say({ type: 'hello' })
  assert.deepEqual(heard, ['hello', 'lost', 'hello'])
  stop()
})

test('a line that only stays silent is given up; one that answers is kept', () => {
  const { heard, stop } = started()
  sockets[0].say({ type: 'hello' })
  for (let i = 0; i < 9; i++) {
    mock.timers.tick(20e3)
    assert.equal(sockets[0].sent.length, i + 1)
    sockets[0].say({ type: 'pong' })
  }
  assert.deepEqual(heard, ['hello'])
  mock.timers.tick(60e3)
  assert.deepEqual(heard, ['hello', 'lost'])
  assert.ok(sockets[0].closed)
  mock.timers.tick(1300)
  assert.equal(sockets.length, 2)
  stop()
})

test('back on a network, it does not wait its turn', () => {
  const { heard, stop } = started()
  page.dispatchEvent(new Event('offline'))
  assert.deepEqual(heard, ['lost'])
  for (let i = 0; i < 6; i++) {
    mock.timers.tick(80e3)
    sockets.at(-1).onclose?.({ code: 1006 })
  }
  const before = sockets.length
  mock.timers.tick(5e3)
  assert.equal(sockets.length, before)
  page.dispatchEvent(new Event('online'))
  assert.equal(sockets.length, before + 1)
  // Told twice, it does not open two.
  page.dispatchEvent(new Event('online'))
  assert.equal(sockets.length, before + 1)
  stop()
  mock.timers.tick(200e3)
  assert.equal(sockets.length, before + 1)
})

test('put out of the team, it stops', () => {
  const { heard, stop } = started()
  sockets[0].onclose({ code: 4401 })
  mock.timers.tick(200e3)
  assert.deepEqual(heard.slice(0, 1), ['gone'])
  stop()
})
