import { useEffect, useMemo, useRef, useState } from 'preact/hooks'
import { api } from './api.js'
import { mayKeep, putMessages, unreadOf, withMessage } from './chat.js'

const PAGE = 50

// The team's chat over the interface of protocol v1 11: what there is to show, and what can be done. [live] takes the
// realtime channel's messages. Nothing is kept past the page.
export function useChat(ws, me) {
  const base = `/api/v1/workspaces/${ws}`
  const [on, setOn] = useState(false)
  const [channels, setChannels] = useState([])
  const [read, setRead] = useState({}) // by channel: { list, more }
  const [access, setAccess] = useState(null)
  const open = useRef(null)
  const now = useRef({})
  now.current = { channels, read }

  const chat = useMemo(() => {
    const put = (channel, incoming, more) =>
      setRead((r) => {
        const was = r[channel]
        return { ...r, [channel]: { list: putMessages(was?.list ?? [], incoming), more: more ?? was?.more ?? false } }
      })
    const refresh = () => api('GET', `${base}/channels`).then(({ data }) => setChannels(data || []))
    const allowed = () => api('GET', `${base}/access`).then(({ data }) => setAccess(data))
    // The newest page of a channel, and with [again] what came since it was last read.
    const load = async (channel) => {
      const last = now.current.read[channel]?.list.at(-1)?.seq
      if (last === undefined) {
        const { data } = await api('GET', `${base}/channels/${channel}/messages?limit=${PAGE}`)
        return put(channel, data.messages, data.more)
      }
      for (let after = last; ; ) {
        const { data } = await api('GET', `${base}/channels/${channel}/messages?after=${after}&limit=200`)
        put(channel, data.messages)
        if (!data.more) return
        after = data.messages.at(-1).seq
      }
    }
    const path = (channel, id) => `${base}/channels/${channel}/messages/${id}`
    return {
      ws,
      me,
      begin: () => Promise.all([refresh(), allowed()]),
      load,
      earlier: async (channel) => {
        const first = now.current.read[channel].list[0].seq
        const { data } = await api('GET', `${base}/channels/${channel}/messages?before=${first}&limit=${PAGE}`)
        put(channel, data.messages, data.more)
      },
      // Everything in the channel on the screen counts as read.
      seen: (channel) => {
        const c = now.current.channels.find((x) => x.id === channel)
        if (!c || !c.unread) return
        setChannels((all) => all.map((x) => (x.id === channel ? { ...x, unread: 0, read_seq: x.last_seq } : x)))
        api('PUT', `${base}/channels/${channel}/read`, { seq: c.last_seq }).catch(() => {})
      },
      opened: (channel) => (open.current = channel),
      // [id] stays the same when a message is sent again after a failure, so it never comes twice.
      send: async (channel, message) => {
        const { data } = await api('POST', `${base}/channels/${channel}/messages`, message)
        put(channel, [data])
        setChannels((all) => withMessage(all, channel, data, me, true))
      },
      change: async (channel, id, text) => put(channel, [(await api('PATCH', path(channel, id), { text })).data].filter((m) => m?.id)),
      remove: (channel, id) => api('DELETE', path(channel, id)),
      react: (channel, id, emoji, add) => api(add ? 'PUT' : 'DELETE', `${path(channel, id)}/reactions/${encodeURIComponent(emoji)}`),
      direct: async (member) => {
        const { data } = await api('POST', `${base}/dms`, { member })
        await refresh()
        return data.id
      },
      roles: () => api('GET', `${base}/roles`).then(({ data }) => data),
      // Makes a channel, or changes [was]; how it is then.
      putChannel: async (was, what) => {
        const { data } = await (was ? api('PATCH', `${base}/channels/${was.id}`, what) : api('POST', `${base}/channels`, what))
        await refresh()
        return data
      },
      dropChannel: async (id) => {
        await api('DELETE', `${base}/channels/${id}`)
        await refresh()
      },
      live: (m) => {
        if (m.type === 'message') {
          const reading = open.current === m.channel && !document.hidden
          // A channel not read yet is read whole when it is opened.
          if (now.current.read[m.channel]) put(m.channel, [m.message])
          if (now.current.channels.some((c) => c.id === m.channel)) setChannels((all) => withMessage(all, m.channel, m.message, me, reading))
          else refresh().catch(() => {})
        } else if (m.type === 'message_changed') {
          if (now.current.read[m.channel]?.list.some((x) => x.id === m.message.id)) put(m.channel, [m.message])
          if (m.message.deleted) refresh().catch(() => {})
        } else if (m.type === 'channels_changed' || m.type === 'access_changed' || m.type === 'hello') {
          // What this member may see may have changed, or something was missed while offline.
          if (m.type === 'access_changed') {
            setRead({})
            now.current = { ...now.current, read: {} }
            allowed().catch(() => {})
          }
          refresh().catch(() => {})
          if (open.current) load(open.current).catch(() => {})
        }
      },
    }
  }, [ws, me])

  useEffect(() => {
    api('GET', '/api/v1/info').then(({ data }) => {
      if (!data.capabilities?.includes('chat')) return
      setOn(true)
      return chat.begin()
    }).catch(() => {})
  }, [chat])

  const mayDelete = !!access && (access.leader || !!access.permissions?.delete_messages)
  const mayManage = !!access && (access.leader || !!access.permissions?.manage_channels)
  return { ...chat, on, channels, read, unread: unreadOf(channels), mayDelete, mayManage, leader: !!access?.leader, keep: mayKeep(access) }
}
