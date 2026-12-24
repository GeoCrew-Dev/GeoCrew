import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'preact/hooks'
import { ChannelForm } from './Channel.jsx'
import { badge, breaks, editable, EMOJI, kindOf, mentionsIn, MOST_FILES, MOST_TEXT, pieces, sizeText, sortedChannels } from './chat.js'
import { thumbOf, upload, useFile } from './files.js'
import { LANG, t } from './i18n.js'
import { useModal } from './modal.js'

// The team's chat beside the map (protocol v1 11). [keep]: whether files may leave the page (4.9). [placing] is on while
// the next click on the map gives a place to send; [attached] is a place or a row waiting to go with the next message.
export function Chat({ chat, names, keep, attached, onAttached, placing, onPlacing, onRef, refName, channel, onChannel, onClose }) {
  const nameOf = (c) => (c.kind === 'dm' ? (names[c.member] ?? t('leftTeam')) : c.id === 'lobby' && c.name === '大厅' ? t('lobby') : c.name)
  const list = sortedChannels(chat.channels, nameOf)
  const here = list.find((c) => c.id === channel)
  const [asking, setAsking] = useState(false)
  // The channel being changed, by id, or 'new'.
  const [setting, setSetting] = useState(null)
  const [error, setError] = useState('')
  const drafts = useRef({})

  if (!here)
    return (
      <section class="chat" aria-label={t('chat')}>
        <div class="card-head">
          <strong>{t('chat')}</strong>
          <button class="link" onClick={onClose}>{t('close')}</button>
        </div>
        <div class="talk">
          {setting === 'new' ? (
            <ChannelForm chat={chat} onDone={(id) => { setSetting(null); onChannel(id) }} onClose={() => setSetting(null)} />
          ) : asking ? (
            <>
              <p class="muted small">{t('notPrivate')}</p>
              <ul class="channels">
                {Object.entries(names).filter(([id]) => id !== chat.me).map(([id, name]) => (
                  <li key={id}>
                    <button onClick={() => chat.direct(id).then((c) => { setAsking(false); setError(''); onChannel(c) }, (e) => setError(whyNot(e)))}>{name}</button>
                  </li>
                ))}
              </ul>
              {Object.keys(names).length < 2 && <p class="muted">{t('noTeammates')}</p>}
              <button class="link" onClick={() => setAsking(false)}>{t('back')}</button>
            </>
          ) : (
            <>
              <ul class="channels">
                {list.map((c) => (
                  <li key={c.id}>
                    <button onClick={() => onChannel(c.id)}>
                      <span class="cut">{c.kind === 'dm' ? '' : '# '}{nameOf(c)}</span>
                      {c.unread > 0 && <span class="badge" aria-label={t('unread', { n: c.unread })}>{badge(c.unread)}</span>}
                    </button>
                  </li>
                ))}
              </ul>
              <button class="link" onClick={() => setAsking(true)}>{t('messageSomeone')}</button>
              {chat.mayManage && <button class="link" onClick={() => setSetting('new')}>{t('newChannel')}</button>}
            </>
          )}
          {error && <p class="warn small" role="alert">{error}</p>}
        </div>
      </section>
    )
  return (
    <section class="chat" aria-label={`${t('chat')}: ${nameOf(here)}`}>
      <div class="card-head">
        <button class="link" onClick={() => onChannel(null)}>{t('back')}</button>
        <strong class="cut">{nameOf(here)}</strong>
        {chat.mayManage && here.kind !== 'dm' && setting !== here.id && <button class="link" onClick={() => setSetting(here.id)}>{t('channelSettings')}</button>}
        <button class="link" onClick={onClose}>{t('close')}</button>
      </div>
      {here.kind === 'dm' && <p class="muted small">{t('notPrivate')}</p>}
      {setting === here.id && (
        <div class="talk">
          <ChannelForm key={here.id} chat={chat} channel={here} onDone={() => setSetting(null)} onGone={() => { setSetting(null); onChannel(null) }} onClose={() => setSetting(null)} />
        </div>
      )}
      {setting !== here.id && <Talk key={here.id} {...{ chat, names, keep, attached, onAttached, placing, onPlacing, onRef, refName, drafts }} here={here} />}
    </section>
  )
}

const CALLS = { help: 'callHelp', rollcall: 'callRollcall', outing: 'callOuting' }

export function whyNot(e) {
  if (e.code === 'too_late') return t('tooLate')
  if (e.code === 'archived') return t('archived')
  if (e.status === 403) return t('notAllowed')
  if (e.status === 413) return t('tooBig')
  if (e.status === undefined) return t('notSentOffline')
  return e.message
}

