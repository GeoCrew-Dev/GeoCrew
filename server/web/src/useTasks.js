import { useEffect, useMemo, useRef, useState } from 'preact/hooks'
import { api } from './api.js'
import { withTasks } from './tasks.js'

// The team's tasks over the interface of protocol v1 14; [live] takes the realtime channel's messages.
export function useTasks(ws) {
  const base = `/api/v1/workspaces/${ws}/tasks`
  const [on, setOn] = useState(false)
  const [byId, setById] = useState({})
  const [mayGive, setMayGive] = useState(false)
  const seq = useRef(0)
  const reading = useRef(null)

  const tasks = useMemo(() => {
    const put = (task) => setById((all) => withTasks(all, { tasks: [task] }))
    const pages = async (whole) => {
      let all = whole ? {} : null
      if (whole) seq.current = 0
      for (;;) {
        const { data } = await api('GET', `${base}?after=${seq.current}&limit=500`)
        if (whole) all = withTasks(all, data)
        else setById((known) => withTasks(known, data))
        seq.current = data.seq
        if (!data.more) break
      }
      if (whole) setById(all)
    }
    // One reading at a time; one asked for meanwhile comes after it.
    const read = (whole) => (reading.current = Promise.resolve(reading.current).then(() => pages(whole)).catch(() => {}))
    const allowed = () => api('GET', `/api/v1/workspaces/${ws}/access`).then(({ data }) => setMayGive(data.leader || !!data.permissions?.assign_tasks)).catch(() => {})
    return {
      begin: () => Promise.all([read(true), allowed()]),
      live: (m) => {
        if (m.type === 'tasks_changed' || m.type === 'hello') read(false)
        else if (m.type === 'access_changed') {
          read(true)
          allowed()
        }
      },
      give: (task) => api('POST', base, task).then(({ data }) => put(data)),
      change: (id, changes) =>
        api('PATCH', `${base}/${id}`, changes).then(({ data }) => put(data), (e) => {
          // Someone else was faster: the task as it is now comes with the answer.
          if (e.code === 'stale' && e.data?.task) put(e.data.task)
          throw e
        }),
      report: (id, body) => api('PUT', `${base}/${id}/report`, { ...body, at: new Date().toISOString(), client_now: new Date().toISOString() }).then(({ data }) => put(data)),
    }
  }, [ws])

  useEffect(() => {
    api('GET', '/api/v1/info').then(({ data }) => {
      if (!data.capabilities?.includes('tasks')) return
      setOn(true)
      return tasks.begin()
    }).catch(() => {})
  }, [tasks])

  // Before the server is known to have tasks, what the channel says is not asked about.
  return { ...tasks, live: on ? tasks.live : () => {}, on, byId, mayGive }
}
