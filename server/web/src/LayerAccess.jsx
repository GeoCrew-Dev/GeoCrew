import { useCallback, useEffect, useState } from 'preact/hooks'
import { api } from './api.js'
import { whyNot } from './Chat.jsx'
import { same } from './edit.js'
import { t, tOr } from './i18n.js'
import { BASE, byRank, mayOverride, PER_LAYER } from './roles.js'
import { useRun, Wrong } from './Sure.jsx'

const roleName = (r) => (r.id === BASE ? t('everyone') : r.name)
const levelName = (perm, level) => (perm === 'view_layer' ? t(level ? 'seesLayer' : 'hidesLayer') : tOr(`level_${perm}_${level}`, `level_${level}`))
const has = (set) => !!set && Object.keys(set).length > 0

// What roles may do on one layer, where that is not what they may do elsewhere (protocol v1 4.4 and 5.5).
export function LayerAccess({ base, team, layers, act, stamp }) {
  const [all, setAll] = useState(null)
  const [error, setError] = useState('')
  const [open, setOpen] = useState(null)
  const ids = layers.map((l) => l.id).join()
  const load = useCallback(async () => {
    try {
      const read = await Promise.all(layers.map((l) => api('GET', `${base}/layers/${l.id}/overrides`).then(({ data }) => [l.id, data ?? {}])))
      setAll(Object.fromEntries(read))
      setError('')
    } catch (e) {
      setError(whyNot(e))
    }
  }, [base, ids])
  useEffect(() => void load(), [load, stamp])
  const layer = open && layers.find((l) => l.id === open)
  const roles = byRank(team.roles).sort((a, b) => (b.id === BASE) - (a.id === BASE))
  if (layer && all?.[layer.id])
    return (
      <div class="role">
        <div class="pair"><button type="button" class="link" onClick={() => setOpen(null)}>{t('back')}</button><b>{layer.name || t('unnamed')}</b></div>
        <p class="muted">{t('layerAccessHint')}</p>
        <Wrong>{error}</Wrong>
        <ul class="people">
          {roles.map((r) => <OneRole key={r.id} {...{ team, base, layer, act }} role={r} set={all[layer.id][r.id] ?? {}} general={all[layer.id][BASE] ?? {}} onSaved={load} />)}
        </ul>
      </div>
    )
  return (
    <>
      <p class="muted">{t('layerAccessIs')}</p>
      <Wrong>{error}</Wrong>
      {!all && !error && <p class="muted">{t('loading')}</p>}
      {all && layers.length === 0 && <p class="muted">{t('noLayers')}</p>}
      <ul class="people">
        {all && layers.map((l) => {
          const set = roles.filter((r) => has(all[l.id]?.[r.id]))
          return (
            <li key={l.id} class="pair">
              <b>{l.name || t('unnamed')}</b>
              <span class="muted small">{set.length ? set.map(roleName).join(t('comma')) : t('asElsewhere')}</span>
              <button class="link" aria-label={`${l.name}: ${t('open')}`} onClick={() => setOpen(l.id)}>{t('open')}</button>
            </li>
          )
        })}
      </ul>
    </>
  )
}

// The ways a layer is most often shut, chosen in one go.
const USUAL = [
  ['asElsewhere', {}],
  ['onlyLook', { edit_rows: 'none', delete_rows: 'none' }],
  ['onlyTheirOwn', { view_rows: 'own', edit_rows: 'own', delete_rows: 'own' }],
  ['hidesLayer', { view_layer: false }],
]

function OneRole({ team, base, layer, role, set, act, onSaved }) {
  const [draft, setDraft] = useState(null)
  // As it was when it was opened: what comes in meanwhile shows on the page, not in what is being written.
  const [from, setFrom] = useState(null)
  const { busy, error, run, say } = useRun()
  // Nothing above what one has oneself may be put there, or left there when the whole is written again.
  const may = mayOverride(team, role, set)
  const save = async (e) => {
    e.preventDefault()
    await run(async () => {
      // It is written as a whole: what someone else set meanwhile is not written over unseen.
      const now = (await api('GET', `${base}/layers/${layer.id}/overrides`)).data?.[role.id] ?? {}
      if (!same(now, from)) {
        await onSaved()
        setDraft(null)
        return say(t('overrideStale'))
      }
      await act('PUT', `/layers/${layer.id}/overrides/${role.id}`, draft)
      await onSaved()
      setDraft(null)
    })
  }
  const change = (perm, level) => {
    const { [perm]: _, ...rest } = draft
    setDraft(level === undefined ? rest : { ...rest, [perm]: level })
  }
  return (
    <li>
      <p class="pair">
        <b>{roleName(role)}</b>
        {!draft && may && <button class="link" aria-label={`${roleName(role)}: ${t('change')}`} onClick={() => { say(''); setFrom(set); setDraft(set) }}>{t('change')}</button>}
      </p>
      {!draft && (has(set) ? <ul class="set">{Object.keys(PER_LAYER).filter((p) => p in set).map((p) => <li key={p}>{p === 'view_layer' ? levelName(p, set[p]) : t('setAs', { what: t(`perm_${p}`), how: levelName(p, set[p]) })}</li>)}</ul>
        : <p class="muted small">{t('asElsewhere')}</p>)}
      {draft && (
        <form class="giving" onSubmit={save}>
          {role.id === BASE && <p class="muted small">{t('everyoneBinds')}</p>}
          <div class="chips" role="group" aria-label={t('usual')}>
            {USUAL.map(([word, to]) => <button type="button" key={word} class={`chip${same(draft, to) ? ' on' : ''}`} aria-pressed={same(draft, to)} disabled={!mayOverride(team, role, to)} onClick={() => setDraft(to)}>{t(word)}</button>)}
          </div>
          {Object.entries(PER_LAYER).map(([perm, levels]) => (
            // Of a layer nobody of them sees, the rest does not matter.
            <label class="pair perm" key={perm}><span>{t(perm === 'view_layer' ? 'perm_view_layer' : `perm_${perm}`)}</span>
              <select value={String(draft[perm])} disabled={busy || (perm !== 'view_layer' && draft.view_layer === false)} onChange={(e) => change(perm, e.currentTarget.value === 'undefined' ? undefined : levels.find((l) => String(l) === e.currentTarget.value))}>
                <option value="undefined">{t('asElsewhere')}</option>
                {levels.map((l) => <option key={String(l)} value={String(l)} disabled={!mayOverride(team, role, { [perm]: l })}>{levelName(perm, l)}</option>)}
              </select>
            </label>
          ))}
          {(draft.view_layer === false || draft.view_rows === 'own' || ['none', 'own'].includes(draft.keep_rows)) && <p class="warn small">{t('narrowerWarning')}</p>}
          <div class="actions">
            <button disabled={busy || same(draft, from)}>{t('save')}</button>
            <button type="button" class="link" onClick={() => setDraft(null)}>{t('cancel')}</button>
          </div>
        </form>
      )}
      <Wrong>{error}</Wrong>
    </li>
  )
}
