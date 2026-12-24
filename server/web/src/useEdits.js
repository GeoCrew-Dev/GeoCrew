import { useEffect, useMemo, useState } from 'preact/hooks'
import { api } from './api.js'

// What this member may do (protocol v1 5.8), and changing rows (8.1); [live] takes the realtime channel's messages.
export function useEdits(ws) {
  const base = `/api/v1/workspaces/${ws}`
  const [access, setAccess] = useState(null)
  const edits = useMemo(() => {
    const allowed = () => api('GET', `${base}/access`).then(({ data }) => setAccess(data)).catch(() => {})
    return {
      allowed,
      live: (m) => (m.type === 'access_changed' || m.type === 'hello') && allowed(),
      // Sends one change: { id, layer, row, base_seq, set: { field: value }, remove: true or false to delete or bring back }. The
      // same id again is the same change. What became of it (8.1); one turned down is an error with the server's code.
      push: async ({ id, layer, row, base_seq, set = {}, remove }) => {
        const at = new Date().toISOString()
        const change = { id, layer, row, base_seq, set: Object.fromEntries(Object.entries(set).map(([k, value]) => [k, { value, edited_at: at }])) }
        if (remove !== undefined) change.delete = { value: remove, edited_at: at }
        const { data } = await api('POST', `${base}/rows`, { client_now: at, changes: [change] })
        const [result] = data.results
        if (result.status !== 'rejected') return result
        const e = new Error(result.message)
        e.code = result.error
        // As an answer of the server, not a line that failed.
        e.status = result.error === 'forbidden' ? 403 : 400
        throw e
      },
      settle: (id, choose) => api('POST', `${base}/conflicts/${id}/resolve`, { choose }),
    }
  }, [ws])
  useEffect(() => void edits.allowed(), [edits])
  return { ...edits, access }
}
