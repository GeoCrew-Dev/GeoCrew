import { useEffect, useState } from 'preact/hooks'
import { ago, answerOf } from './calls.js'
import { when, whyNot } from './Chat.jsx'
import { t } from './i18n.js'

const STATES = { seen: 'helpSeen', coming: 'helpComing', cannot: 'helpCannot' }

// Someone calls for help: over the whole page, with a sound, until it is answered or put aside (protocol v1 11.6).
export function Help({ call: m, me, names, calls, mayEnd, onPlace, onAside }) {
  const [error, setError] = useState('')
  const [sure, setSure] = useState(false)
  const [, tick] = useState(0)
  const mine = answerOf(m, me)
  const silent = useAlarm(!mine || mine === 'seen')
  const name = names[m.author] ?? t('leftTeam')
  // Shown is seen: whoever calls knows that somebody has it on the screen.
  useEffect(() => {
    if (!mine && !document.hidden) calls.answer(m.id, 'seen').catch(() => {})
    const timer = setInterval(() => tick((n) => n + 1), 30e3)
    return () => clearInterval(timer)
  }, [m.id])
  const act = (promise) => promise.then(() => setError(''), (e) => setError(whyNot(e)))
  const since = ago(m.call.at)
  return (
    <div class="help" role="alertdialog" aria-modal="true" aria-label={t('needsHelp', { name })}>
      <div class="help-box" tabIndex={-1} ref={takeFocus}>
        <h1>{t('needsHelp', { name })}</h1>
        {m.text && <p class="what">{m.text}</p>}
        <p>{t(since.unit, { n: since.n })}{m.call.place ? '' : ` · ${t('helpNoPlace')}`}</p>
        <div class="actions">
          {m.call.place && <button onClick={() => onPlace(m)}>{t('taskShow')}</button>}
          {mine !== 'coming' && <button onClick={() => act(calls.answer(m.id, 'coming'))}>{t('iGo')}</button>}
          {mine !== 'cannot' && <button onClick={() => act(calls.answer(m.id, 'cannot'))}>{t('iCannot')}</button>}
          <button class="link" onClick={onAside}>{t('close')}</button>
        </div>
        <ul class="progress">
          {m.call.answers.map((a) => <li key={a.member}><b>{names[a.member] ?? t('leftTeam')}{a.member === me ? ` (${t('me')})` : ''}</b> {t(STATES[a.state] ?? 'helpSeen')}{a.text ? `: ${a.text}` : ''}</li>)}
        </ul>
        {mayEnd && !sure && <button class="link" onClick={() => setSure(true)}>{t('endHelp')}</button>}
        {sure && (
          <div class="actions">
            <span class="small">{t('endHelpSure')}</span>
            <button class="link" onClick={() => act(calls.end(m.id))}>{t('endHelp')}</button>
            <button class="link" onClick={() => setSure(false)}>{t('cancel')}</button>
          </div>
        )}
        {error && <p class="warn small" role="alert">{error}</p>}
        {silent && <p class="muted small">{t('noSoundYet')}</p>}
      </div>
    </div>
  )
}

// Someone did not come back when they said (11.6): over the page as a call for help is, until it is put aside.
// [seenAt] is where the team last saw them, if they share it.
export function Late({ call: m, names, calls, mayEnd, seenAt, onPlace, onAside }) {
  const [error, setError] = useState('')
  const silent = useAlarm(true)
  const name = names[m.author] ?? t('leftTeam')
  return (
    <div class="help late" role="alertdialog" aria-modal="true" aria-label={t('notBack', { name })}>
      <div class="help-box" tabIndex={-1} ref={takeFocus}>
        <h1>{t('notBack', { name })}</h1>
        {m.text && <p class="what">{t('wentTo', { where: m.text })}</p>}
        <p>{t('saidBackBy', { at: when(m.call.due) })}</p>
        <div class="actions">
          {seenAt && <button onClick={() => onPlace(m, seenAt)}>{t('lastSeen')}</button>}
          {m.call.place && <button onClick={() => onPlace(m, m.call.place)}>{t('leftFrom')}</button>}
          <button onClick={onAside}>{t('gotIt')}</button>
        </div>
        {mayEnd && <EndFor m={m} calls={calls} onError={setError} />}
        {error && <p class="warn small" role="alert">{error}</p>}
        {silent && <p class="muted small">{t('noSoundYet')}</p>}
      </div>
    </div>
  )
}

// The leader ends another's outing, asked once more: whoever has no phone on them is told of by word of mouth.
export function EndFor({ m, calls, onError }) {
  const [sure, setSure] = useState(false)
  if (!sure) return <button class="link" onClick={() => setSure(true)}>{t('theyAreBack')}</button>
  return (
    <div class="actions">
      <span class="small">{t('theyAreBackSure')}</span>
      <button class="link" onClick={() => calls.end(m.id).then(() => onError(''), (e) => onError(whyNot(e)))}>{t('theyAreBack')}</button>
      <button class="link" onClick={() => setSure(false)}>{t('cancel')}</button>
    </div>
  )
}

// The box itself, not a button in it: whoever is typing when it comes up would press that with the next Enter.
function takeFocus(el) {
  if (!el || el.dataset.seen) return
  el.dataset.seen = '1'
  el.focus()
}

// Two tones every two seconds while [on]. A browser lets a page make a sound only once something in it was clicked:
// until then this says so.
function useAlarm(on) {
  const [silent, setSilent] = useState(false)
  useEffect(() => {
    if (!on || !globalThis.AudioContext) return
    const audio = new AudioContext()
    const ring = () => {
      setSilent(audio.state !== 'running')
      if (audio.state !== 'running') return
      for (const [i, pitch] of [880, 660].entries()) {
        const tone = audio.createOscillator()
        const loud = audio.createGain()
        tone.frequency.value = pitch
        const at = audio.currentTime + i * 0.35
        loud.gain.setValueAtTime(0.3, at)
        loud.gain.exponentialRampToValueAtTime(0.001, at + 0.33)
        tone.connect(loud).connect(audio.destination)
        tone.start(at)
        tone.stop(at + 0.34)
      }
    }
    const wake = () => audio.resume().then(ring, () => {})
    ring()
    const timer = setInterval(ring, 2000)
    addEventListener('pointerdown', wake)
    return () => {
      clearInterval(timer)
      removeEventListener('pointerdown', wake)
      audio.close()
    }
  }, [on])
  return on && silent
}
