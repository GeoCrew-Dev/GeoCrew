// The team's chat as the console keeps it (protocol v1 11): channels, and the messages read of each. Pure.

// Messages can be changed for five minutes after they were sent (11.3).
export const EDITABLE_MS = 5 * 60e3
export const EMOJI = ['👍', '✅', '❓', '❤️']
export const MOST_TEXT = 2000
export const MOST_FILES = 9

// [list] with [incoming] put in by their seq; one already there is replaced by its newer self.
export function putMessages(list, incoming) {
  const byId = new Map(list.map((m) => [m.id, m]))
  for (const m of incoming) byId.set(m.id, m)
  return [...byId.values()].sort((a, b) => a.seq - b.seq)
}

// The channels with a new message in one: it is the last there, and unread unless [me] wrote it or it is being read.
export function withMessage(channels, channel, message, me, reading) {
  return channels.map((c) => {
    if (c.id !== channel || message.seq <= c.last_seq) return c
    const mine = message.author === me
    return { ...c, last_seq: message.seq, unread: mine || reading ? c.unread : c.unread + 1 }
  })
}

// The lobby first, then channels by name, then direct messages, those with the newest message first.
export function sortedChannels(channels, nameOf) {
  const rank = (c) => (c.id === 'lobby' ? 0 : c.kind === 'dm' ? 2 : 1)
  return [...channels].sort((a, b) => rank(a) - rank(b) || (rank(a) === 2 ? b.last_seq - a.last_seq : 0) || nameOf(a).localeCompare(nameOf(b)))
}

export const unreadOf = (channels) => channels.reduce((n, c) => n + (c.unread || 0), 0)
export const badge = (n) => (n > 99 ? '99+' : String(n))

// Which of the people [picked] in the composer the text still names, each once: only those count as mentioned.
export function mentionsIn(text, picked, names) {
  return [...new Set(picked)].filter((id) => names[id] && text.includes(`@${names[id]}`))
}

// [text] cut where it names someone it mentions: [{ text, member }].
export function pieces(text, mentions, names) {
  const wanted = (mentions ?? []).filter((id) => names[id]).map((id) => [`@${names[id]}`, id]).sort((a, b) => b[0].length - a[0].length)
  const out = []
  let plain = ''
  for (let i = 0; i < text.length; ) {
    const hit = wanted.find(([at]) => text.startsWith(at, i))
    if (!hit) {
      plain += text[i++]
      continue
    }
    if (plain) out.push({ text: plain })
    plain = ''
    out.push({ text: hit[0], member: hit[1] })
    i += hit[0].length
  }
  if (plain) out.push({ text: plain })
  return out
}

export const editable = (m, me, now = Date.now()) => m.author === me && !m.deleted && !!m.text && now - Date.parse(m.at) < EDITABLE_MS

const isVoice = (f) => f.type === 'audio/mp4' && f.duration_ms !== undefined && f.duration_ms !== null
export function kindOf(f) {
  if (isVoice(f)) return 'voice'
  // What a browser shows by itself; an SVG could hold more than a picture, so it is a file.
  if (/^image\/(jpeg|png|webp|gif|bmp|avif)$/.test(f.type)) return 'image'
  if (/^video\//.test(f.type)) return 'video'
  return 'file'
}

// How long something plays: 0:07, 12:05.
export function playTime(ms) {
  const s = Math.round(ms / 1000)
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`
}

export function sizeText(bytes) {
  if (bytes < 1024) return `${bytes} B`
  const units = ['KB', 'MB', 'GB']
  let n = bytes / 1024
  let i = 0
  while (n >= 1023.95 && i < 2) {
    n /= 1024
    i++
  }
  return `${n < 10 ? n.toFixed(1) : Math.round(n)} ${units[i]}`
}

// Whether a message begins a new stretch after [before]: another day, or ten minutes later, gets the time written; another
// author gets the name.
export function breaks(before, message) {
  if (!before) return { time: true, name: true }
  const [a, b] = [new Date(before.at), new Date(message.at)]
  const time = a.toDateString() !== b.toDateString() || b - a > 10 * 60e3
  return { time, name: time || before.author !== message.author }
}

// Whether this team's files may leave the page (4.9): everything a member sees may stay with them.
export function mayKeep(access) {
  if (!access) return false
  return access.leader || (access.permissions?.keep_rows === 'all' && Object.values(access.layers ?? {}).every((l) => l.keep_rows === 'all'))
}
