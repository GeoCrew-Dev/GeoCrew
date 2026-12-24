import { useEffect, useRef, useState } from 'preact/hooks'
import { answerOf, isPast, ordered, wrongDue } from './calls.js'
import { newId, when, whyNot } from './Chat.jsx'
import { EndFor } from './Help.jsx'
import { t } from './i18n.js'
import { fromField } from './tasks.js'

const TITLES = { help: 'needsHelp', rollcall: 'rollBy', outing: 'outBy' }
const MINE = { help: 'iNeedHelp', rollcall: 'myRoll', outing: 'myOuting' }
const STATES = { seen: 'helpSeen', coming: 'helpComing', cannot: 'helpCannot', here: 'isHere' }

// Roll calls, outings and calls for help beside the map (protocol v1 11.6): starting one, who has answered, who has not.
// [writing] is what is being written: null, 'rollcall' or 'outing'.
export function Calls({ me, names, calls, leader, writing, onWriting, onPlace, onClose }) {
  const [, tick] = useState(0)
  useEffect(() => {
    const timer = setInterval(() => tick((n) => n + 1), 15e3)
    return () => clearInterval(timer)
  }, [])
  const all = ordered(calls.byId, me)
  const over = all.filter((m) => m.call.ended_at)
  return (
    <section class="chat calls" aria-label={t('calls')}>
      <div class="card-head">
        {writing && <button class="link" onClick={() => onWriting(null)}>{t('back')}</button>}
        <strong>{t(writing === 'rollcall' ? 'startRoll' : writing === 'outing' ? 'startOuting' : 'calls')}</strong>
        <button class="link" onClick={onClose}>{t('close')}</button>
      </div>
      {writing ? <Start key={writing} kind={writing} calls={calls} onStarted={() => onWriting(null)} /> : (
        <div class="talk">
          <div class="actions">
            {calls.mayRoll && <button onClick={() => onWriting('rollcall')}>{t('startRoll')}</button>}
            <button class={calls.mayRoll ? 'link' : ''} onClick={() => onWriting('outing')}>{t('startOuting')}</button>
          </div>
          {all.length === over.length && <p class="muted">{t('noCalls')}</p>}
          {all.filter((m) => !m.call.ended_at).map((m) => <Call key={m.id} {...{ m, me, names, calls, leader, onPlace }} />)}
          {over.length > 0 && <h2>{t('callsOver')}</h2>}
          {over.map((m) => <Call key={m.id} {...{ m, me, names, calls, leader, onPlace }} />)}
        </div>
      )}
    </section>
  )
}

