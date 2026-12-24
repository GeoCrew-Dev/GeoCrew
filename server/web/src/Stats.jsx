import { useEffect, useMemo, useRef, useState } from 'preact/hooks'
import { api } from './api.js'
import { Bars, colourOf, Columns, MOST_COLOURS } from './Charts.jsx'
import { whyNot } from './Chat.jsx'
import { LANG, t } from './i18n.js'
import { takesAllSeen } from './take.js'
import { columnsOver, csvOf, inOrder, rangeOf, stacked, sumBy, valueKey } from './stats.js'

const RANGES = [['7', 'week'], ['30', 'month30'], ['all', 'allDays']]
// Counting the whole team again is work for the server: while things keep coming in, not more often than this.
const AGAIN = 30e3

const locale = LANG === 'en' ? 'en' : 'zh-CN'
const utc = (day, how) => new Date(`${day}T00:00:00Z`).toLocaleDateString(locale, { timeZone: 'UTC', ...how })
const dayText = (day) => utc(day, { month: 'numeric', day: 'numeric' })
const km = (metres) => (metres / 1000).toLocaleString(locale, { minimumFractionDigits: 1, maximumFractionDigits: 1 })
// A line of forty metres is no 0.0 kilometres.
const far = (metres) => (metres > 0 && metres < 1000 ? { n: Math.max(1, Math.round(metres)).toLocaleString(locale), unit: t('metresWord') } : { n: km(metres), unit: t('kmWord') })
const farText = (metres) => (metres > 0 && metres < 1000 ? t('metresLong', { n: far(metres).n }) : t('kmLong', { n: km(metres) }))
const count = (n) => n.toLocaleString(locale)
const today = () => new Date(Date.now() - new Date().getTimezoneOffset() * 60e3).toISOString().slice(0, 10)

