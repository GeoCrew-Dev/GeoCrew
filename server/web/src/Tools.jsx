import { useMemo, useState } from 'preact/hooks'
import { t } from './i18n.js'
import { areaIn, crosses, lengthIn, pathLength, ringArea, wayTo } from './measure.js'
import { MOST, within } from './near.js'
import { HEAT } from './overlays.js'
import { drawable, placeOf } from './places.js'

export const TOOLS = ['measureLength', 'measureArea', 'reach', 'heat', 'print']
const COMPASS = ['north', 'northEast', 'east', 'southEast', 'south', 'southWest', 'west', 'northWest']
const NUMBERS = new Set(['integer', 'real'])

const said = ({ n, unit }) => t(unit, { n: n.toLocaleString() })

// Measuring, what lies near what, how thick points lie, and printing, beside the map. [tool] is what is being done, as the
// page keeps it: { kind, points } for measuring, { kind, … } with what the map is to show for the others.
export function Tools({ tool, onTool, layers, rows, picks, team, onFound, onPrint, onClose }) {
  const points = layers.filter((l) => drawable(l) && /Point$/.test(l.geometry))
  return (
    <section class="chat tools" aria-label={t('tools')}>
      <div class="card-head">
        <strong>{t('tools')}</strong>
        <button class="link" onClick={onClose}>{t('close')}</button>
      </div>
      <div class="talk">
        <div class="chips" role="group" aria-label={t('tools')}>
          {TOOLS.map((k) => <button key={k} class={`chip${tool?.kind === k ? ' on' : ''}`} aria-pressed={tool?.kind === k} onClick={() => (k === 'print' ? onPrint() : onTool(tool?.kind === k ? null : { kind: k, points: [] }))}>{t(k)}</button>)}
        </div>
        {!tool && <p class="muted">{t('toolsHint')}</p>}
        {(tool?.kind === 'measureLength' || tool?.kind === 'measureArea') && <Measure tool={tool} onTool={onTool} />}
        {tool?.kind === 'reach' && <Near {...{ tool, onTool, rows, picks, team, onFound }} layers={layers.filter(drawable)} />}
        {tool?.kind === 'heat' && <Heat {...{ tool, onTool, rows }} layers={points} />}
      </div>
    </section>
  )
}

function Measure({ tool, onTool }) {
  const { points, kind, done } = tool
  const area = kind === 'measureArea'
  const crossed = area && points.length > 3 && crosses(points)
  const last = points.length > 1 ? wayTo(points.at(-2), points.at(-1)) : null
  return (
    <>
      {!done && <p class="muted small">{t(area ? 'pickArea' : 'pickLine')} {t('measureEnd')}</p>}
      <div aria-live="polite">
        {!area && points.length > 1 && <p class="measured"><b>{said(lengthIn(pathLength(points)))}</b></p>}
        {crossed && <p class="warn">{t('areaCrossed')}</p>}
        {area && points.length > 2 && !crossed && <p class="measured">{areaIn(ringArea(points)).map((a, i) => (i ? <span class="muted"> {said(a)}</span> : <b>{said(a)}</b>))}</p>}
        {area && points.length > 2 && <p class="muted">{t('allRound', { length: said(lengthIn(pathLength([...points, points[0]]))) })}</p>}
        {last && <p class="muted">{t('lastLeg', { length: said(lengthIn(last.metres)), way: t(COMPASS[Math.round(last.bearing / 45) % 8]), degrees: Math.round(last.bearing) % 360 })}</p>}
      </div>
      {points.length > 0 && (
        <div class="actions">
          <button class="link" onClick={() => onTool({ ...tool, points: points.slice(0, -1), done: false })}>{t('undoPoint')}</button>
          <button class="link" onClick={() => onTool({ kind, points: [] })}>{t('measureAgain')}</button>
          {done && <button class="link" onClick={() => onTool({ ...tool, done: false })}>{t('measureOn')}</button>}
        </div>
      )}
      <p class="muted small">{t('measureHow')}</p>
    </>
  )
}

