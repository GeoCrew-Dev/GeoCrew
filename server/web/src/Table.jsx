import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'preact/hooks'
import { crsName, drawable, offEarth, placeOf } from './places.js'
import { fileName, geoJsonOf, mayTake, saveAs, tableOf, taken } from './take.js'
import { t } from './i18n.js'
import { arranged, asks, cellText, columnsOf, sortedBy, timeText, valuesOf, widthsOf } from './rows.js'

const ROW = 33
const SPARE = 8 // rows drawn beyond what is seen, above and below

// The table of [layer]: [rows] are those the filter by person and time lets through, out of [total]. Only the rows in
// sight are in the page, so a hundred thousand scroll as ten do. [picks] are the chosen rows' ids; [onPick] hears a new
// choice and the rows to go to on the map, null for staying. What of it may be saved goes by [access] and whose rows they are, [me]. While [onlyThese] is on, the map shows only what the table does ([onShown]).
export function Table({ layer, layers, rows, total, names, picks, access, me, onlyThese, onOnlyThese, onShown, onPick, onOpenRow, onLayer, onClose }) {
  const [search, setSearch] = useState('')
  const [filters, setFilters] = useState({})
  const [sorts, setSorts] = useState([])
  const [asking, setAsking] = useState(null)
  const [saving, setSaving] = useState(false)
  const [top, setTop] = useState(0)
  const [high, setHigh] = useState(300)
  const scroll = useRef(null)
  const anchor = useRef(null)

  // Another layer has other fields: nothing asked of the last one holds.
  useEffect(() => {
    setSearch('')
    setFilters({})
    setSorts([])
    setAsking(null)
    setSaving(false)
    anchor.current = null
    if (scroll.current) scroll.current.scrollTop = scroll.current.scrollLeft = 0
  }, [layer.id])

  const columns = useMemo(() => columnsOf(layer, names, { owner: t('collectedBy'), made: t('collectedAt'), yes: t('yes'), no: t('no') }), [layer, names])
  const shown = useMemo(() => arranged(rows, columns, { search, filters, sorts }), [rows, columns, search, filters, sorts])
  const widths = useMemo(() => widthsOf(rows, columns), [columns, rows.length === 0])
  const narrowed = search.trim() !== '' || Object.values(filters).some(asks)
  useEffect(() => onShown(narrowed ? shown : null), [shown, narrowed])
  useEffect(() => () => onShown(null), [])

  useLayoutEffect(() => {
    const el = scroll.current
    const see = () => setHigh(el.clientHeight)
    see()
    const watch = new ResizeObserver(see)
    watch.observe(el)
    return () => watch.disconnect()
  }, [])

  const chosen = new Set(picks)
  const from = Math.max(0, Math.min(Math.floor(top / ROW), shown.length - Math.ceil(high / ROW)) - SPARE)
  const to = Math.min(shown.length, from + Math.ceil(high / ROW) + 2 * SPARE)

  const show = (i) => {
    const el = scroll.current
    const y = i * ROW
    // Under the head, which stays in place.
    if (y < el.scrollTop) el.scrollTop = y
    else if (y + 2 * ROW > el.scrollTop + el.clientHeight) el.scrollTop = y + 2 * ROW - el.clientHeight
  }

  // Rows chosen elsewhere, on the map or by a tool: the first of them comes into sight. One's own choice stays where it is.
  const mine = useRef(null)
  useEffect(() => {
    if (!picks.length || picks === mine.current) return
    const i = shown.findIndex((r) => r.id === picks[0])
    if (i >= 0) show(i)
  }, [picks, layer.id])

  const pick = (i, e) => {
    const chose = (ids, go) => {
      mine.current = ids
      onPick(ids, go)
    }
    const id = shown[i].id
    if (e.shiftKey && anchor.current !== null) {
      const start = shown.findIndex((r) => r.id === anchor.current)
      if (start >= 0) {
        const run = shown.slice(Math.min(start, i), Math.max(start, i) + 1).map((r) => r.id)
        return chose(run, run)
      }
    }
    anchor.current = id
    if (e.ctrlKey || e.metaKey) return chose(chosen.has(id) ? picks.filter((x) => x !== id) : [...picks, id], null)
    chose([id], [id])
  }

  const keys = (e) => {
    const at = shown.findIndex((r) => r.id === picks[picks.length - 1])
    const page = Math.max(1, Math.floor(high / ROW) - 2)
    const next = { ArrowDown: at + 1, ArrowUp: at < 0 ? 0 : at - 1, PageDown: at + page, PageUp: at - page, Home: 0, End: shown.length - 1 }[e.key]
    if (e.key === 'Enter' && at >= 0) {
      e.preventDefault()
      return onOpenRow(shown[at].id)
    }
    if (next === undefined || !shown.length) return
    e.preventDefault()
    const i = Math.max(0, Math.min(shown.length - 1, next))
    pick(i, {})
    show(i)
  }

  return (
    <section class="table" aria-label={t('table')}>
      <div class="card-head">
        <select value={layer.id} aria-label={t('layers')} onChange={(e) => onLayer(e.currentTarget.value)}>
          {layers.map((l) => (
            <option key={l.id} value={l.id}>{l.name || t('unnamed')}</option>
          ))}
        </select>
        <span class="muted count">{shown.length === total ? t('rows', { n: total }) : t('rowsOf', { n: shown.length, total })}</span>
        <input type="search" value={search} placeholder={t('searchTable')} aria-label={t('searchTable')} onInput={(e) => setSearch(e.currentTarget.value)} />
        {narrowed && (
          <label class="check">
            <input type="checkbox" checked={onlyThese} onChange={(e) => onOnlyThese(e.currentTarget.checked)} />
            {t('onlyTheseOnMap')}
          </label>
        )}
        {(narrowed || sorts.length > 0) && (
          <button class="link" onClick={() => {
            setSearch('')
            setFilters({})
            setSorts([])
          }}>{t('clear')}</button>
        )}
        {picks.length > 1 && <span class="muted">{t('chosen', { n: picks.length })}</span>}
        <button class="link" aria-expanded={saving} onClick={() => setSaving(!saving)}>{t('saveFile')}</button>
        <button class="link close" onClick={onClose}>{t('close')}</button>
      </div>
      {saving && <Save key={layer.id} {...{ layer, access, me, names }} rows={shown} narrowed={shown.length !== total} picks={chosen} onClose={() => setSaving(false)} />}
      <div class="scroll" ref={scroll} tabIndex={0} onKeyDown={keys} onScroll={(e) => setTop(e.currentTarget.scrollTop)}>
        <table aria-rowcount={shown.length + 1} style={{ width: widths.reduce((a, b) => a + b, 0) }}>
          <colgroup>{widths.map((w, i) => <col key={i} style={{ width: w }} />)}</colgroup>
          <thead>
            <tr>
              {columns.map((c) => {
                const at = sorts.findIndex((s) => s.id === c.id)
                const sort = sorts[at]
                return (
                  <th key={c.id} aria-sort={sort ? (sort.down ? 'descending' : 'ascending') : 'none'}>
                    <span class="head">
                      <button class="sort" title={t('sortHint', { name: c.name })} onClick={(e) => setSorts(sortedBy(sorts, c.id, e.shiftKey))}>
                        <span class="cut">{c.name}</span>
                        {sort && <span aria-hidden="true">{sort.down ? '↓' : '↑'}{sorts.length > 1 ? at + 1 : ''}</span>}
                      </button>
                      <button
                        class={asks(filters[c.id]) ? 'ask on' : 'ask'}
                        aria-label={t('filterBy', { name: c.name })}
                        title={t('filterBy', { name: c.name })}
                        aria-expanded={asking?.id === c.id}
                        onClick={(e) => {
                          const box = e.currentTarget.getBoundingClientRect()
                          setAsking(asking?.id === c.id ? null : { id: c.id, x: box.left, y: box.bottom })
                        }}
                      >
                        <svg viewBox="0 0 12 12" width="12" height="12" aria-hidden="true"><path d="M1 2h10L7 7v4L5 9.5V7z" fill="currentColor" /></svg>
                      </button>
                    </span>
                  </th>
                )
              })}
            </tr>
          </thead>
          <tbody>
            {from > 0 && <tr aria-hidden="true" class="gap" style={{ height: from * ROW }}><td colSpan={columns.length} /></tr>}
            {shown.slice(from, to).map((r, n) => (
              <tr key={r.id} aria-rowindex={from + n + 2} aria-selected={chosen.has(r.id)} class={chosen.has(r.id) ? 'picked' : ''} onMouseDown={(e) => e.shiftKey && e.preventDefault()} onClick={(e) => pick(from + n, e)} onDblClick={() => onOpenRow(r.id)}>
                {columns.map((c) => {
                  const text = cellText(c.get(r), c.type)
                  return <td key={c.id} title={text.length > 20 ? text : undefined}>{text}</td>
                })}
              </tr>
            ))}
            {to < shown.length && <tr aria-hidden="true" class="gap" style={{ height: (shown.length - to) * ROW }}><td colSpan={columns.length} /></tr>}
          </tbody>
        </table>
        {shown.length === 0 && <p class="muted nothing">{t(total ? 'nothingFound' : 'noRows')}</p>}
      </div>
      {asking && (
        <ColumnFilter
          key={asking.id}
          column={columns.find((c) => c.id === asking.id)}
          rows={rows}
          at={asking}
          filter={filters[asking.id] ?? {}}
          onChange={(f) => setFilters({ ...filters, [asking.id]: f })}
          onClose={() => setAsking(null)}
        />
      )}
    </section>
  )
}