// What the team collected (protocol v1 16), over the map: by day, by person, by layer or by the values of one of a layer's
// fields, and how far the lines go. [stamp] changes when rows come in. [layers] are those there are, [styles] by id.
export function Stats({ ws, names, access, layers, styles, stamp, onClose }) {
  const [days, setDays] = useState('7')
  const [layer, setLayer] = useState('')
  const [field, setField] = useState('')
  const [got, setGot] = useState(null)
  const [error, setError] = useState('')
  const asked = useRef({ key: '', at: 0, turn: 0 })

  const own = typeof days === 'object'
  const range = rangeOf(days, today())
  const reversed = !!range.from && !!range.to && range.from > range.to
  const chosen = layers.find((l) => l.id === layer)
  const query = new URLSearchParams({ tz: Intl.DateTimeFormat().resolvedOptions().timeZone || '+00:00', ...(range.from && { from: range.from }), ...(range.to && { to: range.to }), ...(chosen && { layer }), ...(chosen && field && { field }) }).toString()
  useEffect(() => {
    if (reversed) return
    const { key, at } = asked.current
    const wait = key === query ? Math.max(0, at + AGAIN - Date.now()) : 0
    const timer = setTimeout(() => {
      const turn = asked.current.turn + 1
      asked.current = { key: query, at: Date.now(), turn }
      api('GET', `/api/v1/workspaces/${ws}/stats?${query}`).then(({ data }) => {
        // Only the last thing asked for counts, whichever answer comes first.
        if (asked.current.turn !== turn) return
        setGot({ ...data, query })
        setError('')
      }, (e) => asked.current.turn === turn && setError(e.status === undefined ? t('statsOffline') : whyNot(e)))
    }, wait)
    return () => clearTimeout(timer)
  }, [query, stamp])

  const cells = got?.cells ?? []
  const nameOf = (id) => names[id] ?? t('leftTeam')
  // The colour is the person's, whatever is being counted: by their place among the members, those who left after.
  const members = useMemo(() => inOrder(cells, Object.keys(names), MOST_COLOURS), [names, got])
  const over = useMemo(() => {
    if (!cells.length) return { unit: 'day', columns: [] }
    const { unit, columns } = columnsOver(range.from ?? cells[0].day, range.to ?? cells.at(-1).day)
    return { unit, columns: stacked(cells, columns, members, MOST_COLOURS) }
  }, [got, members])
  const people = useMemo(() => sumBy(cells, (c) => c.member), [got])
  const total = [...people.values()].reduce((s, p) => ({ rows: s.rows + p.rows, metres: p.metres === null ? s.metres : (s.metres ?? 0) + p.metres }), { rows: 0, metres: null })
  const byField = got?.values !== undefined
  const parts = useMemo(() => sumBy(cells, byField ? valueKey : (c) => c.layer), [got])
  const layerName = (id) => layers.find((l) => l.id === id)?.name || t('unnamed')
  const fieldName = chosen?.fields.find((f) => f.id === field)?.name ?? ''
  const valueName = (key) => {
    if (key === 'none') return t('emptyValue')
    if (key === 'other') return t('otherOf', { n: got.values - 50 })
    const v = JSON.parse(key)
    return typeof v === 'boolean' ? t(v ? 'yes' : 'no') : String(v)
  }
  const columnName = (c) => (over.unit === 'month' ? utc(c.from, { year: '2-digit', month: 'numeric' }) : dayText(c.from))
  const spanName = (c) => (c.from === c.to ? utc(c.from, { month: 'long', day: 'numeric', weekday: 'short' }) : `${dayText(c.from)} – ${dayText(c.to)}`)
  const ranked = (sums, text, value = (s) => s.rows, shown = (s) => count(s.rows)) =>
    [...sums].filter(([, s]) => value(s) > 0).sort((a, b) => value(b[1]) - value(a[1])).map(([key, s]) => ({ key, text: text(key), value: value(s), shown: shown(s), title: `${text(key)}: ${shown(s)}` }))
  const more = (n) => t('showAll', { n })

  // By the values of a field, the file has what is in the rows: only for who may take all they see (protocol v1 4.9, as 18.3).
  const barred = byField && !takesAllSeen(access, layer)
  const save = () => {
    const head = [t('dayWord'), t('collectedBy'), t('layerWord'), ...(byField ? [fieldName] : []), t('rowsWord'), t('kmWord')]
    const file = csvOf([head, ...cells.map((c) => [c.day, nameOf(c.member), layerName(c.layer), ...(byField ? [c.other || c.value === null ? valueName(valueKey(c)) : typeof c.value === 'number' ? c.value : valueName(valueKey(c))] : []), c.rows, c.metres === undefined ? null : Number((c.metres / 1000).toFixed(4))])])
    const a = document.createElement('a')
    a.href = URL.createObjectURL(new Blob([file], { type: 'text/csv;charset=utf-8' }))
    a.download = `${t('stats')}${chosen ? `-${chosen.name}` : ''}-${cells[0]?.day ?? today()}-${cells.at(-1)?.day ?? today()}.csv`.replace(/[\\/:*?"<>|\n]/g, '_')
    a.click()
    setTimeout(() => URL.revokeObjectURL(a.href), 1000)
  }

  return (
    <section class="stats" aria-label={t('stats')}>
      <div class="card-head">
        <strong>{t('stats')}</strong>
        <button class="link" disabled={!cells.length || reversed || barred} onClick={save}>{t('saveCsv')}</button>
        <button class="link" onClick={onClose}>{t('close')}</button>
      </div>
      <div class="stats-ask">
        <div class="chips" role="group" aria-label={t('byTime')}>
          {RANGES.map(([k, word]) => <button key={k} class={`chip${days === k ? ' on' : ''}`} aria-pressed={days === k} onClick={() => setDays(k)}>{t(word)}</button>)}
          <button class={`chip${own ? ' on' : ''}`} aria-pressed={own} onClick={() => setDays(own ? days : { first: range.from ?? '', last: range.to ?? '' })}>{t('ownDays')}</button>
        </div>
        {own && (
          <div class="pair">
            <input type="date" aria-label={t('firstDay')} value={days.first} max={days.last || undefined} onInput={(e) => setDays({ ...days, first: e.currentTarget.value })} />
            –
            <input type="date" aria-label={t('lastDay')} value={days.last} min={days.first || undefined} onInput={(e) => setDays({ ...days, last: e.currentTarget.value })} />
          </div>
        )}
        <select aria-label={t('layerWord')} value={layer} onChange={(e) => {
          const id = e.currentTarget.value
          setLayer(id)
          // What the layer is coloured by is most likely what it is to be counted by; it shows, and can be changed.
          setField(styles[id]?.field?.id ?? '')
        }}>
          <option value="">{t('allLayers')}</option>
          {layers.map((l) => <option key={l.id} value={l.id}>{l.name || t('unnamed')}</option>)}
        </select>
        {chosen && (
          <select aria-label={t('countBy')} value={field} onChange={(e) => setField(e.currentTarget.value)}>
            <option value="">{t('notDivided')}</option>
            {chosen.fields.filter((f) => f.type !== 'json').map((f) => <option key={f.id} value={f.id}>{t('dividedBy', { field: f.name })}</option>)}
          </select>
        )}
      </div>
      {error && <p class="warn" role="alert">{error}</p>}
      {barred && cells.length > 0 && <p class="muted small">{t('statsNotSaved')}</p>}
      {!got && !error && <p class="muted">{t('loading')}</p>}
      {reversed && <p class="warn" role="alert">{t('daysReversed')}</p>}
      {!reversed && got && cells.length === 0 && <p class="muted">{t('nothingThen')}</p>}
      {got?.unmeasured > 0 && <p class="warn small">{t('notMeasured', { n: got.unmeasured })}</p>}
      {!reversed && cells.length > 0 && (
        <div class={`stats-body${got.query === query ? '' : ' old'}`}>
          <ul class="tiles">
            <li><b>{count(total.rows)}</b> {t('rowsWord')}</li>
            {total.metres !== null && <li><b>{far(total.metres).n}</b> {far(total.metres).unit}</li>}
            <li><b>{count(people.size)}</b> {t('peopleWord')}</li>
            <li><b>{count(new Set(cells.map((c) => c.day)).size)}</b> {t('daysWord')}</li>
          </ul>
          <figure class="wide">
            <figcaption>{t({ day: 'perDay', week: 'perWeek', month: 'perMonth' }[over.unit])}</figcaption>
            <ul class="keys">
              {members.slice(0, MOST_COLOURS).map((m, i) => people.has(m) && <li key={m}><span class="key" style={{ background: colourOf(i) }} />{nameOf(m)}</li>)}
              {members.length > MOST_COLOURS && <li><span class="key" style={{ background: colourOf(MOST_COLOURS) }} />{t('otherPeople')}</li>}
            </ul>
            <Columns name={t('perDay')} columns={over.columns} label={columnName} about={(c) => ({
              title: `${spanName(c)} · ${t('rows', { n: c.total })}`,
              lines: c.parts.map((v, i) => ({ colour: colourOf(i), text: i < MOST_COLOURS ? nameOf(members[i]) : t('otherPeople'), value: count(v), n: v })).filter((l) => l.n).reverse(),
            })} />
          </figure>
          <figure>
            <figcaption>{t('perPerson')}</figcaption>
            <Bars bars={ranked(people, nameOf)} more={more} />
          </figure>
          <figure>
            <figcaption>{byField ? t('perValue', { field: fieldName }) : t('perLayer')}</figcaption>
            <Bars bars={ranked(parts, byField ? valueName : layerName)} more={more} />
          </figure>
          {total.metres !== null && (
            <figure>
              <figcaption>{t('kmPerPerson')}</figcaption>
              <Bars bars={ranked(people, nameOf, (s) => s.metres ?? 0, (s) => farText(s.metres))} more={more} />
            </figure>
          )}
          {total.metres !== null && !byField && !chosen && (
            <figure>
              <figcaption>{t('kmPerLayer')}</figcaption>
              <Bars bars={ranked(parts, layerName, (s) => s.metres ?? 0, (s) => farText(s.metres))} more={more} />
            </figure>
          )}
          <figure class="wide">
            <figcaption>{t('perPersonAndDay')}</figcaption>
            <div class="scroll" tabIndex={0} role="group" aria-label={t('perPersonAndDay')}>
              <table>
                <thead>
                  <tr><th scope="col">{t('collectedBy')}</th>{over.columns.map((c) => <th key={c.key} scope="col" title={spanName(c)}>{columnName(c)}</th>)}<th scope="col">{t('sumWord')}</th></tr>
                </thead>
                <tbody>
                  <PersonRows cells={cells} columns={over.columns} members={members.filter((m) => people.has(m))} nameOf={nameOf} />
                </tbody>
              </table>
            </div>
          </figure>
        </div>
      )}
    </section>
  )
}

// Everyone, each on a line of their own: those the chart draws together too.
function PersonRows({ cells, columns, members, nameOf }) {
  const all = useMemo(() => stacked(cells, columns, members, members.length), [cells, columns, members.join()])
  const line = (key, text, values) => <tr key={key}><th scope="row">{text}</th>{values.map((v, i) => <td key={i}>{v ? count(v) : ''}</td>)}<td><b>{count(values.reduce((a, b) => a + b, 0))}</b></td></tr>
  return (
    <>
      {members.map((m, k) => line(m, nameOf(m), all.map((c) => c.parts[k])))}
      {members.length > 1 && line('sum', t('sumWord'), all.map((c) => c.total))}
    </>
  )
}
