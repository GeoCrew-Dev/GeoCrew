import { api } from './api.js'

// A team's data as the console keeps it (protocol v1 8.2): layers and rows by id, each field's value only. Nothing
// goes into the browser's storage (12.3): it lives as long as the page.

const SYSTEM_TABLES = new Set(['layers', 'attachments'])

// Coordinate systems whose coordinates are longitude and latitude, which the web map draws as they are.
const LONLAT = new Set(['EPSG:4326', 'EPSG:4490', 'EPSG:4610', 'EPSG:4214', 'EPSG:4269', 'EPSG:4258', 'OGC:CRS84'])

export function drawable(layer) {
  return LONLAT.has(String(layer.crs || '').toUpperCase())
}

function value(f) {
  return f && typeof f === 'object' && 'value' in f ? f.value : undefined
}

// Brings [team] up to date: every change since its seq, page after page. Returns the ids of rows that came in.
export async function pull(ws, team) {
  const came = []
  for (;;) {
    const { data } = await api('GET', `/api/v1/workspaces/${ws}/changes?since=${team.seq}&limit=1000`)
    for (const l of data.layers || []) {
      team.layers[l.id] = {
        id: l.id,
        name: value(l.name) || '',
        crs: l.crs,
        geometry: l.geometry_type,
        fields: l.fields || [],
        style: value(l.style),
        order: value(l.order),
        deleted: value(l.deleted) === true,
      }
    }
    for (const r of data.rows || []) {
      if (SYSTEM_TABLES.has(r.layer)) continue
      const fields = {}
      for (const [k, f] of Object.entries(r.fields || {})) fields[k] = value(f)
      team.rows[r.id] = { id: r.id, layer: r.layer, owner: r.owner, fields, deleted: value(r.deleted) === true }
      came.push(r.id)
    }
    team.seq = data.seq
    if (!data.more) return came
  }
}

export async function members(ws) {
  const { data } = await api('GET', `/api/v1/workspaces/${ws}/members`)
  const names = {}
  for (const m of data || []) names[m.id] = m.nickname
  return names
}

// The workspace's realtime channel (protocol v1 10), signed in by the session cookie; it reconnects after a drop,
// waiting longer each time, and stops for good once the server says this device is out (4401).
export function follow(ws, onMessage) {
  let socket
  let wait = 1000
  let stopped = false
  let timer
  const open = () => {
    const proto = location.protocol === 'https:' ? 'wss:' : 'ws:'
    socket = new WebSocket(`${proto}//${location.host}/api/v1/workspaces/${ws}/ws`)
    socket.onmessage = (e) => {
      let m
      try {
        m = JSON.parse(e.data)
      } catch {
        return
      }
      if (m.type === 'hello') wait = 1000
      onMessage(m)
    }
    socket.onclose = (e) => {
      if (stopped) return
      if (e.code === 4401) return onMessage({ type: 'gone' })
      timer = setTimeout(open, wait + Math.random() * wait * 0.25)
      wait = Math.min(wait * 2, 60000)
    }
  }
  open()
  return () => {
    stopped = true
    clearTimeout(timer)
    socket && socket.close()
  }
}
