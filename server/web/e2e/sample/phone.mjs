// What a phone does with a server (protocol v1), as little as the sample team needs: sign in, push rows, upload files.
// Only Node's own modules, so it also runs on its own (see sample/README.md).
import { createHash, randomUUID } from 'node:crypto'

export class Failed extends Error {
  constructor(status, body, what) {
    super(`${what}: ${status} ${JSON.stringify(body)}`)
    this.status = status
    this.body = body
  }
}

async function request(url, method, path, { token, body, bytes } = {}) {
  const headers = {}
  if (token) headers.Authorization = `Bearer ${token}`
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const resp = await fetch(url + path, { method, headers, body: bytes ?? (body === undefined ? undefined : JSON.stringify(body)) })
  const text = await resp.text()
  let data = null
  try {
    data = text ? JSON.parse(text) : null
  } catch {
    data = text
  }
  if (!resp.ok) throw new Failed(resp.status, data, `${method} ${path}`)
  return data
}

export class Phone {
  constructor(url, joined, nickname) {
    this.url = url
    this.ws = joined.workspace.id
    this.id = joined.member.id
    this.token = joined.token
    this.nickname = nickname
  }

  static async create(url, { name, nickname, type = 'shared' }) {
    return new Phone(url, await request(url, 'POST', '/api/v1/workspaces', { body: { name, nickname, device: 'Galaxy S24', type } }), nickname)
  }

  static async join(url, invite, nickname) {
    return new Phone(url, await request(url, 'POST', '/api/v1/join', { body: { invite_code: invite, nickname, device: 'Mate 60' } }), nickname)
  }

  // A call to this workspace: call('GET', '/members').
  call(method, path, body) {
    return request(this.url, method, `/api/v1/workspaces/${this.ws}${path}`, { token: this.token, body })
  }

  // Pushes changes, 500 at a time (3.3), and fails when the server turns one down. Each: { layer, row, base_seq?, set: {field: value}, at?, delete? }.
  async push(changes) {
    const out = []
    for (let i = 0; i < changes.length; i += 500) {
      const now = new Date()
      const body = {
        client_now: now.toISOString(),
        changes: changes.slice(i, i + 500).map((c) => {
          const at = (c.at && c.at < now ? c.at : now).toISOString()
          const change = { id: randomUUID(), layer: c.layer, row: c.row, base_seq: c.base_seq ?? 0, set: {} }
          for (const [k, v] of Object.entries(c.set || {})) change.set[k] = { value: v, edited_at: at }
          if (c.delete !== undefined) change.delete = { value: c.delete, edited_at: at }
          return change
        }),
      }
      const { results } = await this.call('POST', '/rows', body)
      const bad = results.find((r) => r.status === 'rejected')
      if (bad) throw new Error(`a change was turned down: ${JSON.stringify(bad)}`)
      out.push(...results)
    }
    return out
  }

  // Uploads a file (9.2) and returns its hash.
  async upload(bytes, type) {
    const sha256 = createHash('sha256').update(bytes).digest('hex')
    const start = await this.call('POST', '/uploads', { sha256, size: bytes.length, type })
    if (start.exists) return sha256
    for (let at = start.offset; at < bytes.length; at += start.chunk_size) {
      await request(this.url, 'PUT', `/api/v1/workspaces/${this.ws}/uploads/${start.upload}?offset=${at}`, { token: this.token, bytes: bytes.subarray(at, at + start.chunk_size) })
    }
    return sha256
  }

  // Lets a computer in by the code its sign-in page shows (12.1).
  approve(code) {
    return this.call('POST', '/web-logins', { code })
  }

  // Goes online, optionally sharing where it is (10.3); close() goes offline.
  online(position) {
    const url = this.url.replace(/^http/, 'ws') + `/api/v1/workspaces/${this.ws}/ws?access_token=${this.token}`
    const socket = new WebSocket(url)
    const send = (p) => socket.send(JSON.stringify({ type: 'position', accuracy: 5, at: new Date().toISOString(), client_now: new Date().toISOString(), ...p }))
    return new Promise((ready, fail) => {
      socket.onerror = () => fail(new Error('the realtime channel did not open'))
      socket.onmessage = (e) => {
        if (JSON.parse(e.data).type !== 'hello') return
        if (position) send(position)
        ready({ moveTo: send, stopSharing: () => socket.send('{"type":"position_stop"}'), close: () => socket.close() })
      }
    })
  }
}
