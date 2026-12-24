import { useEffect, useMemo, useRef, useState } from 'preact/hooks'
import { api } from './api.js'
import { noReviews, withReviews } from './reviews.js'

// The team's reviews over the interface of protocol v1 15; [live] takes the realtime channel's messages.
export function useReviews(ws) {
  const base = `/api/v1/workspaces/${ws}/reviews`
  const [on, setOn] = useState(false)
  const [reviews, setReviews] = useState(noReviews)
  const after = useRef(0)
  const calls = useMemo(() => {
    // One reading at a time, or an older answer would be read as the newer one.
    let reading = Promise.resolve()
    const read = (anew) => (reading = reading.catch(() => {}).then(async () => {
      if (anew) after.current = 0
      for (let first = anew; ; first = false) {
        const { data } = await api('GET', `${base}?after=${after.current}&limit=1000`)
        after.current = data.seq
        const wipe = first
        setReviews((known) => withReviews(wipe ? noReviews : known, data))
        if (!data.more) return
      }
    }))
    return {
      read,
      live: (m) => {
        // This member may see other rows now: from the start (15.4).
        if (m.type === 'access_changed') read(true).catch(() => {})
        else if (m.type === 'hello' || m.type === 'reviews_changed') read(false).catch(() => {})
      },
      // Marks a row; [base_seq] is how far the changes were read when it was shown. One not taken is an error with the
      // server's code: changed, not_reviewed or unknown_row (15.3).
      mark: async ({ layer, id }, state, note, base_seq) => {
        const { data } = await api('POST', base, { state, ...(note && { note }), base_seq, rows: [{ layer, row: id }] })
        // [after] stays: others' reviews may lie in between.
        setReviews((known) => withReviews(known, { reviews: data.reviews }))
        const [no] = data.refused
        if (no) throw Object.assign(new Error(no.error), { status: 409, code: no.error })
      },
      setLayer: (layer, wanted) => api('PUT', `${base}/layers/${layer}`, { on: wanted }).then(({ data }) => setReviews((known) => ({ ...known, layers: data.layers }))),
    }
  }, [ws])
  useEffect(() => {
    api('GET', '/api/v1/info').then(({ data }) => {
      if (!data.capabilities?.includes('review')) return
      setOn(true)
      return calls.read(true)
    }).catch(() => {})
  }, [calls])
  return { ...calls, live: on ? calls.live : () => {}, on, reviews }
}
