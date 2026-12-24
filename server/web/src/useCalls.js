import { useEffect, useMemo, useState } from 'preact/hooks'
import { api } from './api.js'
import { withCalls } from './calls.js'

// The team's calls over the interface of protocol v1 11.6; [live] takes the realtime channel's messages.
export function useCalls(ws) {
  const base = `/api/v1/workspaces/${ws}/calls`
  const [on, setOn] = useState(false)
  const [byId, setById] = useState({})
  const calls = useMemo(() => {
    const read = () => api('GET', base).then(({ data }) => setById(withCalls({}, data.calls)))
    const put = ({ data }) => setById((known) => withCalls(known, [data]))
    const now = () => ({ at: new Date().toISOString(), client_now: new Date().toISOString() })
    return {
      read,
      live: (m) => {
        // Changes missed while offline do not come again.
        if (m.type === 'hello' || m.type === 'access_changed') read().catch(() => {})
        else if (m.message && (m.type === 'message' || m.type === 'message_changed' || m.type === 'call_due')) setById((known) => withCalls(known, [m.message]))
      },
      answer: (id, state) => api('PUT', `${base}/${id}/answer`, { state, ...now() }).then(put),
      end: (id) => api('POST', `${base}/${id}/end`, now()).then(put),
    }
  }, [ws])
  useEffect(() => {
    api('GET', '/api/v1/info').then(({ data }) => {
      if (!data.capabilities?.includes('calls')) return
      setOn(true)
      return calls.read()
    }).catch(() => {})
  }, [calls])
  return { ...calls, live: on ? calls.live : () => {}, byId }
}
