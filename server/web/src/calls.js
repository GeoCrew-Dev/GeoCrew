// Calls for help, roll calls and outings (protocol v1 11.6): messages of the lobby that carry a `call`. Pure.

// [known] by id with [messages] put in; one whose message was deleted goes.
export function withCalls(known, messages) {
  const out = { ...known }
  for (const m of messages) {
    if (m.call) out[m.id] = m
    else if (m.deleted) delete out[m.id]
  }
  return out
}

// Who else is calling for help now, the latest first.
export const helpFor = (calls, me) => Object.values(calls).filter((m) => m.call.kind === 'help' && !m.call.ended_at && m.author !== me).sort((a, b) => b.seq - a.seq)

const open = (m) => !m.call.ended_at

// Others' outings past the time they said, as the server told the team (11.6): each until it is over, the longest first.
export const lateFor = (calls, me) => Object.values(calls).filter((m) => m.call.kind === 'outing' && open(m) && m.call.late_at && m.author !== me).sort((a, b) => Date.parse(a.call.due) - Date.parse(b.call.due))

// Whether the time [m] was given is past: as the server told, or by this computer's clock.
export const isPast = (m, now = Date.now()) => open(m) && (!!m.call.late_at || (!!m.call.due && Date.parse(m.call.due) < now))

const answers = (m, me) => m.call.kind === 'rollcall' && open(m) && !!m.call.waiting?.includes(me)

// Calls in the order they matter to [me]: help, someone late back, a roll call to answer, the rest that are open, then
// those over; the newest first in each.
export function ordered(calls, me, now = Date.now()) {
  const rank = (m) => (!open(m) ? 4 : m.call.kind === 'help' ? 0 : m.call.kind === 'outing' && isPast(m, now) ? 1 : answers(m, me) ? 2 : 3)
  return Object.values(calls).sort((a, b) => rank(a) - rank(b) || b.seq - a.seq)
}

// What [me] has to do about calls, to be said on top of the page: 'here' for a roll call to answer, 'missing' for one of
// theirs whose time is up with people still to answer, 'back' for an outing of their own past its time.
export function dues(calls, me, now = Date.now()) {
  return ordered(calls, me, now).flatMap((m) => {
    if (answers(m, me)) return [{ m, what: 'here' }]
    if (m.author !== me || !isPast(m, now)) return []
    if (m.call.kind === 'outing') return [{ m, what: 'back' }]
    return m.call.kind === 'rollcall' && m.call.waiting?.length ? [{ m, what: 'missing' }] : []
  })
}

// What is wrong with [due] (milliseconds, NaN for none) as a time to answer or be back by: null for nothing.
export function wrongDue(due, now = Date.now()) {
  if (!Number.isFinite(due)) return 'dueNone'
  if (due <= now) return 'duePast'
  return due - now > 7 * 86400e3 ? 'dueFar' : null
}

export const answerOf = (m, me) => m.call.answers.find((a) => a.member === me)?.state ?? null

// How long ago [iso] was: { n, unit } in minutes, hours or days; under a minute is just now, and so is a clock ahead.
export function ago(iso, now = Date.now()) {
  const minutes = Math.max(0, Math.floor((now - Date.parse(iso)) / 60e3))
  if (minutes < 1) return { n: 0, unit: 'justNow' }
  if (minutes < 60) return { n: minutes, unit: 'minutesAgo' }
  if (minutes < 48 * 60) return { n: Math.floor(minutes / 60), unit: 'hoursAgo' }
  return { n: Math.floor(minutes / 1440), unit: 'daysAgo' }
}
