import { useEffect, useRef, useState } from 'preact/hooks'
import { newId, whyNot } from './Chat.jsx'
import { changesOf, textOf } from './edit.js'
import { t } from './i18n.js'
import { projection } from './crs.js'
import { complete, crosses, geometryOf, without } from './shape.js'

// Changing a row, or making one. [editing] is what is being done: { mode: 'shape' | 'fields', layer, row: the row as it was when this
// was begun, null for a new one, id: the row's, shape, past: the shapes before, step, corner, few, many }
// (shaping.js). [onSave] sends { set } and
// closes this once it is done. [barred]: this member may not change the layer any more; what was written stays to be copied.
export function Editing({ editing, barred, onEditing, onSave, onClose }) {
  const { mode, layer, row, shape, past, corner, few, many } = editing
  const [texts, setTexts] = useState(() => Object.fromEntries(layer.fields.map((f) => [f.id, textOf(f, row?.fields[f.id])])))
  const [wrong, setWrong] = useState({})
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const [sure, setSure] = useState(false)
  // Sent again after a failure, the same change is the same one.
  const sent = useRef(null)
  const point = /Point$/.test(layer.geometry)
  const { set, wrong: now } = changesOf(layer.fields, row?.fields ?? {}, texts)
  const dirty = past.length > 0 || Object.keys(set).length > 0 || Object.keys(now).length > 0
  useEffect(() => setError(''), [shape, texts])

  const save = async (change) => {
    if (busy) return
    const key = JSON.stringify(change)
    if (sent.current?.key !== key) sent.current = { key, id: newId() }
    setBusy(true)
    try {
      await onSave({ ...change, id: sent.current.id })
    } catch (e) {
      setBusy(false)
      setError(e.code === 'unknown_layer' ? t('layerGone') : whyNot(e))
    }
  }
  const drawn = () => {
    if (crosses(shape)) return setError(t('crossesItself'))
    if (!row) return onEditing({ ...editing, mode: 'fields', corner: null })
    save({ set: { geom: geometryOf(shape, projection(layer.crs)) } })
  }
  const submit = (e) => {
    e.preventDefault()
    setWrong(now)
    if (Object.keys(now).length) return setError(t('fixFirst'))
    if (row && !Object.keys(set).length) return onClose()
    save({ set: row || !shape ? set : { ...set, geom: geometryOf(shape, projection(layer.crs)) } })
  }
  const back = () => onEditing({ ...editing, shape: past.at(-1), past: past.slice(0, -1), step: null, corner: null, few: false })
  const at = corner && shape?.paths[corner.path]?.corners[corner.k]?.at
  const smaller = corner && without(shape, corner.path, corner.k)
  const leave = () => (dirty && !sure ? setSure(true) : onClose())

  return (
    <div class="card editing" role="group" aria-label={layer.name}>
      <div class="card-head">
        <strong>{t(!row ? 'newIn' : mode === 'fields' ? 'changeFields' : point ? 'movePoint' : 'changeShape', { layer: layer.name })}</strong>
        {mode === 'fields' && !row && shape && <button class="link" onClick={() => onEditing({ ...editing, mode: 'shape' })}>{t('back')}</button>}
      </div>
      {mode === 'shape' ? (
        <>
          <p class="small muted">{t(point ? 'pointHint' : row ? 'shapeHint' : /Line/.test(layer.geometry) ? 'pickLine' : 'pickArea')}</p>
          {row && !many && <p class="small muted by-keys">{t(point ? 'pointKeys' : 'shapeKeys')}</p>}
          {many && <p class="small warn">{t('zoomForCorners')}</p>}
          {/* Where the chosen corner is now: what a screen reader hears when it is moved. */}
          <p class="small corner-at" aria-live="polite">{at && t(point ? 'pointAt' : 'cornerAt', { n: corner.k + 1, lon: at[0].toFixed(6), lat: at[1].toFixed(6) })}</p>
          {few && <p class="small warn" role="alert">{t(shape.paths[corner?.path]?.kind === 'ring' ? 'cornersOfArea' : 'cornersOfLine')}</p>}
          <div class="actions">
            <button disabled={busy || barred || !complete(shape) || (!!row && !past.length)} onClick={drawn}>{t(row ? 'save' : 'next')}</button>
            {past.length > 0 && <button class="link" onClick={back}>{t('undoStep')}</button>}
            {corner && !point && <button class="link" disabled={!smaller} onClick={() => onEditing({ ...editing, shape: smaller, past: [...past, shape], step: null, corner: null })}>{t('dropCorner')}</button>}
            <button class="link" onClick={leave}>{t('cancel')}</button>
          </div>
        </>
      ) : (
        <form class="giving" onSubmit={submit}>
          {layer.fields.map((f, i) => <Field key={f.id} field={f} first={i === 0} value={texts[f.id]} wrong={wrong[f.id] && now[f.id]} onInput={(v) => setTexts((all) => ({ ...all, [f.id]: v }))} />)}
          <div class="actions">
            <button disabled={busy || barred}>{t('save')}</button>
            <button type="button" class="link" onClick={leave}>{t('cancel')}</button>
          </div>
        </form>
      )}
      {barred && <p class="warn small" role="alert">{t(mode === 'fields' ? 'barredNow' : 'barredShape')}</p>}
      {error && <p class="warn small" role="alert">{error}</p>}
      {sure && dirty && (
        <div class="actions" role="alert">
          <span class="small">{t('dropChanges')}</span>
          <button class="link" onClick={onClose}>{t('dropDraft')}</button>
          <button class="link" onClick={() => setSure(false)}>{t('goOn')}</button>
        </div>
      )}
    </div>
  )
}

const TYPES = { date: 'date', datetime: 'datetime-local' }

function Field({ field: f, value, wrong, first, onInput }) {
  const focus = (el) => {
    if (!first || !el || el.dataset.seen) return
    el.dataset.seen = '1'
    el.focus()
  }
  const props = { value, onInput: (e) => onInput(e.currentTarget.value), 'aria-invalid': wrong ? 'true' : undefined, ref: focus }
  const options = f.type === 'boolean' ? [['true', t('yes')], ['false', t('no')]] : Array.isArray(f.options) && f.type !== 'json' ? f.options.map((o) => [String(o), String(o)]) : null
  return (
    <label>
      {f.name}
      {f.type === 'json' ? <span class="muted small">{t('onPhoneOnly')}</span> : options ? (
        <select {...props}>
          <option value="">{t('emptyValue')}</option>
          {options.map(([k, text]) => <option key={k} value={k}>{text}</option>)}
          {/* One typed on a phone that is not in the list stays as it is until another is chosen. */}
          {value !== '' && !options.some(([k]) => k === value) && <option value={value}>{value}</option>}
        </select>
      ) : f.type === 'string' ? <textarea rows={value.length > 30 || value.includes('\n') ? 3 : 1} {...props} /> : <input type={TYPES[f.type] ?? 'text'} inputMode={f.type === 'integer' || f.type === 'real' ? 'decimal' : undefined} {...props} />}
      {wrong && <span class="warn small">{t(wrong)}</span>}
    </label>
  )
}
