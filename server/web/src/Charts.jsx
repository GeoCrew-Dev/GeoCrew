import { useEffect, useLayoutEffect, useRef, useState } from 'preact/hooks'
import { stepsOf } from './stats.js'

// Bars and columns of counts, drawn as SVG at the size they are shown. What a mark stands for shows beside it when it is
// pointed at or reached with the keyboard; everything a mark says is in the table under the charts too.

// How many colours tell people apart; those after are drawn in grey, together. The colours are in style.css (--series-1…):
// this order keeps each apart from its neighbour for the colour-blind too, in light and in dark.
export const MOST_COLOURS = 7
export const colourOf = (i) => (i < MOST_COLOURS ? `var(--series-${i + 1})` : 'var(--series-other)')

function useWidth() {
  const ref = useRef(null)
  const [width, setWidth] = useState(0)
  useLayoutEffect(() => {
    const see = () => setWidth(ref.current.clientWidth)
    see()
    const watch = new ResizeObserver(see)
    watch.observe(ref.current)
    return () => watch.disconnect()
  }, [])
  return [ref, width]
}

const HIGH = 200
const BOTTOM = 24
const TOP = 18

// Columns side by side, each of [parts] on top of one another in the colours of their places. [columns]: { key, parts, total };
// [label] says a column's name on the axis, [about] what shows beside it: { title, lines: [{ colour, text, value }] }.
export function Columns({ name, columns, label, about }) {
  const [box, width] = useWidth()
  const [at, setAt] = useState(null)
  useEffect(() => setAt(null), [columns])
  const steps = stepsOf(Math.max(0, ...columns.map((c) => c.total)))
  const top = steps.at(-1)
  const left = 12 + 8 * String(top.toLocaleString()).length
  const slot = Math.max(0, width - left - 4) / Math.max(1, columns.length)
  const bar = Math.min(24, Math.max(1, slot - Math.min(6, slot * 0.25)))
  const y = (v) => TOP + (HIGH - TOP) * (1 - v / top)
  // As many names as fit, evenly.
  const every = Math.max(1, Math.ceil(46 / Math.max(1, slot)))
  const keys = (e) => {
    const step = { ArrowRight: 1, ArrowLeft: -1, Home: -columns.length, End: columns.length }[e.key]
    if (!step || !columns.length) return
    e.preventDefault()
    setAt((i) => Math.min(columns.length - 1, Math.max(0, i === null ? (step > 0 ? 0 : columns.length - 1) : i + step)))
  }
  const shown = at !== null && columns[at] ? about(columns[at]) : null
  return (
    <div class="chart" ref={box} tabIndex={0} role="group" aria-label={name} onKeyDown={keys} onBlur={() => setAt(null)} onPointerLeave={() => setAt(null)}>
      <svg width={width} height={HIGH + BOTTOM} aria-hidden="true" onPointerMove={(e) => {
        const i = Math.floor((e.clientX - box.current.getBoundingClientRect().left - left) / slot)
        setAt(i >= 0 && i < columns.length ? i : null)
      }}>
        {steps.map((v) => (
          <g key={v}>
            <line x1={left} x2={width} y1={y(v)} y2={y(v)} class={v ? 'grid' : 'base'} />
            <text x={left - 6} y={y(v) + 4} text-anchor="end">{v.toLocaleString()}</text>
          </g>
        ))}
        {columns.map((c, i) => {
          const x = left + slot * i + (slot - bar) / 2
          let sum = 0
          const last = c.parts.findLastIndex((v) => v > 0)
          return (
            <g key={c.key} class={at === i ? 'at' : ''}>
              {at === i && <rect x={left + slot * i} y={TOP} width={slot} height={HIGH - TOP} class="under" />}
              {c.parts.map((v, k) => {
                if (!v) return null
                const [low, high] = [y(sum), y(sum + v)]
                sum += v
                // Two pixels of the ground between one and the next, where there is room for them.
                const h = Math.max(1, low - high - (k === last ? 0 : Math.min(2, (low - high) / 3)))
                return <path key={k} d={k === last ? rounded(x, low - h, bar, h) : `M${x} ${low}v${-h}h${bar}v${h}z`} style={{ fill: colourOf(k) }} />
              })}
              {i % every === 0 && <text x={left + slot * (i + 0.5)} y={HIGH + 16} text-anchor="middle">{label(c)}</text>}
            </g>
          )
        })}
      </svg>
      {shown && <Tip {...shown} x={left + slot * (at + 0.5)} width={width} />}
      <p class="read" role="status">{shown && `${shown.title} ${shown.lines.map((l) => `${l.text} ${l.value}`).join(', ')}`}</p>
    </div>
  )
}

// A column's top with its corners rounded.
function rounded(x, y, w, h) {
  const r = Math.min(4, h, w / 2)
  return `M${x} ${y + h}V${y + r}q0 ${-r} ${r} ${-r}h${w - 2 * r}q${r} 0 ${r} ${r}V${y + h}z`
}

function Tip({ title, lines, x, width }) {
  return (
    <div class="tip" style={x < width / 2 ? { left: `${x + 14}px` } : { right: `${width - x + 14}px` }}>
      <strong>{title}</strong>
      {lines.map((l, i) => (
        <p key={i}>{l.colour && <span class="key" style={{ background: l.colour }} />}<b>{l.value}</b> {l.text}</p>
      ))}
    </div>
  )
}

// Bars under one another, each with its name before it and its value after. [bars]: { key, text, value, shown, title };
// no more than [most] at first, the rest asked for with [more].
export function Bars({ bars, most = 12, more }) {
  const [all, setAll] = useState(false)
  const top = Math.max(0, ...bars.map((b) => b.value))
  const list = all ? bars : bars.slice(0, most)
  return (
    <>
      <ul class="bars">
        {list.map((b) => (
          <li key={b.key} title={b.title}>
            <span class="cut">{b.text}</span>
            <span class="track"><span style={{ width: `${top ? (100 * b.value) / top : 0}%` }} /></span>
            <span class="value">{b.shown}</span>
          </li>
        ))}
      </ul>
      {list.length < bars.length && <button class="link" onClick={() => setAll(true)}>{more(bars.length)}</button>}
    </>
  )
}
