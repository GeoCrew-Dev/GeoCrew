import { useEffect, useRef, useState } from 'preact/hooks'
import { File, Large, newId, Waiting, when, whyNot } from './Chat.jsx'
import { sizeText } from './chat.js'
import { thumbOf, upload } from './files.js'
import { t } from './i18n.js'
import { doneBy, fromField, groupOf, isLate, isOver, putAside, sketched, sortedTasks, toField } from './tasks.js'

const KINDS = [['Point', 'point'], ['LineString', 'line'], ['Polygon', 'area']]
const STEPS = { sent: 'stepSent', seen: 'stepSeen', doing: 'stepDoing', done: 'stepDone' }

// The team's tasks beside the map (protocol v1 14): the lists, one task, and giving one. [giving] is the task being
// written: { step: 'place'|'what', kind, points, geometry, ref, text, who, due, and id, base_version and what it [was] of
// one being changed }; put [aside] while something else is looked at, it is there to go on with.
export function Tasks({ ws, me, names, tasks, chosen, onChosen, giving: draft, onGiving, onShow, keep, refName, onClose }) {
  const giving = draft?.aside ? null : draft
  const task = chosen && tasks.byId[chosen]
  const all = Object.values(tasks.byId)
  const back = giving ? () => onGiving(giving.step === 'what' && !giving.ref && !giving.id ? { ...giving, step: 'place' } : putAside(giving)) : task ? () => onChosen(null) : null
  return (
    <section class="chat tasks" aria-label={t('tasks')}>
      <div class="card-head">
        {back && <button class="link" onClick={back}>{t('back')}</button>}
        <strong>{t(giving ? (giving.id ? 'editTask' : 'giveTask') : 'tasks')}</strong>
        <button class="link" onClick={onClose}>{t('close')}</button>
      </div>
      {draft?.aside && (
        <div class="kept">
          <button class="chip on" onClick={() => onGiving({ ...draft, aside: false })}>{t(draft.id ? 'goOnChanging' : 'goOnGiving')}</button>
          <button class="link" onClick={() => onGiving(null)}>{t('dropDraft')}</button>
        </div>
      )}
      {giving?.step === 'place' ? <Place giving={giving} onGiving={onGiving} /> : giving ? (
        <What {...{ me, names, tasks, giving, onGiving, refName }} onGiven={(id) => { onGiving(null); onChosen(id) }} />
      ) : task ? (
        <One key={task.id} {...{ ws, me, names, tasks, task, onShow, keep, refName }} mayEdit={!draft?.id} onEdit={() => onGiving({
          step: 'what', id: task.id, base_version: task.version, kind: 'Point', points: [], geometry: task.geometry, ref: task.ref, ...written(task), was: written(task),
        })} />
      ) : (
        <div class="talk">
          {tasks.mayGive && !draft && <button onClick={() => onGiving({ step: 'place', kind: 'Point', points: [], text: '', who: [], due: '' })}>{t('giveTask')}</button>}
          {all.length === 0 && <p class="muted">{t('noTasks')}</p>}
          {['mine', 'others', 'over'].map((group) => {
            const list = sortedTasks(all.filter((x) => groupOf(x, me) === group), group)
            return list.length > 0 && (
              <div key={group}>
                <h2>{t({ mine: 'tasksMine', others: 'tasksOthers', over: 'tasksOver' }[group])}</h2>
                <ul class="channels">
                  {list.map((x) => (
                    <li key={x.id}>
                      <button onClick={() => { onChosen(x.id); onShow(x, false) }}>
                        <span class="task-line">
                          <span class="cut">{x.text}</span>
                          <span class={`small ${isLate(x) ? 'warn' : 'muted'}`}>{progress(x)}{x.due && !isOver(x) ? ` · ${t(isLate(x) ? 'taskWasDue' : 'taskDue', { at: when(x.due) })}` : ''}</span>
                        </span>
                      </button>
                    </li>
                  ))}
                </ul>
              </div>
            )
          })}
        </div>
      )}
    </section>
  )
}

// What of [task] its form holds.
const written = (task) => ({ text: task.text, who: task.assignees.map((a) => a.member), due: toField(task.due) })
const progress = (x) => (x.cancelled_at ? t('taskCancelled') : t('doneOf', { done: doneBy(x), total: x.assignees.length }))

function Place({ giving, onGiving }) {
  const { kind, points } = giving
  return (
    <div class="giving">
      <div class="chips" role="group" aria-label={t('taskWhere')}>
        {KINDS.map(([k, word]) => <button key={k} class={`chip${kind === k ? ' on' : ''}`} aria-pressed={kind === k} onClick={() => onGiving({ ...giving, kind: k, points: [] })}>{t(word)}</button>)}
      </div>
      <p>{t({ Point: 'pickPoint', LineString: 'pickLine', Polygon: 'pickArea' }[kind])}</p>
      <div class="pair">
        {points.length > 0 && <button class="link" onClick={() => onGiving({ ...giving, points: points.slice(0, -1) })}>{t('undoPoint')}</button>}
        <button class="send" disabled={!sketched(kind, points)} onClick={() => onGiving({ ...giving, geometry: sketched(kind, points), step: 'what' })}>{t('next')}</button>
      </div>
    </div>
  )
}

