import { useEffect, useState } from 'preact/hooks'
import { api, failure } from './api.js'

// Files of a workspace (protocol v1 9.2), read into the page's memory only: never into the browser's cache (12.3).

const held = new Map() // by workspace and hash: a promise of an object URL

export function fileUrl(ws, sha256, type) {
  const key = `${ws}/${sha256}/${type}`
  if (!held.has(key)) {
    const loading = fetch(`/api/v1/workspaces/${ws}/files/${sha256}`, { credentials: 'same-origin', cache: 'no-store' }).then(async (resp) => {
      if (!resp.ok) throw await failure(resp)
      return URL.createObjectURL(new Blob([await resp.arrayBuffer()], { type }))
    })
    held.set(key, loading)
    // One that failed (not uploaded yet, no network) is asked for again next time.
    loading.catch(() => held.delete(key))
  }
  return held.get(key)
}

// Lets go of every file, when someone signs out.
export function dropFiles() {
  for (const loading of held.values()) loading.then(URL.revokeObjectURL, () => {})
  held.clear()
}

// A file for showing: { url } once it is here, { error } when it cannot be had; nothing is read while [sha256] is null.
export function useFile(ws, sha256, type) {
  const [state, setState] = useState({})
  useEffect(() => {
    let gone = false
    setState({})
    if (sha256) fileUrl(ws, sha256, type).then((url) => gone || setState({ url }), (error) => gone || setState({ error }))
    return () => (gone = true)
  }, [ws, sha256, type])
  return state
}

const hex = (buffer) => [...new Uint8Array(buffer)].map((b) => b.toString(16).padStart(2, '0')).join('')

// Uploads [blob] in pieces, going on where an earlier try stopped, and returns its hash; [onSent] hears the share sent.
export async function upload(ws, blob, type, onSent = () => {}) {
  const sha256 = hex(await crypto.subtle.digest('SHA-256', await blob.arrayBuffer()))
  const { data } = await api('POST', `/api/v1/workspaces/${ws}/uploads`, { sha256, size: blob.size, type })
  if (data.exists) return sha256
  for (let at = data.offset; at < blob.size; ) {
    const resp = await fetch(`/api/v1/workspaces/${ws}/uploads/${data.upload}?offset=${at}`, { method: 'PUT', headers: { 'X-GeoCrew-Web': '1' }, credentials: 'same-origin', body: blob.slice(at, at + data.chunk_size) })
    if (!resp.ok) throw await failure(resp)
    at = resp.status === 201 ? blob.size : (await resp.json()).offset
    onSent(at / blob.size)
  }
  return sha256
}

// A picture's or a video's small likeness, 640 pixels at most, as a JPEG (9.3); null when the browser cannot read it.
export async function thumbOf(file) {
  try {
    const url = URL.createObjectURL(file)
    try {
      const source = file.type.startsWith('video/') ? await firstFrame(url) : await createImageBitmap(file)
      const [w, h] = [source.videoWidth ?? source.width, source.videoHeight ?? source.height]
      if (!w || !h) return null
      const k = Math.min(1, 640 / Math.max(w, h))
      const canvas = document.createElement('canvas')
      canvas.width = Math.max(1, Math.round(w * k))
      canvas.height = Math.max(1, Math.round(h * k))
      const pen = canvas.getContext('2d')
      // A JPEG has no see-through parts: white under them, not black.
      pen.fillStyle = '#fff'
      pen.fillRect(0, 0, canvas.width, canvas.height)
      pen.drawImage(source, 0, 0, canvas.width, canvas.height)
      return await new Promise((done) => canvas.toBlob(done, 'image/jpeg', 0.8))
    } finally {
      URL.revokeObjectURL(url)
    }
  } catch {
    return null
  }
}

function firstFrame(url) {
  return new Promise((done, fail) => {
    const video = document.createElement('video')
    const timer = setTimeout(() => fail(new Error('no frame')), 5000)
    video.muted = true
    video.preload = 'auto'
    video.onloadeddata = () => {
      clearTimeout(timer)
      done(video)
    }
    video.onerror = () => {
      clearTimeout(timer)
      fail(new Error('no video'))
    }
    video.src = url
  })
}