// What a column is asked for: a number between two, a text with something in it, some of its values, or nothing filled in.
function ColumnFilter({ column, rows, at, filter, onChange, onClose }) {
  const box = useRef(null)
  const values = useMemo(() => (column && column.type !== 'time' ? valuesOf(rows, column) : null), [column, rows])
  useEffect(() => {
    box.current?.querySelector('input')?.focus()
    const away = (e) => {
      if (!box.current?.contains(e.target) && !e.target.closest?.('.ask')) onClose()
    }
    document.addEventListener('pointerdown', away)
    return () => document.removeEventListener('pointerdown', away)
  }, [])
  if (!column) return null
  const number = column.type === 'integer' || column.type === 'real'
  const chosen = new Set(filter.values)
  // Inside the page whatever column was asked for: above its button when there is more room there.
  const style = { left: Math.max(8, Math.min(at.x - 120, innerWidth - 268)) }
  if (at.y > innerHeight / 2) style.bottom = innerHeight - at.y + 28
  else style.top = at.y + 4
  return (
    <div class="ask-box" ref={box} style={style} role="dialog" aria-label={t('filterBy', { name: column.name })} onKeyDown={(e) => e.key === 'Escape' && onClose()}>
      <strong>{t('filterBy', { name: column.name })}</strong>
      {number && !filter.empty && (
        <div class="pair">
          <input type="number" step="any" placeholder={t('atLeast')} aria-label={t('atLeast')} value={filter.min ?? ''} onInput={(e) => onChange({ ...filter, min: e.currentTarget.value })} />
          –
          <input type="number" step="any" placeholder={t('atMost')} aria-label={t('atMost')} value={filter.max ?? ''} onInput={(e) => onChange({ ...filter, max: e.currentTarget.value })} />
        </div>
      )}
      {!number && !filter.empty && <input type="text" placeholder={t('contains')} aria-label={t('contains')} value={filter.text ?? ''} onInput={(e) => onChange({ ...filter, text: e.currentTarget.value })} />}
      {!number && !filter.empty && values?.length > 0 && (
        <div class="values">
          {values.map(([text, n]) => (
            <label class="check" key={text}>
              <input
                type="checkbox"
                checked={chosen.has(text)}
                onChange={(e) => {
                  if (e.currentTarget.checked) chosen.add(text)
                  else chosen.delete(text)
                  onChange({ ...filter, values: [...chosen] })
                }}
              />
              <span class="cut">{text}</span>
              <span class="muted">{n}</span>
            </label>
          ))}
        </div>
      )}
      <label class="check">
        <input type="checkbox" checked={!!filter.empty} onChange={(e) => onChange({ ...filter, empty: e.currentTarget.checked })} />
        {t('onlyEmpty')}
      </label>
      <div class="pair end">
        {asks(filter) && <button class="link" onClick={() => onChange({})}>{t('clear')}</button>}
        <button class="link" onClick={onClose}>{t('done')}</button>
      </div>
    </div>
  )
}

