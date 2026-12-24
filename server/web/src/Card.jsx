import { Fragment } from 'preact'
import { useState } from 'preact/hooks'
import { when, whyNot } from './Chat.jsx'
import { t } from './i18n.js'
import { cellText } from './rows.js'

export const shownText = (field, value) => (field.type === 'boolean' && typeof value === 'boolean' ? t(value ? 'yes' : 'no') : cellText(value, field.type))

// Everything about one row, and [children]: what can be done with it. [conflicts] are those of its changes that nobody
// has settled yet, [onSettle] settles one; [review] is what to say of its review, { text, warn }.
export function Card({ layer, row, names, conflicts, review, onSettle, onClose, children }) {
  return (
    <div class="card">
      <div class="card-head">
        <strong>{layer.name}</strong>
        <button class="link" onClick={onClose}>{t('close')}</button>
      </div>
      {conflicts.map((c) => <Conflict key={c.id} {...{ conflict: c, layer, names, onSettle }} />)}
      {review && <p class={review.warn ? 'said warn' : 'said'}>{review.text}</p>}
      <Fields layer={layer} row={row} names={names} />
      <div class="actions">{children}</div>
    </div>
  )
}

export function Fields({ layer, row, names }) {
  return (
    <dl class="fields">
      {layer.fields.map((f) => (
        <Fragment key={f.id}>
          <dt>{f.name}</dt>
          <dd>{shownText(f, row.fields[f.id])}</dd>
        </Fragment>
      ))}
      <dt>{t('collectedBy')}</dt>
      <dd>{names[row.owner] || ''}</dd>
      <dt>{t('collectedAt')}</dt>
      <dd>{cellText(row.made, 'time')}</dd>
    </dl>
  )
}

// Two people changed the same thing at the same time (6.5): what it is now, what the other one was, and which to have.
export function Conflict({ conflict: c, layer, names, onSettle }) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const field = layer.fields.find((f) => f.id === c.field)
  const by = (side) => (side ? `${names[side.by] ?? t('leftTeam')} · ${when(side.at)}` : '')
  const text = (side) => {
    if (c.field === 'geom') return by(side)
    const words = field ? shownText(field, side?.value) : String(side?.value ?? '')
    return `${words || t('emptyValue')}（${by(side)}）`
  }
  const choose = (which) => {
    setBusy(true)
    onSettle(c.id, which).catch((e) => setError(e.status === 403 ? t('conflictNotYours') : whyNot(e))).finally(() => setBusy(false))
  }
  const what = { delete_rejected: 'conflictNotDeleted', delete_overridden: 'conflictBack', deleted_field: 'conflictNoField' }[c.kind]
  const name = c.field === 'geom' ? t(/Point$/.test(layer.geometry) ? 'position' : 'shape') : field?.name
  return (
    <div class="theirs" role="group" aria-label={t('conflict')}>
      <p class="warn">{what ? t(what, { name: names[c.lost?.by] ?? t('leftTeam') }) : t('conflictField', { field: name ?? '' })}</p>
      {/* Whose each was of a delete and a change that met; those from before 2026-12-24 name only the delete. */}
      {/^delete_/.test(c.kind) && c.kept && <p>{t('conflictDeletedBy')}{by(c.lost)}<br />{t('conflictChangedBy')}{by(c.kept)}</p>}
      {!what && <p>{t('conflictNow')}{text(c.kept)}</p>}
      {(!what || c.kind === 'deleted_field') && <p>{t('conflictOther')}{text(c.lost)}</p>}
      <div class="actions">
        <button class="link" disabled={busy} onClick={() => choose('kept')}>{t(what ? 'conflictLeave' : 'conflictKeep')}</button>
        {c.kind !== 'deleted_field' && <button class="link" disabled={busy} onClick={() => choose('lost')}>{t(what ? 'conflictDelete' : 'conflictUseOther')}</button>}
      </div>
      {error && <p class="warn small" role="alert">{error}</p>}
    </div>
  )
}
