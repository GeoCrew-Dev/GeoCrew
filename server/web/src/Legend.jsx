import { t } from './i18n.js'
import { boundText, css, SHAPES, writtenBy } from './style.js'

const POINT = /^(Multi)?Point$/
const LINE = /LineString$/

// A layer's look in small, as the phone's layer list has it: a point of its shape, a stroke or a patch, in its colours
// side by side.
export function Swatch({ geometry, shape = 'circle', colors }) {
  const n = colors.length
  const bands = colors.map((c, i) => <rect key={i} x={-10 + (20 * i) / n} y={-10} width={20 / n} height={20} fill={css(c)} />)
  const clip = `swatch-${geometry}-${shape}`
  const corners = SHAPES[shape].map(([x, y]) => `${x * 5.5},${y * 5.5}`).join(' ')
  const outline = LINE.test(geometry) ? (
    <rect x={-10} y={-2} width={20} height={4} rx={2} />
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
      <g clip-path={`url(#${clip})`}>{bands}</g>
    </svg>
  )
}

// The colours a layer's swatch shows: its classes' first few, or its own.
export function coloursOf(style) {
  return style.classes.length ? style.classes.slice(0, 4).map((c) => c.color) : [style.color]
}

// What each colour of a layer means, for one drawn by values, ranges or rules, and what of it cannot be used.
export function Legend({ layer, style }) {
  const row = (key, color, text, more) => (
    <li key={key}>
      <Swatch geometry={layer.geometry} shape={style.shape} colors={[color]} />
      <span class="what">{text}{more && <span class="muted small">{more}</span>}</span>
    </li>
  )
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