function Near({ tool, onTool, layers, rows, picks, team, onFound }) {
  const { from = picks.length ? 'picks' : '', metres = '', found } = tool
  const [error, setError] = useState('')
  const placed = (l, list) => list.map((r) => ({ id: r.id, geometry: placeOf(l, r) })).filter((r) => r.geometry)
  const set = (what) => { setError(''); onTool({ ...tool, from, metres, found: undefined, shown: undefined, ...what }) }
  const look = (e) => {
    e.preventDefault()
    const far = Number(metres)
    if (!from) return setError(t('nearNoFrom'))
    if (!(far > 0 && far <= MOST) || String(metres).trim() === '') return setError(t('nearWrong', { n: MOST / 1000 }))
    const source = from === 'picks'
      ? picks.flatMap((id) => { const r = team.rows[id]; const l = r && !r.deleted && team.layers[r.layer]; return l && drawable(l) ? placed(l, [r]) : [] })
      : placed(layers.find((l) => l.id === from), rows[from])
    if (!source.length) return setError(t('nearNothing'))
    // Those looked from are not looked for: a layer's own rows only when single ones of it were chosen.
    const mine = new Set(source.map((s) => s.id))
    const lists = layers.filter((l) => l.id !== from).map((l) => ({ id: l.id, ids: within(source, placed(l, rows[l.id]).filter((r) => !mine.has(r.id)), far) }))
    onTool({ ...tool, from, metres, found: lists.filter((l) => l.ids.length), shown: { geometries: source.map((s) => s.geometry), metres: far } })
  }
  return (
    <form class="giving" onSubmit={look}>
      <label>{t('nearFrom')}
        <select value={from} onChange={(e) => set({ from: e.currentTarget.value })}>
          <option value="">{t('choose')}</option>
          {picks.length > 0 && <option value="picks">{t('nearPicks', { n: picks.length })}</option>}
          {layers.map((l) => <option key={l.id} value={l.id}>{t('nearLayer', { layer: l.name || t('unnamed'), n: rows[l.id].length })}</option>)}
        </select>
      </label>
      <label>{t('nearMetres')}<input inputMode="decimal" value={metres} onInput={(e) => set({ metres: e.currentTarget.value })} /></label>
      <p class="muted small">{t('nearHint')}</p>
      {error && <p class="warn small" role="alert">{error}</p>}
      <div class="actions"><button>{t('nearLook')}</button></div>
      {found && (
        <div role="status">
          <p>{found.length ? t('nearFound', { n: metres }) : t('nearNone', { n: metres })}</p>
          <ul class="set">
            {found.map((f) => <li key={f.id} class="pair"><span class="cut">{layers.find((l) => l.id === f.id)?.name || t('unnamed')}</span><span class="muted">{t('rows', { n: f.ids.length })}</span><button type="button" class="link" onClick={() => onFound(f.id, f.ids)}>{t('nearShow')}</button></li>)}
          </ul>
        </div>
      )}
    </form>
  )
}

// A round number of metres to begin with: a dozen across where nine in ten of the points are, as one at 0°, 0° is a slip.
function usualReach(points) {
  const [xs, ys] = [0, 1].map((i) => points.map((p) => p.at[i]).sort((a, b) => a - b))
  const [from, to] = [Math.floor(points.length * 0.05), Math.ceil(points.length * 0.95) - 1]
  const span = wayTo([xs[from], ys[from]], [xs[to], ys[to]]).metres / 12
  const size = 10 ** Math.floor(Math.log10(Math.max(10, span)))
  return Math.min(100e3, [1, 2, 5, 10].map((n) => n * size).find((n) => n >= span) ?? size)
}

function Heat({ tool, onTool, layers, rows }) {
  const { layer: id = '', field = '' } = tool
  const layer = layers.find((l) => l.id === id)
  // The points and what each weighs: all the same, or as much as a number, the largest one hundredth of them alike.
  const pointsOf = (l, by) => {
    const all = rows[l.id].flatMap((r) => {
      const g = placeOf(l, r)
      const v = by ? r.fields[by] : 1
      return g && typeof v === 'number' && v > 0 ? (g.type === 'Point' ? [g.coordinates] : g.coordinates).map((at) => ({ at: at.slice(0, 2), weight: v })) : []
    })
    const top = all.map((p) => p.weight).sort((a, b) => a - b)[Math.floor(all.length * 0.99)] || 1
    return all.map((p) => ({ ...p, weight: Math.min(1, p.weight / top) }))
  }
  const points = useMemo(() => (layer ? pointsOf(layer, field) : []), [layer, field, layer && rows[layer.id]])
  const without = layer ? rows[layer.id].filter((r) => placeOf(layer, r)).length - points.length : 0
  const choose = (l, by) => {
    const got = l ? pointsOf(l, by) : []
    onTool({ kind: 'heat', layer: l?.id ?? '', field: by, shown: got.length ? { points: got, metres: usualReach(got) } : undefined })
  }
  return (
    <div class="giving">
      <label>{t('heatLayer')}
        <select value={id} onChange={(e) => choose(layers.find((l) => l.id === e.currentTarget.value), '')}>
          <option value="">{t('choose')}</option>
          {layers.map((l) => <option key={l.id} value={l.id}>{l.name || t('unnamed')}</option>)}
        </select>
      </label>
      {layer && (
        <label>{t('heatBy')}
          <select value={field} onChange={(e) => choose(layer, e.currentTarget.value)}>
            <option value="">{t('heatCount')}</option>
            {layer.fields.filter((f) => NUMBERS.has(f.type)).map((f) => <option key={f.id} value={f.id}>{f.name}</option>)}
          </select>
        </label>
      )}
      {tool.shown && (
        <>
          <label>{t('heatReach', { length: said(lengthIn(tool.shown.metres)) })}
            <input type="range" min={0} max={100} value={Math.round(100 * (Math.log10(tool.shown.metres) - 1) / 4)} onInput={(e) => onTool({ ...tool, shown: { points, metres: nice(10 ** (1 + (4 * Number(e.currentTarget.value)) / 100)) } })} />
          </label>
          <p class="heat-key"><span>{t('few')}</span><span class="ramp" style={{ background: `linear-gradient(to right, ${HEAT.join(', ')})` }} /><span>{t('many')}</span></p>
        </>
      )}
      {layer && !points.length && <p class="warn small" role="alert">{t('heatNothing')}</p>}
      {field && without > 0 && <p class="muted small">{t('heatWithout', { n: without })}</p>}
      <p class="muted small">{t('heatHint')}</p>
    </div>
  )
}

const nice = (n) => Number(n.toPrecision(2))
