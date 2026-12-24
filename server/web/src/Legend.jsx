import { useId } from 'preact/hooks'
import { t } from './i18n.js'
import { MARKS, marksAlong } from './marks.js'
import { PATTERN_LINE, ROCKS, tileOf } from './rocks.js'
import { boundText, css, DASHES, lookOf, SHAPES, writtenBy } from './style.js'

const POINT = /^(Multi)?Point$/
const LINE = /LineString$/

// A layer's look in small, as the phone's layer list has it: a point of its shape, a stroke or a patch, in its colours
// side by side, a stroke in its kind of line, and what is round it where that is not the usual; an area's pattern over a
// paler patch, a line with what stands along it. [look] is as lookOf has it.
export function Swatch({ geometry, look, colors }) {
  const { shape, line, stroke, pattern, mark, markLeft } = look
  if (LINE.test(geometry) && mark) return <MarkedLine {...{ mark, markLeft, colors }} />
  const rock = !LINE.test(geometry) && !POINT.test(geometry) && Object.hasOwn(ROCKS, pattern ?? '') ? ROCKS[pattern] : null
  const n = colors.length
  const bands = colors.map((c, i) => <rect key={i} x={-10 + (20 * i) / n} y={-10} width={20 / n} height={20} fill={css(c)} />)
  // Its own for each: a page being printed hides the others, and what is cut by a hidden outline is not cut at all.
  const clip = `swatch-${useId()}`
  const corners = SHAPES[shape].map(([x, y]) => `${x * 5.5},${y * 5.5}`).join(' ')
  const outline = LINE.test(geometry) ? (
    DASHES[line].length ? <path d={strokesOf(line)} /> : <rect x={-10} y={-2} width={20} height={4} rx={2} />
  ) : !POINT.test(geometry) ? (
    <rect x={-8} y={-8} width={16} height={16} rx={3} />
  ) : corners ? (
    <polygon points={corners} />
  ) : (
    <circle r={5.5} />
  )
  return (
    <svg class="swatch" viewBox="-10 -10 20 20" aria-hidden="true">
      <clipPath id={clip}>{outline}</clipPath>
      <g clip-path={`url(#${clip})`}>{rock ? <g opacity={0.3}>{bands}</g> : bands}{rock && <Filled rock={rock} color={css(ink(stroke, look.color))} />}</g>
      {rock && !stroke && <g fill="none" stroke={css(look.color)} stroke-width={1.5}>{outline}</g>}
      {stroke && !LINE.test(geometry) && <g fill="none" stroke={css(stroke)} stroke-width={1.5} stroke-dasharray={DASHES[line].length && !POINT.test(geometry) ? DASHES[line].map((n) => n * 1.5).join(' ') : undefined}>{outline}</g>}
    </svg>
  )
}

// The colour a pattern is drawn in: the edge's, where there is one to see.
const ink = (stroke, color) => (stroke && !(stroke.length === 9 && stroke.endsWith('00')) ? stroke : color)

// A rock's pattern over a swatch, a little smaller than on the map.
const SMALL = 4.4
function Filled({ rock, color }) {
  const [wide, high] = [rock.width * SMALL, rock.height * SMALL]
  const tiles = []
  for (let x = -10; x < 10; x += wide) for (let y = -10; y < 10; y += high) tiles.push([x, y])
  return (
    <g fill="none" stroke={color} stroke-width={PATTERN_LINE * 1.3} stroke-linecap="round" stroke-linejoin="round">
      {tiles.map(([x, y]) => (
        <g key={`${x} ${y}`} transform={`translate(${x} ${y}) scale(${SMALL})`}>
          {tileOf(rock).map(([{ line, dot, ring, patch }, dx, dy], i) => (dot ?? ring
            ? <circle key={i} cx={(dot ?? ring)[0] + dx} cy={(dot ?? ring)[1] + dy} r={(dot ?? ring)[2]} {...(dot ? { fill: color, stroke: 'none' } : {})} />
            : <path key={i} d={path((line ?? patch).map(([p, q]) => [p + dx, q + dy]))} {...(patch ? { fill: color, stroke: 'none' } : {})} />))}
        </g>
      ))}
    </g>
  )
}

const path = (points) => `M${points.map((p) => p.join(' ')).join('L')}`

// A line across a swatch with two of its marks, closer together than on the map, or one of the long arrows.
function MarkedLine({ mark, markLeft, colors }) {
  const color = css(colors[0])
  const high = MARKS[mark].every > 5 ? 4 : 10 / MARKS[mark].every
  return (
    <svg class="swatch" viewBox="-10 -10 20 20" aria-hidden="true">
      <g fill="none" stroke={color} stroke-width={1.3} stroke-linecap="round" stroke-linejoin="round">
        <path d="M-10 0H10" />
        {marksAlong(mark, [[-10, 0], [10, 0]], high, markLeft).map(({ ring, filled }, i) => <path key={i} d={path(ring) + (filled ? 'z' : '')} {...(filled ? { fill: color, stroke: 'none' } : {})} />)}
      </g>
    </svg>
  )
}

// A broken line's strokes across a swatch, as the outline of what shows.
function strokesOf(line) {
  let d = ''
  for (let x = -10, i = 0; x < 10; i++) {
    const n = DASHES[line][i % DASHES[line].length] * 2
    if (i % 2 === 0) d += `M${x} -1.5H${Math.min(10, x + n)}V1.5H${x}z`
    x += n
  }
  return d
}

// The colours a layer's swatch shows: its classes' first few, or its own.
export function coloursOf(style) {
  return style.classes.length ? style.classes.slice(0, 4).map((c) => c.color) : [style.color]
}

// What each colour of a layer means, for one drawn by values, ranges or rules, and what of it cannot be used.
export function Legend({ layer, style }) {
  const row = (key, color, text, more) => {
    return (
      <li key={key}>
        <Swatch geometry={layer.geometry} look={lookOf(style, key === 'other' ? null : key)} colors={[color]} />
        <span class="what">{text}{more && <span class="muted small">{more}</span>}</span>
      </li>
    )
  }
  return (
    <ul class="legend">
      {style.mode !== 'rules' && <li class="muted small">{t(style.field ? 'colouredBy' : 'colourFieldGone', { field: style.fieldName })}</li>}
      {style.classes.map((c, i) => {
        if (style.mode === 'graduated') return row(i, c.color, t('range', { from: boundText(c.from), to: boundText(c.to) }))
        if (style.mode === 'categorized') return row(i, c.color, c.value === '' ? t('emptyValue') : c.value)
        const problem = c.why === 'web' ? t('ruleNotHere', { what: c.what }) : c.why ? t('ruleBroken') : null
        return row(i, c.color, c.name ?? conditionText(c.where), problem)
      })}
      {row('other', style.color, t('otherValues'))}
    </ul>
  )
}

const HOW = { '=': 'is', '>': 'more', '<': 'less', not: 'isNot', contains: 'contains', empty: 'isEmpty' }

// A rule's condition in words, where the phone's editor wrote it; as it is where someone wrote it by hand.
export function conditionText(where) {
  const written = writtenBy(where)
  if (!written) return where
  return written.conditions.map(([field, how, value]) => [field, t(HOW[how]), value].filter((x) => x !== '').join(' ')).join(` ${t(written.all ? 'and' : 'or')} `)
}