const WHERE = { Point: 'wherePoint', MultiPoint: 'wherePoint', LineString: 'whereLine', MultiLineString: 'whereLine', Polygon: 'whereArea', MultiPolygon: 'whereArea' }
const whereOf = (task, refName) => (task.ref ? (task.ref.hidden ? t('taskHidden') : t('whereFeature', { name: refName(task.ref) })) : t(WHERE[task.geometry?.type] ?? 'wherePoint'))

function What({ me, names, tasks, giving, onGiving, refName, onGiven }) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const id = useRef(giving.id ?? newId())
  useEffect(() => setError(''), [giving.text, giving.who])
  const { theirs } = giving
  const send = async (e) => {
    e.preventDefault()
    if (busy) return
    if (!giving.text.trim()) return setError(t('taskNoText'))
    if (!giving.who.length) return setError(t('taskNoOne'))
    setBusy(true)
    const body = { text: giving.text.trim(), due: fromField(giving.due), assignees: giving.who }
    try {
      if (giving.id) await tasks.change(giving.id, { ...body, base_version: theirs?.version ?? giving.base_version })
      else await tasks.give({ id: id.current, ...body, geometry: giving.geometry, ...(giving.ref && { ref: giving.ref }) })
      onGiven(id.current)
    } catch (err) {
      setBusy(false)
      if (err.code === 'stale' && err.data?.task) return onGiving({ ...giving, theirs: err.data.task })
      setError(whyTask(err, names))
    }
  }
  return (
    <form class="giving talk" onSubmit={send}>
      <p class="muted">{whereOf(giving, refName)}</p>
      <label>
        {t('taskWhat')}
        <textarea rows={4} maxLength={2000} value={giving.text} onInput={(e) => onGiving({ ...giving, text: e.currentTarget.value })} ref={(el) => { if (el && !el.dataset.seen) { el.dataset.seen = '1'; el.focus() } }} />
      </label>
      <fieldset>
        <legend>{t('taskWho')}</legend>
        {/* Those it was given to who have left are listed too, to be left on it or taken off. */}
        {[...Object.entries(names), ...(giving.was?.who ?? []).filter((m) => !names[m]).map((m) => [m, t('leftTeam')])].map(([m, name]) => (
          <label key={m} class="check">
            <input type="checkbox" checked={giving.who.includes(m)} onChange={(e) => onGiving({ ...giving, who: e.currentTarget.checked ? [...giving.who, m] : giving.who.filter((x) => x !== m) })} />
            {name}{m === me ? ` (${t('me')})` : ''}
          </label>
        ))}
      </fieldset>
      <label>
        {t('taskWhen')}
        <input type="datetime-local" value={giving.due} onInput={(e) => onGiving({ ...giving, due: e.currentTarget.value })} />
      </label>
      {error && <p class="warn small" role="alert">{error}</p>}
      {theirs ? (
        <div class="theirs" role="alert">
          <p class="warn">{t(theirs.cancelled_at ? 'taskStaleCancelled' : 'taskStale')}</p>
          <p class="what">{theirs.text}</p>
          <p class="small">{theirs.assignees.map((a) => names[a.member] ?? t('leftTeam')).join(t('comma'))}{theirs.due ? ` · ${t('taskDue', { at: when(theirs.due) })}` : ` · ${t('taskNoDue')}`}</p>
          <div class="actions">
            <button type="button" class="link" onClick={() => onGiving(null)}>{t('useTheirs')}</button>
            <button disabled={busy}>{t('useMine')}</button>
          </div>
        </div>
      ) : (
        <div class="pair end">
          <button disabled={busy}>{t(giving.id ? 'save' : 'taskSend')}</button>
        </div>
      )}
    </form>
  )
}

function whyTask(e, names) {
  if (e.code === 'cannot_see') return t('taskCannotSee', { name: (e.data.members ?? []).map((m) => names[m] ?? t('leftTeam')).join(', ') })
  if (e.code === 'unknown_row') return t('taskUnsynced')
  if (e.status === 403) return t('taskForbidden')
  return whyNot(e)
}

