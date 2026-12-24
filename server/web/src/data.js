import { api } from './api.js'
import { applyChanges } from './team.js'

// Brings [team] up to date: every change since its seq, page after page. Returns the ids of rows that came in.
// [onPage] hears how many came after each page.
export async function pull(ws, team, onPage) {
  const came = []
  for (;;) {
    const { data } = await api('GET', `/api/v1/workspaces/${ws}/changes?since=${team.seq}&limit=1000`)
    came.push(...applyChanges(team, data))
    onPage?.(came.length)
    if (!data.more) return came
  }
}

export async function members(ws) {
  const { data } = await api('GET', `/api/v1/workspaces/${ws}/members`)
  const names = {}
  for (const m of data || []) names[m.id] = m.nickname
  return names
}

// How often a silent line is asked for a word. Two asked for in vain, and it is taken for dead: counted, not timed, as a
// page in the background is run only now and then.
const ASK = 20e3

// The workspace's realtime channel (protocol v1 10), signed in by the session cookie; it reconnects after a drop,
// waiting longer each time but at once when the computer is back on a network, and stops for good once the server says
// this device is out (4401). [onMessage] also hears { type: 'lost' } each time the line is gone: after a pulled cable a
// socket stays open for minutes and says nothing, so the server is asked for a word now and then (10.2).
export function follow(ws, onMessage) {
  let socket = null
  let wait = 1000
  let stopped = false
  let timer
  let heard = 0
  let asked = 0
  const drop = () => {
    if (!socket) return
    const old = socket
    socket = null
    old.onmessage = old.onclose = null
    old.close()
    onMessage({ type: 'lost' })
  }
  const later = () => {
    clearTimeout(timer)
    timer = setTimeout(open, wait + Math.random() * wait * 0.25)
    wait = Math.min(wait * 2, 60000)
  }
  const open = () => {
    const proto = location.protocol === 'https:' ? 'wss:' : 'ws:'
    const mine = (socket = new WebSocket(`${proto}//${location.host}/api/v1/workspaces/${ws}/ws`))
    heard = Date.now()
    asked = 0
    mine.onmessage = (e) => {
      heard = Date.now()
      asked = 0
      let m
      try {
        m = JSON.parse(e.data)
      } catch {
        return
      }
      if (m.type === 'pong') return
      if (m.type === 'hello') wait = 1000
      onMessage(m)
    }
    mine.onclose = (e) => {
      if (stopped || socket !== mine) return
      if (e.code === 4401) {
        stopped = true
        return onMessage({ type: 'gone' })
      }
      drop()
      later()
    }
  }
  const ask = setInterval(() => {
    if (!socket || stopped) return
    if (asked >= 2) {
      drop()
      return later()
    }
    asked++
    if (socket.readyState === 1) socket.send('{"type":"ping"}')
  }, ASK)
  const off = () => {
    if (stopped) return
    drop()
    later()
  }
  const back = () => {
    if (socket || stopped) return
    clearTimeout(timer)
    wait = 1000
    open()
  }
  // A page looked at again after the computer slept: an old line is not waited for.
  const seen = () => {
    if (document.hidden || stopped) return
    if (Date.now() - heard > 90e3) drop()
    back()
  }
  addEventListener('offline', off)
  addEventListener('online', back)
  document.addEventListener('visibilitychange', seen)
  open()
  return () => {
    stopped = true
    clearTimeout(timer)
    clearInterval(ask)
    removeEventListener('offline', off)
    removeEventListener('online', back)
    document.removeEventListener('visibilitychange', seen)
    if (socket) {
      socket.onmessage = null
      socket.close()
    }
  }
}
