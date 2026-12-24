import { useEffect, useMemo, useState } from 'preact/hooks'
import { api } from './api.js'
import { joined, withCalls } from './calls.js'

// The team's calls over the interface of protocol v1 11.6; [live] takes the realtime channel's messages.
export function useCalls(ws) {
  const base = `/api/v1/workspaces/${ws}/calls`
  const [on, setOn] = useState(false)
  const [byId, setById] = useState({})
  const [mayRoll, setMayRoll] = useState(false)
  const calls = useMemo(() => {
    // With [anew], what was known is forgotten: this member may see less of it now.
    const read = (anew) => api('GET', base).then(({ data }) => setById((known) => Object.fromEntries(data.calls.map((m) => [m.id, anew ? m : joined(known[m.id], m)]))))
    const put = ({ data }) => setById((known) => withCalls(known, [data]))
    const allowed = () => api('GET', `/api/v1/workspaces/${ws}/access`).then(({ data }) => setMayRoll(data.leader || !!data.permissions?.start_rollcall))
    const now = () => ({ at: new Date().toISOString(), client_now: new Date().toISOString() })
    return {
      begin: () => Promise.all([read(), allowed()]),
      live: (m) => {
        if (m.type === 'access_changed') allowed().catch(() => {})
        // Changes missed while offline do not come again.
        if (m.type === 'hello' || m.type === 'access_changed') read(m.type === 'access_changed').catch(() => {})
        else if (m.message && (m.type === 'message' || m.type === 'message_changed' || m.type === 'call_due')) setById((known) => withCalls(known, [m.message]))
      },
      // [call]: { id, kind, text, due }; the same id again is the same call.
      start: (call) => api('POST', base, { ...call, ...now() }).then(put),
      answer: (id, state) => api('PUT', `${base}/${id}/answer`, { state, ...now() }).then(put),
      end: (id) => api('POST', `${base}/${id}/end`, now()).then(put),
    }
  }, [ws])
  useEffect(() => {
    api('GET', '/api/v1/info').then(({ data }) => {
      if (!data.capabilities?.includes('calls')) return
      setOn(true)
      return calls.begin()
    }).catch(() => {})
  }, [calls])
  return { ...calls, live: on ? calls.live : () => {}, on, byId, mayRoll }
}