function One({ ws, me, names, tasks, task, onShow, keep, refName, mayEdit, onEdit }) {
  const [error, setError] = useState('')
  const [sure, setSure] = useState(false)
  const [reporting, setReporting] = useState(false)
  const [large, setLarge] = useState(null)
  const mine = task.assignees.find((a) => a.member === me)
  const act = (promise) => promise.then(() => setError(''), (e) => setError(whyTask(e, names)))
  const cancel = (cancelled) => act(tasks.change(task.id, { cancelled, base_version: task.version }))
  // Opened by the one it was given to: seen (14.3).
  useEffect(() => {
    if (mine?.state === 'sent' && !task.cancelled_at) tasks.report(task.id, { state: 'seen' }).catch(() => {})
  }, [task.id, mine?.state])
  return (
    <div class="talk one">
      <p class="what">{task.text}</p>
      <p class="muted small">{task.by === me ? t('taskByMe', { at: when(task.at) }) : t('taskBy', { name: names[task.by] ?? t('leftTeam'), at: when(task.at) })}</p>
      <p class={task.ref?.hidden ? 'warn' : ''}>{whereOf(task, refName)}{' '}
        {task.geometry && <button class="link" onClick={() => onShow(task, true)}>{t('taskShow')}</button>}</p>
      {task.due && <p class={isLate(task) ? 'warn' : ''}>{t(isLate(task) ? 'taskWasDue' : 'taskDue', { at: when(task.due) })}</p>}
      {task.cancelled_at && <p class="warn">{t('taskCancelled')}</p>}
      <ul class="progress">
        {task.assignees.map((a) => (
          <li key={a.member}>
            <b>{names[a.member] ?? t('leftTeam')}{a.member === me ? ` (${t('me')})` : ''}</b> <span class={`step ${a.state}`}>{t(STEPS[a.state])}</span>{' '}
            {a.at && <span class="muted small">{when(a.at)}</span>}
            {a.note && <p class="what">{a.note}</p>}
            {a.files?.map((f) => <File key={f.sha256} ws={ws} file={f} keep={keep} onLarge={setLarge} />)}
          </li>
        ))}
      </ul>
      {error && <p class="warn small" role="alert">{error}</p>}
      {reporting ? <Report ws={ws} names={names} onCancel={() => setReporting(false)} onReport={(body) => tasks.report(task.id, { state: 'done', ...body }).then(() => setReporting(false))} /> : (
        <div class="actions">
          {mine && !task.cancelled_at && mine.state !== 'done' && <button onClick={() => setReporting(true)}>{t('stepDone')}</button>}
          {mine && !task.cancelled_at && (mine.state === 'sent' || mine.state === 'seen') && <button class="link" onClick={() => act(tasks.report(task.id, { state: 'doing' }))}>{t('stepDoing')}</button>}
          {mine?.state === 'done' && !task.cancelled_at && <button class="link" onClick={() => act(tasks.report(task.id, { state: 'doing', note: mine.note, files: mine.files }))}>{t('taskNotDone')}</button>}
          {task.can_edit && !task.cancelled_at && !sure && (
            <>
              {mayEdit && <button class="link" onClick={onEdit}>{t('editTask')}</button>}
              <button class="link" onClick={() => setSure(true)}>{t('cancelTask')}</button>
            </>
          )}
          {task.can_edit && task.cancelled_at && <button class="link" onClick={() => cancel(false)}>{t('restoreTask')}</button>}
        </div>
      )}
      {sure && !task.cancelled_at && (
        <div class="actions">
          <span class="small">{t('cancelTaskSure')}</span>
          <button class="link" onClick={() => { cancel(true); setSure(false) }}>{t('cancelTask')}</button>
          <button class="link" onClick={() => setSure(false)}>{t('keepTask')}</button>
        </div>
      )}
      {large && <Large ws={ws} file={large} onClose={() => setLarge(null)} />}
    </div>
  )
}

function Report({ ws, names, onReport, onCancel }) {
  const [note, setNote] = useState('')
  const [files, setFiles] = useState([])
  const [busy, setBusy] = useState('')
  const [error, setError] = useState('')
  const input = useRef(null)
  const send = async (e) => {
    e.preventDefault()
    setError('')
    setBusy(t('sending'))
    try {
      const sent = []
      for (const f of files) {
        const type = f.type || 'application/octet-stream'
        const thumb = /^(image|video)\//.test(type) ? await thumbOf(f) : null
        sent.push({ sha256: await upload(ws, f, type, (p) => setBusy(t('uploading', { name: f.name, n: Math.round(p * 100) }))), type, size: f.size, name: f.name, ...(thumb && { thumb: await upload(ws, thumb, 'image/jpeg') }) })
      }
      await onReport({ ...(note.trim() && { note: note.trim() }), ...(sent.length && { files: sent }) })
    } catch (err) {
      setBusy('')
      setError(whyTask(err, names))
    }
  }
  return (
    <form class="giving" onSubmit={send}>
      <textarea rows={2} maxLength={2000} value={note} placeholder={t('taskNote')} aria-label={t('taskNote')} onInput={(e) => setNote(e.currentTarget.value)} />
      {files.map((f, i) => <Waiting key={`${f.name}${i}`} text={`${f.name} · ${sizeText(f.size)}`} onDrop={() => setFiles(files.filter((_, j) => j !== i))} />)}
      {busy && <p class="muted small" role="status">{busy}</p>}
      {error && <p class="warn small" role="alert">{error}</p>}
      <input ref={input} type="file" multiple hidden onChange={(e) => { setFiles([...files, ...e.currentTarget.files].slice(0, 9)); e.currentTarget.value = '' }} />
      <div class="pair">
        <button type="button" class="link" onClick={() => (crypto.subtle ? input.current.click() : setError(t('filesNeedHttps')))}>{t('photo')}</button>
        <button type="button" class="link" onClick={onCancel}>{t('cancel')}</button>
        <button class="send" disabled={!!busy}>{t('stepDone')}</button>
      </div>
    </form>
  )
}
