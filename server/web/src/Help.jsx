import { useEffect, useState } from 'preact/hooks'
import { ago, answerOf } from './calls.js'
import { whyNot } from './Chat.jsx'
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
      <div class="help-box">
        <h1>{t('needsHelp', { name })}</h1>
        {m.text && <p class="what">{m.text}</p>}
        <p>{t(since.unit, { n: since.n })}{m.call.place ? '' : ` · ${t('helpNoPlace')}`}</p>
        <div class="actions">
          {m.call.place && <button ref={(b) => { if (b && !b.dataset.seen) { b.dataset.seen = '1'; b.focus() } }} onClick={() => onPlace(m)}>{t('taskShow')}</button>}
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
