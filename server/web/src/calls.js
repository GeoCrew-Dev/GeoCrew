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

export const answerOf = (m, me) => m.call.answers.find((a) => a.member === me)?.state ?? null

// How long ago [iso] was: { n, unit } in minutes, hours or days; under a minute is just now, and so is a clock ahead.
export function ago(iso, now = Date.now()) {
  const minutes = Math.max(0, Math.floor((now - Date.parse(iso)) / 60e3))
  if (minutes < 1) return { n: 0, unit: 'justNow' }
  if (minutes < 60) return { n: minutes, unit: 'minutesAgo' }
  if (minutes < 48 * 60) return { n: Math.floor(minutes / 60), unit: 'hoursAgo' }
  return { n: Math.floor(minutes / 1440), unit: 'daysAgo' }
}
