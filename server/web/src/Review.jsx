import { useEffect, useRef, useState } from 'preact/hooks'
import { Fields } from './Card.jsx'
import { File, Large, when, whyNot } from './Chat.jsx'
import { t } from './i18n.js'
import { beside, stateOf } from './reviews.js'
import { countOf, filesOf } from './team.js'

const TABS = ['pending', 'returned', 'passed']
export const REVIEW_STATES = { pending: 'toReview', returned: 'returned', passed: 'passed' }

// Going through what was collected, one row after the other (protocol v1 15): the map shows where it is, this panel its
// fields and photos. [lists] are the rows by state (reviews.js), [chosen] the id of the one shown, [onChosen] hears of
// another; [narrowed] says that the filters leave rows out,
// [busyElsewhere] that a row is being changed on the page: the keys are not for the review then.
export function Review({ ws, team, layers, names, reviews, lists, narrowed, mayReview, leader, keep, busyElsewhere, chosen, onChosen, onShow, onUpdate, onClose }) {
  const [tab, setTab] = useState(mayReview ? 'pending' : 'returned')
  const [large, setLarge] = useState(null)
  const [note, setNote] = useState(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [setting, setSetting] = useState(false)
  // What was marked last, to take it back.
  const [last, setLast] = useState(null)
  const list = lists[tab]
  const row = chosen && team.rows[chosen]
  const layer = row && layers.find((l) => l.id === row.layer)
  const at = list.findIndex((r) => r.id === chosen)
  // Where the shown row stood, for when it leaves the list; and how far the changes were read when it came up: what
  // changes after that has not been looked at, and the server turns the review down.
  const stood = useRef(0)
  if (at >= 0) stood.current = at
  const seen = useRef({})
  if (chosen && seen.current.id !== chosen) seen.current = { id: chosen, seq: team.seq }

  const go = (r) => {
    setNote(null)
    setError('')
    onChosen(r?.id ?? null)
    if (r) onShow(r.id)
  }
  const step = (by) => {
    const r = beside(list, chosen, stood.current, by)
    if (r) go(r)
  }
  // The first one by itself. One that another reviewer marks meanwhile stays: a click must not land on the row after it.
  useEffect(() => {
    if (!chosen && list.length) go(list[0])
  }, [tab, chosen, list.length])

  const mark = async (state, words) => {
    if (busy || !row) return
    if (state === 'returned' && !words?.trim()) return setError(t('returnNeedsNote'))
    setBusy(true)
    setError('')
    // Worked out before the list changes under it.
    const next = beside(list, chosen, stood.current, 1) ?? beside(list, chosen, stood.current, -1)
    try {
      await reviews.mark(row, state, words?.trim(), seen.current.seq)
      setLast(state === 'pending' ? null : { row, state })
      if (state === 'pending') setNote(null)
      else go(next)
    } catch (e) {
      if (e.code === 'changed') {
        // What came in is on the page before it can be marked again.
        await onUpdate()
        seen.current = { id: row.id, seq: team.seq }
      }
      setError({ changed: t('reviewChanged'), unknown_row: t('reviewGone'), not_reviewed: t('reviewOff') }[e.code] ?? whyNot(e))
    } finally {
      setBusy(false)
    }
  }
  const takeBack = async () => {
    setBusy(true)
    setError('')
    try {
      await reviews.mark(last.row, 'pending', null, team.seq)
      setLast(null)
      setTab('pending')
      go(last.row)
    } catch (e) {
      setError(whyNot(e))
    } finally {
      setBusy(false)
    }
  }

  // One hand on the keys: J and K go through, P passes, R returns. Never while something is being typed, a reason is half
  // written, or something else, such as a call for help, has come over the page: what is marked must be what is seen.
  const keys = useRef(null)
  keys.current = (e) => {
    if (e.ctrlKey || e.metaKey || e.altKey || e.repeat || e.isComposing || large || setting || busyElsewhere || note !== null) return
    if (e.target.closest?.('input, textarea, select') || document.querySelector('[aria-modal=true]')) return
    const act = { j: () => step(1), k: () => step(-1), p: () => mayReview && mark('passed'), r: () => mayReview && setNote('') }[e.key.toLowerCase()]
    if (!act || !row) return
    e.preventDefault()
    act()
  }
  useEffect(() => {
    const hear = (e) => keys.current(e)
    document.addEventListener('keydown', hear)
    return () => document.removeEventListener('keydown', hear)
  }, [])

  const state = row && stateOf(reviews.reviews, row.id)
  const verdict = row && reviews.reviews.byRow[row.id]?.verdict
  const files = row ? filesOf(team, row.id) : []
  const none = reviews.reviews.layers.length === 0
  return (
    <section class="chat review" aria-label={t('review')}>
      <div class="card-head">
        <strong>{t('review')}</strong>
        {leader && !none && <button class="link" aria-expanded={setting} onClick={() => setSetting(!setting)}>{t('reviewLayers')}</button>}
        <button class="link" onClick={onClose}>{t('close')}</button>
      </div>
      {setting || none ? <div class="talk"><Which {...{ team, layers, reviews, leader, none }} onStart={() => setSetting(true)} onDone={() => setSetting(false)} /></div> : (
        <>
          <div class="chips" role="group" aria-label={t('review')}>
            {TABS.map((k) => (
              <button key={k} class={`chip${tab === k ? ' on' : ''}`} aria-pressed={tab === k} onClick={() => { setTab(k); stood.current = 0; go(lists[k][0]) }}>
                {t(REVIEW_STATES[k])} {lists[k].length}
              </button>
            ))}
          </div>
          {narrowed && <p class="muted small">{t('reviewNarrowed')}</p>}
          <div class="talk">
            {last && (
              <p class="small" role="status">
                {t(last.state === 'passed' ? 'lastPassed' : 'lastReturned')} <button class="link" disabled={busy} onClick={takeBack}>{t('takeBack')}</button>
              </p>
            )}
            {!row && <p class="muted">{t({ pending: 'nothingToReview', returned: 'nothingReturned', passed: 'nothingPassed' }[tab])}</p>}
            {row && (row.deleted || !layer) && <p class="warn">{t('reviewGone')}</p>}
            {row && layer && !row.deleted && (
              <>
                <p class="pair"><b>{layer.name || t('unnamed')}</b><span class="muted small when">{at >= 0 ? t('nthOf', { i: at + 1, n: list.length }) : t(REVIEW_STATES[state])}</span></p>
                {verdict && <p class={state === 'passed' ? 'said' : 'said warn'}>{verdictText(state, verdict, names)}</p>}
                {layer.geometry !== 'None' && !row.fields.geom && <p class="warn small">{t('noPlace')}</p>}
                {files.length > 0 && <div class="photos">{files.map((f) => <File key={f.id} ws={ws} file={f} keep={keep} listen onLarge={setLarge} />)}</div>}
                <Fields layer={layer} row={row} names={names} />
              </>
            )}
          </div>
          {row && note !== null ? (
            <form class="giving" onSubmit={(e) => { e.preventDefault(); mark('returned', note) }}>
              <label>
                {t('returnWhy')}
                <textarea rows={2} maxLength={2000} value={note} placeholder={t('returnExample')} onInput={(e) => { setNote(e.currentTarget.value); setError('') }}
                  onKeyDown={(e) => {
                    if (e.key === 'Escape') setNote(null)
                    if (e.key === 'Enter' && (e.ctrlKey || e.metaKey) && !e.isComposing) { e.preventDefault(); mark('returned', note) }
                  }}
                  ref={(el) => { if (el && !el.dataset.seen) { el.dataset.seen = '1'; el.focus() } }} />
              </label>
              {error && <p class="warn small" role="alert">{error}</p>}
              <div class="pair end">
                <button type="button" class="link" onClick={() => { setNote(null); setError('') }}>{t('cancel')}</button>
                <button disabled={busy}>{t('return')}</button>
              </div>
            </form>
          ) : (
            <>
              {error && <p class="warn small" role="alert">{error}</p>}
              <div class="actions verdicts">
                <button class="link" disabled={!beside(list, chosen, stood.current, -1)} onClick={() => step(-1)}>{t('previousRow')}</button>
                <button class="link" disabled={!beside(list, chosen, stood.current, 1)} onClick={() => step(1)}>{t('nextRow')}</button>
                {mayReview && row && layer && !row.deleted && (
                  <>
                    {state !== 'returned' && <button class="back" disabled={busy} onClick={() => setNote('')}>{t('return')}</button>}
                    {state !== 'passed' && <button disabled={busy} onClick={() => mark('passed')}>{t('pass')}</button>}
                    {state !== 'pending' && <button class="link" disabled={busy} onClick={() => mark('pending')}>{t('reviewAgain')}</button>}
                  </>
                )}
              </div>
              {mayReview ? <p class="muted small keys">{t('reviewKeys')}</p> : <p class="muted small">{t('reviewLookOnly')}</p>}
            </>
          )}
        </>
      )}
      {large && <Large ws={ws} file={large} onClose={() => setLarge(null)} />}
    </section>
  )
}

// What a reviewer said of a row, in one line, for whoever sees it.
export function verdictText(state, verdict, names) {
  const words = { name: names[verdict.by] ?? t('leftTeam'), at: when(verdict.at) }
  if (state === 'pending') return t(verdict.state === 'returned' ? 'changedSinceReturned' : 'changedSincePassed', { ...words, note: verdict.note })
  if (state === 'passed') return t('passedBy', words) + (verdict.note ? ` ${verdict.note}` : '')
  return t('returnedBy', { ...words, note: verdict.note })
}

// Which layers are reviewed: the leader's to say.
function Which({ team, layers, reviews, leader, none, onStart, onDone }) {
  const [error, setError] = useState('')
  // The layer being switched, shown as it will be until the server has answered.
  const [busy, setBusy] = useState(null)
  if (!leader) return <p class="muted">{t('noReviewLayers')}</p>
  const on = new Set(reviews.reviews.layers)
  return (
    <>
      <p>{t('reviewLayersHint')}</p>
      {layers.map((l) => (
        <label class="check" key={l.id}>
          <input type="checkbox" checked={busy?.id === l.id ? busy.on : on.has(l.id)} disabled={busy?.id === l.id} onChange={(e) => {
            const wanted = e.currentTarget.checked
            // More than one can be ticked before the first of them opens the list.
            onStart()
            setBusy({ id: l.id, on: wanted })
            setError('')
            reviews.setLayer(l.id, wanted).catch((err) => setError(whyNot(err))).finally(() => setBusy(null))
          }} />
          <span class="cut">{l.name || t('unnamed')}</span>
          <span class="muted">{t('rows', { n: countOf(team, l.id) })}</span>
        </label>
      ))}
      {error && <p class="warn small" role="alert">{error}</p>}
      {!none && <div class="pair end"><button onClick={onDone}>{t('done')}</button></div>}
    </>
  )
}