// Saving what the table shows, or the rows chosen in it, as a file: what this member may take away (protocol v1 4.9).
function Save({ layer, access, me, names, rows, narrowed, picks, onClose }) {
  const some = rows.filter((r) => picks.has(r.id))
  const [only, setOnly] = useState(false)
  const level = mayTake(access, layer.id)
  const asked = only && some.length ? some : rows
  const mine = taken(access, layer.id, asked, me)
  const words = { owner: t('collectedBy'), made: t('collectedAt'), lon: t('longitude'), lat: t('latitude'), height: t('height'), yes: t('yes'), no: t('no') }
  if (level === 'none') return <div class="saving"><p class="warn small">{t(access?.permissions?.export_data ? 'takeNoneKept' : 'takeNone')}</p><button class="link" onClick={onClose}>{t('close')}</button></div>
  const save = (kind) => {
    const how = { placeOf, words, names, timeText }
    if (kind === 'csv') saveAs(tableOf(layer, mine, how), 'text/csv;charset=utf-8', fileName(layer.name, 'csv'))
    else saveAs(geoJsonOf(layer, mine, how), 'application/geo+json', fileName(layer.name, 'geojson'))
  }
  const map = drawable(layer)
  const lost = offEarth(layer, mine)
  return (
    <div class="saving">
      {some.length > 0 && some.length < rows.length && <label class="check"><input type="checkbox" checked={only} onChange={(e) => setOnly(e.currentTarget.checked)} />{t('onlyChosen', { n: some.length })}</label>}
      <button disabled={!mine.length} onClick={() => save('csv')}>{t('saveAsCsv')}</button>
      <button disabled={!mine.length || !map} onClick={() => save('geojson')}>{t('saveAsGeoJson')}</button>
      <button class="link" onClick={onClose}>{t('close')}</button>
      <p class="muted small">{t('willSave', { n: mine.length })}{narrowed && !only ? ` ${t('savesShown')}` : ''} {layer.geometry === 'None' ? '' : /^Point$/.test(layer.geometry) ? '' : `${t('csvNoShapes')} `}{layer.geometry === 'None' ? '' : map ? t('geoJsonIs') : t('geoJsonNot', { crs: crsName(layer.crs) })}</p>
      {lost > 0 && <p class="warn small">{t('savedLost', { n: lost })}</p>}
      {mine.length < asked.length && <p class="warn small">{t('takeOwn', { n: asked.length - mine.length })}</p>}
    </div>
  )
}