export const newId = () => {
  const b = crypto.getRandomValues(new Uint8Array(16))
  b[6] = (b[6] & 15) | 64
  b[8] = (b[8] & 63) | 128
  const h = [...b].map((x) => x.toString(16).padStart(2, '0')).join('')
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`
}

function Talk({ chat, names, keep, here, attached, onAttached, placing, onPlacing, onRef, refName, drafts }) {
  const page = chat.read[here.id]
  const messages = page?.list ?? []
  const byId = useMemo(() => new Map(messages.map((m) => [m.id, m])), [messages])
  const box = useRef(null)
  const down = useRef(true)
  const before = useRef(0)
  const [error, setError] = useState('')
  const [large, setLarge] = useState(null)
  const [menu, setMenu] = useState(null)
  const [reply, setReply] = useState(null)
  const [editing, setEditing] = useState(null)
  const last = messages.at(-1)?.seq

  const read = () => {
    if (down.current && !document.hidden && page) chat.seen(here.id)
  }
  useEffect(() => {
    chat.opened(here.id)
    chat.load(here.id).catch((e) => setError(whyNot(e)))
    return () => chat.opened(null)
  }, [here.id])
  useEffect(() => {
    document.addEventListener('visibilitychange', read)
    return () => document.removeEventListener('visibilitychange', read)
  })
  // The newest message stays in sight while the reader is at the bottom; older ones come in above without a jump.
  useLayoutEffect(() => {
    const el = box.current
    if (before.current) el.scrollTop += el.scrollHeight - before.current
    else if (down.current) el.scrollTop = el.scrollHeight
    before.current = 0
  }, [messages])
  // Less room, as when an answer is being written: the same.
  useEffect(() => {
    const el = box.current
    const watch = new ResizeObserver(() => down.current && (el.scrollTop = el.scrollHeight))
    watch.observe(el)
    return () => watch.disconnect()
  }, [])
  useEffect(read, [last, here.unread, page === undefined])

  const act = (promise) => promise.then(() => setError(''), (e) => setError(whyNot(e)))
  const goTo = (id) => box.current.querySelector(`[data-id="${id}"]`)?.scrollIntoView({ block: 'center' })
  return (
    <>
      <div class="talk" ref={box} tabIndex={0} role="log" onLoadCapture={(e) => {
        // A picture that comes in makes the messages longer: the newest stays in sight. It may come in just as another chat is opened.
        const el = e.currentTarget
        if (down.current && el) el.scrollTop = el.scrollHeight
      }} onScroll={(e) => {
        const el = e.currentTarget
        down.current = el.scrollHeight - el.scrollTop - el.clientHeight < 30
        read()
      }}>
        {page?.more && (
          <button class="link" onClick={() => {
            before.current = box.current.scrollHeight
            act(chat.earlier(here.id))
          }}>{t('earlier')}</button>
        )}
        {page && messages.length === 0 && <p class="muted">{t('noMessages')}</p>}
        {!page && !error && <p class="muted">{t('loading')}</p>}
        {messages.map((m, i) => {
          const b = breaks(messages[i - 1], m)
          const mine = m.author === chat.me
          const answered = m.reply_to && byId.get(m.reply_to)
          return (
            <div key={m.id} data-id={m.id} class={`message${mine ? ' mine' : ''}`} onMouseLeave={() => menu === m.id && setMenu(null)}>
              {b.time && <time dateTime={m.at}>{when(m.at)}</time>}
              {b.name && !mine && <span class="author">{names[m.author] ?? t('leftTeam')}</span>}
              {m.deleted ? <span class="muted small gone">{t('deletedMessage')}</span> : (
                <div class="line">
                  <div class={`bubble${m.mentions?.includes(chat.me) ? ' me' : ''}`}>
                    {m.mentions?.includes(chat.me) && <span class="small accent">{t('mentionsYou')}</span>}
                    {CALLS[m.call?.kind] && <b class={m.call.kind === 'help' && !m.call.ended_at ? 'warn' : 'accent'}>{t(CALLS[m.call.kind])}{m.call.ended_at ? ` · ${t('callEnded')}` : ''}</b>}
                    {m.reply_to && (
                      <button class="quote" onClick={() => goTo(m.reply_to)}>
                        {answered ? `${names[answered.author] ?? t('leftTeam')}: ${summary(answered)}` : t('earlierMessage')}
                      </button>
                    )}
                    {m.text && <span class="text">{pieces(m.text, m.mentions, names).map((p) => (p.member ? <b class="accent">{p.text}</b> : p.text))}</span>}
                    {m.files?.map((f) => <File key={f.sha256} ws={chat.ws} file={f} keep={keep} onLarge={setLarge} />)}
                    {m.ref && (m.ref.hidden ? <span class="muted small">{t('hiddenRef')}</span> : (
                      <button class="where" onClick={() => onRef(m.ref)}><Pin />{refName(m.ref)}</button>
                    ))}
                    {m.edited_at && <span class="muted small">{t('edited')}</span>}
                  </div>
                  <button class="link dots" title={t('moreActions')} aria-label={t('moreActions')} aria-expanded={menu === m.id} onClick={() => setMenu(menu === m.id ? null : m.id)}>⋯</button>
                </div>
              )}
              {menu === m.id && <Actions m={m} chat={chat} here={here} act={act} onDone={() => setMenu(null)}
                onReply={() => { setReply(m); setEditing(null) }} onEdit={() => { setEditing(m); setReply(null) }} />}
              {m.reactions && Object.keys(m.reactions).length > 0 && (
                <div class="reactions">
                  {EMOJI.filter((e) => m.reactions[e]?.length).map((e) => (
                    <button key={e} class={`chip${m.reactions[e].includes(chat.me) ? ' on' : ''}`} title={m.reactions[e].map((id) => names[id] ?? t('leftTeam')).join(', ')}
                      aria-pressed={m.reactions[e].includes(chat.me)} onClick={() => act(chat.react(here.id, m.id, e, !m.reactions[e].includes(chat.me)))}>{e} {m.reactions[e].length}</button>
                  ))}
                </div>
              )}
            </div>
          )
        })}
      </div>
      {error && <p class="warn small" role="alert">{error}</p>}
      {here.can_send ? (
        <Composer {...{ chat, here, names, reply, editing, attached, onAttached, placing, onPlacing, refName, drafts }} onReply={setReply} onEditing={setEditing}
          onSent={() => { down.current = true; setError('') }} />
      ) : <p class="muted small">{here.kind === 'dm' ? t('cannotSend') : t('cannotSendHere')}</p>}
      {large && <Large ws={chat.ws} file={large} onClose={() => setLarge(null)} />}
    </>
  )
}

function Actions({ m, chat, here, act, onDone, onReply, onEdit }) {
  const [sure, setSure] = useState(false)
  const mine = m.author === chat.me
  const can = mine || (here.kind !== 'dm' && chat.mayDelete)
  if (sure)
    return (
      <div class="actions">
        <span class="small">{t('deleteMessage')}</span>
        <button class="link" onClick={() => { act(chat.remove(here.id, m.id)); onDone() }}>{t('delete')}</button>
        <button class="link" onClick={onDone}>{t('cancel')}</button>
      </div>
    )
  return (
    <div class="actions">
      {EMOJI.map((e) => <button key={e} class="link" onClick={() => { act(chat.react(here.id, m.id, e, true)); onDone() }}>{e}</button>)}
      {here.can_send && <button class="link" onClick={() => { onReply(); onDone() }}>{t('reply')}</button>}
      {here.can_send && editable(m, chat.me) && <button class="link" onClick={() => { onEdit(); onDone() }}>{t('edit')}</button>}
      {can && <button class="link" onClick={() => setSure(true)}>{t('delete')}</button>}
    </div>
  )
}

const Pin = () => (
  <svg viewBox="0 0 12 12" width="14" height="14" aria-hidden="true"><path d="M6 1a3.6 3.6 0 0 0-3.6 3.6C2.4 7.4 6 11 6 11s3.6-3.6 3.6-6.4A3.6 3.6 0 0 0 6 1z" fill="currentColor" /></svg>
)

export const when = (at) => {
  const d = new Date(at)
  const today = d.toDateString() === new Date().toDateString()
  return d.toLocaleString(LANG === 'en' ? 'en' : 'zh-CN', { hour: '2-digit', minute: '2-digit', ...(today ? {} : { month: 'short', day: 'numeric' }) })
}

// One line for a message: what it says, or what it carries.
function summary(m) {
  if (m.deleted) return t('deletedMessage')
  if (m.text) return m.text
  const f = m.files?.[0]
  if (f) return kindOf(f) === 'voice' ? t('voice', { n: seconds(f) }) : (f.name || t('file'))
  return t(m.ref?.kind === 'place' ? 'place' : 'feature')
}

const seconds = (f) => Math.max(1, Math.round(f.duration_ms / 1000))

// With [listen], any sound is for playing here, not only a voice message.
export function File({ ws, file, keep, listen, onLarge }) {
  const kind = kindOf(file)
  if (kind === 'image') return <Picture ws={ws} file={file} onLarge={onLarge} />
  if (kind === 'voice' || kind === 'video' || (listen && /^audio\//.test(file.type))) return <Playable ws={ws} file={file} kind={kind === 'file' ? 'voice' : kind} />
  return <Kept ws={ws} file={file} keep={keep} />
}

function Picture({ ws, file, onLarge }) {
  const { url, error } = useFile(ws, file.thumb || file.sha256, file.thumb ? 'image/jpeg' : file.type)
  return (
    <button class="photo" onClick={() => onLarge(file)} aria-label={file.name || t('photo')}>
      {url ? <img src={url} alt={file.name || t('photo')} /> : <span class="muted small">{error ? t('fileNotHere') : t('loading')}</span>}
    </button>
  )
}

// A picture over the whole page, or a film or a recording to play.
export function Large({ ws, file, onClose }) {
  const box = useModal()
  const { url, error } = useFile(ws, file.sha256, file.type)
  return (
    <div class="large" ref={box} role="dialog" aria-modal="true" aria-label={file.name || t('photo')} onClick={onClose} onKeyDown={(e) => e.key === 'Escape' && onClose()}>
      {!url ? <span role="status">{error ? t('fileNotHere') : t('loading')}</span>
        : /^image\//.test(file.type) ? <img src={url} alt={file.name || t('photo')} />
        : <Player url={url} kind={/^video\//.test(file.type) ? 'video' : 'voice'} name={file.name} onClick={(e) => e.stopPropagation()} />}
      <button>{t('close')}</button>
    </div>
  )
}

// Plays what is read already; what this browser has no way to play (a phone's film can be of a newer kind) it says.
function Player({ url, kind, name, onClick }) {
  const [bad, setBad] = useState(false)
  if (bad) return <span role="alert" onClick={onClick}>{t('cannotPlay')}</span>
  const props = { src: url, controls: true, autoPlay: true, 'aria-label': name || t(kind === 'video' ? 'video' : 'recording'), onError: () => setBad(true), onClick }
  return kind === 'video' ? <video {...props} /> : <audio {...props} />
}

// Sound and film are read when asked for, not before: a video can be large.
function Playable({ ws, file, kind }) {
  const [on, setOn] = useState(false)
  const { url, error } = useFile(ws, on ? file.sha256 : null, file.type)
  const thumb = useFile(ws, kind === 'video' ? file.thumb : null, 'image/jpeg')
  if (url) return <Player url={url} kind={kind} name={file.name} />
  const label = kind === 'voice' && file.duration_ms ? t('voice', { n: seconds(file) }) : `${file.name || t('video')} · ${sizeText(file.size)}`
  return (
    <button class={kind === 'video' ? 'photo' : 'where'} onClick={() => setOn(true)}>
      {thumb.url && <img src={thumb.url} alt="" />}
      <span>▶ {error ? t('fileNotHere') : on ? t('loading') : label}</span>
    </button>
  )
}

function Kept({ ws, file, keep }) {
  const [on, setOn] = useState(false)
  const { url, error } = useFile(ws, on ? file.sha256 : null, 'application/octet-stream')
  useEffect(() => {
    if (!url) return
    const a = document.createElement('a')
    a.href = url
    a.download = file.name || 'file'
    a.click()
    setOn(false)
  }, [url])
  return (
    <span class="kept">
      <span>{file.name || t('file')}</span>
      <span class="muted small">{sizeText(file.size)}{error ? ` · ${t('fileNotHere')}` : ''}</span>
      {keep ? <button class="link" disabled={on && !error} onClick={() => setOn(true)}>{t('save')}</button> : <span class="muted small">{t('staysHere')}</span>}
    </span>
  )
}

function Composer({ chat, here, names, reply, onReply, editing, onEditing, attached, onAttached, placing, onPlacing, refName, drafts, onSent }) {
  const draft = drafts.current[here.id] ?? { text: '', files: [], picked: [] }
  const [text, setText] = useState(draft.text)
  const [files, setFiles] = useState(draft.files)
  const [picked, setPicked] = useState(draft.picked)
  const [busy, setBusy] = useState('')
  const [error, setError] = useState('')
  const [people, setPeople] = useState(false)
  const [voice, record] = useRecorder(setError)
  const field = useRef(null)
  const input = useRef(null)
  // The message that may not have gone out: sent again under the same id, it cannot come twice.
  const waiting = useRef(null)
  useEffect(() => {
    if (!editing) drafts.current[here.id] = { text, files, picked }
  }, [text, files, picked, editing])
  // Before anything can be typed: what is typed at once must not be put back.
  useLayoutEffect(() => {
    if (editing) setText(editing.text)
    if (editing || reply) field.current.focus()
  }, [editing, reply])
  useEffect(() => {
    if (attached) field.current.focus()
  }, [attached])

  const clear = () => {
    waiting.current = null
    setText('')
    setFiles([])
    setPicked([])
    onReply(null)
    onAttached(null)
  }
  // One that seemed lost had arrived after all.
  const list = chat.read[here.id]?.list
  useEffect(() => {
    if (busy || !waiting.current || !list?.some((m) => m.id === waiting.current.id)) return
    clear()
    setError('')
  }, [list, busy])

  const stopEditing = () => {
    onEditing(null)
    // What was being written before is still there.
    setText(drafts.current[here.id]?.text ?? '')
  }
  const put = async (body, chosen) => {
    const key = JSON.stringify([body, chosen.map((f) => [f.name, f.size, f.lastModified])])
    if (waiting.current?.key !== key) waiting.current = { id: newId(), key }
    const { id } = waiting.current
    const sent = []
    for (const f of chosen) {
      const onPart = (p) => setBusy(t('uploading', { name: f.name, n: Math.round(p * 100) }))
      onPart(0)
      const thumb = /^(image|video)\//.test(f.type) ? await thumbOf(f) : null
      sent.push({
        sha256: await upload(chat.ws, f, f.type || 'application/octet-stream', onPart),
        type: f.type || 'application/octet-stream',
        size: f.size,
        name: f.name,
        ...(thumb && { thumb: await upload(chat.ws, thumb, 'image/jpeg') }),
        ...(f.duration && { duration_ms: f.duration }),
      })
    }
    await chat.send(here.id, { id, ...body, ...(sent.length && { files: sent }) })
  }
  const send = async (chosen = files) => {
    const words = text.trim()
    if (busy || (!words && !chosen.length && !attached)) return
    if (words.length > MOST_TEXT) return setError(t('tooLong', { n: MOST_TEXT }))
    setError('')
    setBusy(t('sending'))
    try {
      if (editing) {
        await chat.change(here.id, editing.id, words)
        stopEditing()
      } else {
        const mentions = mentionsIn(words, picked, names)
        await put({ ...(words && { text: words }), ...(mentions.length && { mentions }), ...(attached && { ref: attached }), ...(reply && { reply_to: reply.id }) }, chosen)
        clear()
      }
      onSent()
    } catch (e) {
      setError(whyNot(e))
    } finally {
      setBusy('')
      field.current?.focus()
    }
  }
  const add = (chosen) => {
    const all = [...files, ...chosen]
    if (!crypto.subtle) return setError(t('filesNeedHttps'))
    setError(all.length > MOST_FILES ? t('mostFiles', { n: MOST_FILES }) : '')
    setFiles(all.slice(0, MOST_FILES))
  }
  const insert = (what) => {
    const el = field.current
    const [a, b] = [el.selectionStart, el.selectionEnd]
    setText(text.slice(0, a) + what + text.slice(b))
    requestAnimationFrame(() => {
      el.focus()
      el.setSelectionRange(a + what.length, a + what.length)
    })
  }
  return (
    <form class="composer" onSubmit={(e) => { e.preventDefault(); send() }} onDragOver={(e) => e.preventDefault()} onDrop={(e) => { e.preventDefault(); add([...e.dataTransfer.files]) }}>
      {(reply || editing) && <Waiting text={editing ? t('editing') : t('replyingTo', { name: `${names[reply.author] ?? t('leftTeam')}: ${summary(reply)}` })} onDrop={() => (editing ? stopEditing() : onReply(null))} />}
      {attached && !editing && <Waiting text={refName(attached)} onDrop={() => onAttached(null)} />}
      {placing && <Waiting text={t('clickMap')} onDrop={() => onPlacing(false)} />}
      {!editing && files.map((f, i) => <Waiting key={`${f.name}${i}`} text={`${f.name} · ${sizeText(f.size)}`} onDrop={() => setFiles(files.filter((_, j) => j !== i))} />)}
      {error && <p class="warn small" role="alert">{error}</p>}
      {busy && <p class="muted small" role="status">{busy}</p>}
      {people && (
        <div class="chips">
          {Object.entries(names).filter(([id]) => id !== chat.me).map(([id, name]) => (
            <button key={id} type="button" class="chip" onClick={() => { insert(`@${name} `); setPicked([...picked, id]); setPeople(false) }}>{name}</button>
          ))}
        </div>
      )}
      <textarea ref={field} rows={2} value={text} placeholder={t('saySomething')} aria-label={t('saySomething')}
        onInput={(e) => setText(e.currentTarget.value)}
        onPaste={(e) => { if (e.clipboardData.files.length) { e.preventDefault(); add([...e.clipboardData.files]) } }}
        onKeyDown={(e) => {
          // Enter that ends typing a Chinese word does not send.
          if (e.key !== 'Enter' || e.shiftKey || e.isComposing || e.keyCode === 229) return
          e.preventDefault()
          send()
        }} />
      <input ref={input} type="file" multiple hidden onChange={(e) => { add([...e.currentTarget.files]); e.currentTarget.value = '' }} />
      <div class="pair">
        {!editing && (
          <>
            <button type="button" class="link" onClick={() => input.current.click()}>{t('file')}</button>
            <button type="button" class="link" aria-pressed={placing} onClick={() => onPlacing(!placing)}>{t('place')}</button>
            {here.kind !== 'dm' && <button type="button" class="link" aria-expanded={people} aria-label={t('mention')} title={t('mention')} onClick={() => setPeople(!people)}>@</button>}
            <button type="button" class="link" disabled={!!busy} onClick={async () => { const f = await record(); if (f) send([...files, f]) }}>{voice === null ? t('talk') : t('stopTalking', { n: voice })}</button>
          </>
        )}
        <button class="send" disabled={!!busy}>{t(editing ? 'save' : 'send')}</button>
      </div>
    </form>
  )
}

export function Waiting({ text, onDrop }) {
  return (
    <div class="waiting">
      <span class="cut">{text}</span>
      <button type="button" class="link" onClick={onDrop}>{t('cancel')}</button>
    </div>
  )
}

// Records a voice message: the seconds so far (null when not recording), and a button's action, which starts, or stops
// and gives the file. Phones play AAC in an MP4 only (11.3), so a browser that cannot make one says so.
const VOICE = 'audio/mp4;codecs=mp4a.40.2'
function useRecorder(onError) {
  const [seconds, setSeconds] = useState(null)
  const going = useRef(null)
  const end = () => {
    const g = going.current
    if (!g) return null
    going.current = null
    clearInterval(g.timer)
    setSeconds(null)
    return g
  }
  useEffect(() => () => {
    const g = end()
    if (g && g.recorder.state !== 'inactive') g.recorder.stop()
  }, [])
  return [seconds, async () => {
    const g = end()
    if (g) {
      if (g.recorder.state !== 'inactive') g.recorder.stop()
      await g.stopped
      const ms = Math.min(120000, g.length ?? Date.now() - g.start)
      if (ms < 1000) return onError(t('tooShort'))
      const file = new globalThis.File(g.parts, `${t('voiceName')}.m4a`, { type: 'audio/mp4' })
      file.duration = ms
      return file
    }
    if (!navigator.mediaDevices || !crypto.subtle) return onError(t('talkNeedsHttps'))
    if (!globalThis.MediaRecorder?.isTypeSupported(VOICE)) return onError(t('cannotRecord'))
    let stream
    try {
      stream = await navigator.mediaDevices.getUserMedia({ audio: true })
    } catch {
      return onError(t('noMicrophone'))
    }
    const recorder = new MediaRecorder(stream, { mimeType: VOICE })
    const now = { recorder, parts: [], start: Date.now() }
    recorder.ondataavailable = (e) => now.parts.push(e.data)
    now.stopped = new Promise((done) => (recorder.onstop = () => {
      now.length = Date.now() - now.start
      stream.getTracks().forEach((track) => track.stop())
      done()
    }))
    now.timer = setInterval(() => {
      const s = Math.floor((Date.now() - now.start) / 1000)
      setSeconds(Math.min(s, 120))
      // Two minutes at most: it stops by itself and waits to be sent.
      if (s >= 120 && recorder.state !== 'inactive') recorder.stop()
    }, 500)
    recorder.start()
    going.current = now
    setSeconds(0)
    onError('')
  }]
}
