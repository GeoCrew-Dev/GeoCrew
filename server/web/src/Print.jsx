import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'preact/hooks'
import * as maplibregl from 'maplibre-gl'
import { Drawing } from './drawing.js'
import { t } from './i18n.js'
import { useModal } from './modal.js'
import { coloursOf, Legend, Swatch } from './Legend.jsx'
import { lengthIn, wayTo } from './measure.js'
import { barFor, dms, PAPERS, PX, SCALES, scaleFor, zoomFor } from './paper.js'
import { drawable } from './places.js'
import { timeText } from './rows.js'
import { mayTake, taken } from './take.js'

const MARGIN = 10
const HEAD = 14
const FOOT = 8
const SIDE = 52

// The map on a sheet of paper, to be printed by the browser. [view] is what the map on the page shows, { centre, bounds };
// [rows] those drawn of each layer. Only what a member may take away goes on paper (take.js).
export function Print({ title, me, who, access, layers, styles, rows, visible, view, onClose }) {
  const page = useModal()
  const [paper, setPaper] = useState('A4')
  const [lying, setLying] = useState(true)
  const [name, setName] = useState(title)
  const [scale, setScale] = useState(null)
  const [seen, setSeen] = useState(null)
  const [tight, setTight] = useState(false)
  const [w, h] = lying ? PAPERS[paper] : [...PAPERS[paper]].reverse()
  const [mapW, mapH] = [w - 2 * MARGIN - SIDE - 3, h - 2 * MARGIN - HEAD - FOOT]
  const { centre, bounds: [west, south, east, north] } = view
  const usual = scaleFor({ width: wayTo([west, centre[1]], [east, centre[1]]).metres, height: wayTo([centre[0], south], [centre[0], north]).metres }, mapW, mapH)
  const at = scale ?? usual
  const shown = useMemo(() => layers.filter((l) => drawable(l) && visible[l.id] !== false), [layers, visible])
  const allowed = useMemo(() => Object.fromEntries(shown.map((l) => [l.id, taken(access, l.id, rows[l.id], me)])), [shown, access])
  const left = shown.filter((l) => mayTake(access, l.id) !== 'all' && rows[l.id].length > allowed[l.id].length)
  const any = shown.some((l) => allowed[l.id].length)
  const box = useRef(null)
  const sheet = useRef(null)
  const holder = useRef(null)
  const legend = useRef(null)

  useEffect(() => {
    setSeen(null)
    const map = new maplibregl.Map({
      container: box.current, interactive: false, attributionControl: false, pixelRatio: 2, fadeDuration: 0,
      // What is drawn must still be there when the browser prints it.
      canvasContextAttributes: { preserveDrawingBuffer: true },
      style: { version: 8, sources: {}, layers: [{ id: 'bg', type: 'background', paint: { 'background-color': '#ffffff' } }] },
      center: centre, zoom: zoomFor(at, centre[1]), maxZoom: 24,
    })
    box.current.map = map
    map.on('load', () => {
      const drawing = new Drawing(map)
      drawing.update(shown, styles, allowed, {})
      map.once('idle', () => {
        const there = new Set()
        for (const l of shown) if (map.queryRenderedFeatures({ layers: drawing.layersOf(l.id) }).length) there.add(l.id)
        const b = map.getBounds()
        setSeen({ layers: there, corners: [b.getWest(), b.getSouth(), b.getEast(), b.getNorth()] })
      })
    })
    return () => map.remove()
  }, [paper, lying, at, allowed])

  // The sheet is as large as the paper; on the page it is made small enough to be seen whole.
  useLayoutEffect(() => {
    const see = () => {
      const room = holder.current
      const small = Math.min(1, (room.clientWidth - 24) / (w * PX), (room.clientHeight - 24) / (h * PX))
      sheet.current.style.setProperty('--small', small)
      sheet.current.parentElement.style.width = `${w * PX * small}px`
      sheet.current.parentElement.style.height = `${h * PX * small}px`
    }
    see()
    const watch = new ResizeObserver(see)
    watch.observe(holder.current)
    return () => watch.disconnect()
  }, [w, h])

  // A long legend in smaller letters, down to what can still be read.
  useLayoutEffect(() => {
    const el = legend.current
    if (!el || !seen) return
    let size = 9
    do el.style.fontSize = `${size}pt`
    while (el.scrollHeight > el.clientHeight + 1 && (size -= 0.5) >= 6)
    setTight(el.scrollHeight > el.clientHeight + 1)
  }, [seen, w, h])

  useEffect(() => {
    const leave = (e) => e.key === 'Escape' && onClose()
    document.addEventListener('keydown', leave)
    document.documentElement.classList.add('printing')
    return () => {
      document.removeEventListener('keydown', leave)
      document.documentElement.classList.remove('printing')
    }
  }, [])

  const bar = barFor(at)
  const [cw, cs, ce, cn] = seen?.corners ?? [west, south, east, north]
  const inLegend = shown.filter((l) => seen?.layers.has(l.id))
  return (
    <div class="print" ref={page} role="dialog" aria-modal="true" aria-label={t('print')}>
      <style>{`@page { size: ${w}mm ${h}mm; margin: 0 }`}</style>
      <div class="print-ask">
        <div class="chips" role="group" aria-label={t('paper')}>
          {Object.keys(PAPERS).map((p) => <button key={p} class={`chip${paper === p ? ' on' : ''}`} aria-pressed={paper === p} onClick={() => setPaper(p)}>{p}</button>)}
          <button class={`chip${lying ? ' on' : ''}`} aria-pressed={lying} onClick={() => setLying(true)}>{t('lying')}</button>
          <button class={`chip${lying ? '' : ' on'}`} aria-pressed={!lying} onClick={() => setLying(false)}>{t('standing')}</button>
        </div>
        <label class="pair">{t('scale')}
          <select value={at} onChange={(e) => setScale(Number(e.currentTarget.value))}>{SCALES.map((s) => <option key={s} value={s}>1 : {s.toLocaleString()}</option>)}</select>
        </label>
        <label class="pair">{t('sheetTitle')}<input value={name} maxLength={80} onInput={(e) => setName(e.currentTarget.value)} /></label>
        <span class="actions">
          <button disabled={!seen || !any} onClick={() => window.print()}>{t('print')}</button>
          <button class="link" autoFocus onClick={onClose}>{t('close')}</button>
        </span>
        <p class="muted small">{t('printHint')}</p>
        {!any && <p class="warn small" role="alert">{t(shown.length && left.length ? 'printNotAllowed' : 'printNothing')}</p>}
        {any && left.length > 0 && <p class="warn small" role="alert">{t('printLeftOut', { layers: left.map((l) => l.name || t('unnamed')).join(t('comma')) })}</p>}
        {tight && <p class="warn small" role="alert">{t('legendTight')}</p>}
      </div>
      <div class="print-room" ref={holder}>
        <div class="print-place">
          <div class="sheet" ref={sheet} style={{ width: `${w}mm`, height: `${h}mm`, padding: `${MARGIN}mm`, gridTemplateColumns: `${mapW}mm ${SIDE}mm`, gridTemplateRows: `${HEAD}mm ${mapH}mm ${FOOT}mm` }}>
            <h1>{name}</h1>
            <div class="sheet-map">
              <div ref={box} style={{ width: '100%', height: '100%' }} />
              <i class="nw">{dms(cn)}<br />{dms(cw, true)}</i><i class="ne">{dms(cn)}<br />{dms(ce, true)}</i>
              <i class="sw">{dms(cs)}<br />{dms(cw, true)}</i><i class="se">{dms(cs)}<br />{dms(ce, true)}</i>
            </div>
            <div class="sheet-side">
              <svg viewBox="0 0 20 30" class="north" aria-label={t('north')}><path d="M10 1l6 20-6-4-6 4z" fill="#000" /><text x="10" y="29.5" text-anchor="middle" font-size="8">N</text></svg>
              <div class="legend-box" ref={legend}>
                {inLegend.map((l) => (
                  <div key={l.id}>
                    <p class="pair"><Swatch geometry={l.geometry} shape={styles[l.id].shape} line={styles[l.id].line} stroke={styles[l.id].stroke} colors={coloursOf(styles[l.id])} />{l.name || t('unnamed')}</p>
                    {styles[l.id].mode !== 'single' && <Legend layer={l} style={styles[l.id]} />}
                  </div>
                ))}
              </div>
              <div class="sheet-scale">
                <p>1 : {at.toLocaleString()}</p>
                <div class="bar" style={{ width: `${bar.mm}mm` }}><span>0</span><span>{t(lengthIn(bar.metres).unit, { n: lengthIn(bar.metres).n.toLocaleString() })}</span></div>
              </div>
            </div>
            <p class="sheet-foot">{t('sheetFoot', { who, at: timeText(Date.now()) })}</p>
          </div>
        </div>
      </div>
    </div>
  )
}