function Call({ m, me, names, calls, leader, onPlace }) {
  const [error, setError] = useState('')
  const { kind, due, place, answers, waiting = [], ended_at: ended } = m.call
  const mine = m.author === me
  const past = isPast(m)
  const nameOf = (id) => (id === me ? t('me') : names[id] ?? t('leftTeam'))
  const act = (promise) => promise.then(() => setError(''), (e) => setError(whyNot(e)))
  const late = past && (kind === 'outing' || waiting.length > 0)
  return (
    <article class={`call${late ? ' late' : ''}`}>
      <p class="pair"><b class={!ended && (kind === 'help' || late) ? 'warn' : ''}>{t((mine ? MINE : TITLES)[kind] ?? 'calls', { name: nameOf(m.author) })}</b><span class="muted small when">{when(m.call.at)}</span></p>
      {m.text && <p class="what">{m.text}</p>}
      {due && <p class={late ? 'warn' : ''}>{t(kind === 'outing' ? (past ? 'wasBackBy' : 'backBy') : past ? 'rollPast' : 'answerBy', { at: when(due) })}</p>}
      {kind === 'rollcall' && (
        <>
          <p class="counts">{t('answeredOf', { n: answers.length, total: answers.length + waiting.length })}</p>
          {waiting.length > 0 && <p class={past ? 'warn' : ''}>{t('notAnswered', { names: waiting.map(nameOf).join(t('comma')) })}</p>}
        </>
      )}
      {answers.length > 0 && (
        <ul class="progress">
          {answers.map((a) => (
            <li key={a.member}>
              <b>{nameOf(a.member)}</b> {t(STATES[a.state] ?? 'helpSeen')} <span class="muted small">{when(a.at)}</span>
              {a.place && <button class="link" onClick={() => onPlace(m, a.place)}>{t('taskShow')}</button>}
              {a.text && <p class="what">{a.text}</p>}
            </li>
          ))}
        </ul>
      )}
      {ended && <p class="muted small">{t('endedBy', { name: nameOf(m.call.ended_by), at: when(ended) })}</p>}
      <div class="actions">
        {!ended && kind === 'rollcall' && waiting.includes(me) && <button onClick={() => act(calls.answer(m.id, 'here'))}>{t('iAmHere')}</button>}
        {!ended && kind === 'help' && !mine && answerOf(m, me) !== 'coming' && <button onClick={() => act(calls.answer(m.id, 'coming'))}>{t('iGo')}</button>}
        {!ended && kind === 'outing' && mine && <button onClick={() => act(calls.end(m.id))}>{t('iAmBack')}</button>}
        {place && <button class="link" onClick={() => onPlace(m, place)}>{t(kind === 'outing' ? 'leftFrom' : 'taskShow')}</button>}
        {!ended && kind === 'rollcall' && (mine || leader) && <button class="link" onClick={() => act(calls.end(m.id))}>{t('endRoll')}</button>}
        {!ended && kind === 'outing' && !mine && leader && <EndFor m={m} calls={calls} onError={setError} />}
      </div>
      {error && <p class="warn small" role="alert">{error}</p>}
    </article>
  )
}

const MINUTES = [10, 30, 60]

// A roll call or an outing. When someone is back is theirs to say: nothing is filled in for them.
function Start({ kind, calls, onStarted }) {
  const roll = kind === 'rollcall'
  const [text, setText] = useState(roll ? t('rollWords') : '')
  const [minutes, setMinutes] = useState(roll ? 30 : null)
  const [due, setDue] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const id = useRef(newId())
  const send = async (e) => {
    e.preventDefault()
    if (busy) return
    if (!roll && !text.trim()) return setError(t('outNowhere'))
    const at = minutes ? Date.now() + minutes * 60e3 : Date.parse(fromField(due))
    const wrong = wrongDue(at)
    if (wrong) return setError(t(wrong))
    setBusy(true)
    try {
      await calls.start({ id: id.current, kind, text: text.trim(), due: new Date(at).toISOString() })
      onStarted()
    } catch (err) {
      setBusy(false)
      setError(err.status === 403 ? t('rollForbidden') : whyNot(err))
    }
  }
  return (
    <form class="giving talk" onSubmit={send}>
      <label>
        {t(roll ? 'rollWhat' : 'outWhere')}
        <textarea rows={2} maxLength={2000} value={text} onInput={(e) => { setText(e.currentTarget.value); setError('') }} ref={(el) => { if (el && !el.dataset.seen) { el.dataset.seen = '1'; el.focus() } }} />
      </label>
      {roll && (
        <div class="chips" role="group" aria-label={t('rollDue')}>
          {MINUTES.map((n) => <button key={n} type="button" class={`chip${minutes === n ? ' on' : ''}`} aria-pressed={minutes === n} onClick={() => { setMinutes(n); setError('') }}>{t('withinMinutes', { n })}</button>)}
          <button type="button" class={`chip${minutes === null ? ' on' : ''}`} aria-pressed={minutes === null} onClick={() => setMinutes(null)}>{t('ownTime')}</button>
        </div>
      )}
      {minutes === null && (
        <label>
          {t(roll ? 'rollDue' : 'outDue')}
          <input type="datetime-local" value={due} onInput={(e) => { setDue(e.currentTarget.value); setError('') }} />
        </label>
      )}
      <p class="muted small">{t(roll ? 'rollHint' : 'outHint')}</p>
      {error && <p class="warn small" role="alert">{error}</p>}
      <div class="pair end">
        <button disabled={busy}>{t(roll ? 'rollSend' : 'outSend')}</button>
      </div>
    </form>
  )
}
