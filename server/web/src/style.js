// How a layer is drawn (ADR 0006), read from the style the phones share, as the phone reads it (StyleDialog.kt, styleOf):
// one colour, by the values of a field, by ranges of a number, or by rules. Pure. test/style.test.js runs the cases of
// protocol/testdata/styles/looks.json, which the phone's tests read too.
import { MARKS } from './marks.js'
import { condition, text as textIn } from './sql.js'

// The colours of layers without a style of their own, by the order they were made (LayerColors.kt).
export const PALETTE = ['#e53935', '#1e88e5', '#43a047', '#fb8c00', '#8e24aa', '#00897b', '#6d4c41', '#d81b60']

const NUMBER_TYPES = new Set(['integer', 'real'])
const NAME_FIELDS = [['点名', 'Name'], ['名称', 'Name'], ['点号', 'Number']]
const DIP_DIRECTION = new Set(['倾向', 'dip direction', 'dipdirection', 'dip_direction', 'dipdir', 'dip dir'])
const DIP = new Set(['倾角', 'dip', 'dip angle', 'dip_angle', 'dipangle'])

// The shapes a layer's points can have: the corners of a point of size 1, x to the right and y down (PointShape.kt). Each
// covers about as much as the circle of its size.
const UP = 1.4
const REACH = 1.3
const HALF = 0.45
export const SHAPES = {
  circle: [],
  square: [[-0.89, -0.89], [0.89, -0.89], [0.89, 0.89], [-0.89, 0.89]],
  triangle: [[0, -UP], [(UP * Math.sqrt(3)) / 2, UP / 2], [(-UP * Math.sqrt(3)) / 2, UP / 2]],
  diamond: [[0, -1.25], [1.25, 0], [0, 1.25], [-1.25, 0]],
  cross: [
    [-HALF, -REACH], [HALF, -REACH], [HALF, -HALF], [REACH, -HALF], [REACH, HALF], [HALF, HALF],
    [HALF, REACH], [-HALF, REACH], [-HALF, HALF], [-REACH, HALF], [-REACH, -HALF], [-HALF, -HALF],
  ],
}

// How a line or an area's edge runs: strokes and gaps in turn, in widths of the line (Look.kt); none for an unbroken one.
export const DASHES = { solid: [], dash: [4, 2], dot: [1, 1.5], dash_dot: [5, 2, 1, 2] }

// How far right of its place a point of [shape] and size 1 reaches: where its label starts.
export const rightOf = (shape) => (SHAPES[shape].length ? Math.max(...SHAPES[shape].map(([x]) => x)) : 1)

// #rrggbb or #rrggbbaa, in small letters and without an alpha that says opaque; null for anything else.
function colourOf(v) {
  if (typeof v !== 'string' || !/^#([0-9a-f]{6}|[0-9a-f]{8})$/i.test(v)) return null
  const c = v.toLowerCase()
  return c.length === 9 && c.endsWith('ff') ? c.slice(0, 7) : c
}

function numberOf(v) {
  const n = typeof v === 'number' ? v : typeof v === 'string' && v.trim() !== '' ? Number(v) : NaN
  return Number.isFinite(n) ? n : null
}

const scaleOf = (v) => {
  const n = numberOf(v)
  return n !== null && n >= 0.25 && n <= 4 ? n : 1
}

// A value as a style's classes and a label have it.
function textOf(v) {
  if (v === null || v === undefined) return null
  return typeof v === 'object' ? JSON.stringify(v) : String(v)
}

// What a class, a range or a rule says of its own look; null where it is as the layer.
function partOf(o) {
  const within = (v, least, most) => (typeof v === 'number' && v >= least && v <= most ? v : null)
  return {
    size: within(o?.size, 1, 30),
    width: within(o?.width, 0.5, 20),
    shape: typeof o?.shape === 'string' && Object.hasOwn(SHAPES, o.shape) ? o.shape : null,
    line: typeof o?.line === 'string' && Object.hasOwn(DASHES, o.line) ? o.line : null,
    stroke: colourOf(o?.stroke),
    // What fills an area, by its id, and what stands along a line (marks.js): 'none' is none though the layer has one.
    pattern: textOf(o?.pattern)?.trim() || null,
    mark: o?.mark === 'none' || Object.hasOwn(MARKS, o?.mark ?? '') ? o.mark : null,
    markLeft: typeof o?.mark_left === 'boolean' ? o.mark_left : null,
  }
}
const own = (v) => (v === 'none' ? null : v)

const zoomOf = (v) => Math.min(22, Math.max(0, Math.trunc(numberOf(v) ?? 0)))

// The style of [layer], the [made]th made in its team (0 first): { color, size, width, fill, shape, zoom, mode, label… }.
export function styleOf(layer, made) {
  const s = layer.style && typeof layer.style === 'object' && !Array.isArray(layer.style) ? layer.style : {}
  const color = colourOf(s.color) ?? PALETTE[made % PALETTE.length]
  const whole = partOf(s)
  const fieldNamed = (name) => layer.fields.find((f) => f.name === name)
  const style = {
    color,
    size: numberOf(s.size) ?? 6,
    width: numberOf(s.width) ?? 3,
    fill: numberOf(s.fill) ?? 0.25,
    shape: Object.hasOwn(SHAPES, s.shape) ? s.shape : 'circle',
    zoom: zoomOf(s.zoom),
    label: labelField(s.label, layer.fields),
    labelSize: numberOf(s.label_size) ?? 13,
    labelColor: colourOf(s.label_color) ?? '#ffffff',
    // Round letters: null for the usual, dark round light ones and light round dark ones.
    labelHalo: colourOf(s.label_halo),
    labelOffset: offsetOf(s.label_offset),
    line: whole.line ?? 'solid',
    // Round points and areas: null for the usual, white round a point and its own colour round an area.
    stroke: colourOf(s.stroke),
    pattern: own(whole.pattern),
    mark: own(whole.mark),
    markLeft: whole.markLeft ?? false,
    labelZoom: [0, 11, 14].findLast((z) => z <= zoomOf(s.label_zoom)),
    attitude: s.attitude === true ? attitudeFields(layer.fields) : null,
    mode: 'single',
    classes: [],
  }
  if (typeof s.label_expr === 'string' && s.label_expr.trim() !== '') {
    try {
      style.labelText = textIn(s.label_expr, layer.fields)
    } catch (e) {
      // Labelled by its field then, as on a phone that cannot use it either; the layer list says so.
      style.labelWhy = e.why ?? 'broken'
      style.labelWhat = e.what ?? ''
    }
  }
  const by = textOf(s.field)
  if (by !== null) {
    style.field = fieldNamed(by) ?? null
    style.fieldName = by
    if (Array.isArray(s.ranges)) {
      style.mode = 'graduated'
      style.classes = s.ranges.flatMap((r) => {
        const [from, to, c] = [numberOf(r?.from), numberOf(r?.to), colourOf(r?.color)]
        return from === null || to === null || c === null ? [] : [{ from, to, color: c, scale: 1, ...partOf(r) }]
      })
    } else {
      style.mode = 'categorized'
      style.classes = (Array.isArray(s.classes) ? s.classes : []).flatMap((c) => {
        const [value, shown] = [textOf(c?.value), colourOf(c?.color)]
        return value === null || shown === null ? [] : [{ value, color: shown, scale: scaleOf(c.scale), ...partOf(c) }]
      })
    }
  } else if (Array.isArray(s.rules) && s.rules.length) {
    style.mode = 'rules'
    style.classes = s.rules.map((r) => {
      const rule = { where: textOf(r?.where) ?? '', color: colourOf(r?.color) ?? color, scale: scaleOf(r?.scale), ...partOf(r), name: textOf(r?.name)?.trim() || null }
      try {
        rule.holds = condition(rule.where, layer.fields)
      } catch (e) {
        // Skipped, as on the phone; the layer list says which and why.
        rule.why = e.why ?? 'broken'
        rule.what = e.what ?? ''
      }
      return rule
    })
  }
  style.classOf = classOf(style)
  return style
}

// Which of the style's classes a row goes by, given its values by field id: its place, or null for the rest.
function classOf(style) {
  const { mode, field, classes } = style
  if (mode === 'rules') {
    return (values) => {
      const i = classes.findIndex((r) => r.holds?.(values))
      return i < 0 ? null : i
    }
  }
  if (!field) return () => null
  if (mode === 'categorized') {
    const places = new Map()
    const key = NUMBER_TYPES.has(field.type) ? (v) => String(numberOf(v) ?? v) : field.type === 'boolean' ? (v) => ({ 1: 'true', 0: 'false' })[v] ?? String(v) : textOf
    classes.forEach((c, i) => places.has(key(c.value)) || places.set(key(c.value), i))
    return (values) => {
      const v = values[field.id]
      return v === null || v === undefined ? null : (places.get(key(v)) ?? null)
    }
  }
  return (values) => {
    const v = numberOf(values[field.id])
    if (v === null) return null
    const i = classes.findIndex((r, n) => v >= r.from && (v < r.to || (n === classes.length - 1 && v <= r.to)))
    return i < 0 ? null : i
  }
}

// How a row in class [place] of [style] is drawn (classOf): its colour, a point's size and shape, a line's width and kind,
// what is round it, what fills an area and what stands along a line, on its left with markLeft. What its class does not
// say is the layer's; a size of its own wins over an older scale.
export function lookOf(style, place) {
  const c = place === null ? null : style.classes[place]
  const scale = c?.scale ?? 1
  return {
    color: c?.color ?? style.color,
    size: c?.size ?? style.size * scale,
    width: c?.width ?? style.width * scale,
    shape: c?.shape ?? style.shape,
    line: c?.line ?? style.line,
    stroke: c?.stroke ?? style.stroke,
    pattern: own(c?.pattern ?? style.pattern),
    mark: own(c?.mark ?? style.mark),
    markLeft: c?.markLeft ?? style.markLeft,
  }
}

// What a row is labelled with: what the style works out, or else the field it names.
export const labelOf = (style, values) => labelText(style.labelText ? style.labelText(values) : style.label ? values[style.label.id] : null)

// How far labels are moved, to the right and down, 60 at most each way.
function offsetOf(v) {
  if (!Array.isArray(v) || v.length !== 2 || !v.every((n) => typeof n === 'number' && Number.isFinite(n))) return [0, 0]
  return v.map((n) => Math.min(60, Math.max(-60, n)))
}

// A colour as MapLibre and CSS take it.
export function css(color) {
  if (color.length === 7) return color
  const [r, g, b, a] = [1, 3, 5, 7].map((i) => parseInt(color.slice(i, i + 2), 16))
  return `rgba(${r}, ${g}, ${b}, ${(a / 255).toFixed(3)})`
}

// The field that labels a layer's rows: [label] when the style names one, none for '', else the one that names them.
function labelField(label, fields) {
  if (typeof label === 'string') return label === '' ? null : (fields.find((f) => f.name === label) ?? null)
  for (const names of NAME_FIELDS) {
    const f = fields.find((x) => names.includes(x.name))
    if (f) return f
  }
  return null
}

// What a label shows of a value: its first line with something in it, 40 characters at most; null for nothing.
export function labelText(v) {
  const line = (textOf(v) ?? '').split(/\r\n|\r|\n/).map((l) => l.trim()).find((l) => l !== '')
  if (line === undefined) return null
  const chars = [...line]
  return chars.length > 40 ? chars.slice(0, 39).join('').trimEnd() + '…' : line
}

// The halo round letters in [color]: dark round light ones, light round dark ones.
export function haloOf(color) {
  const [r, g, b] = [1, 3, 5].map((i) => parseInt(color.slice(i, i + 2), 16))
  return 0.299 * r + 0.587 * g + 0.114 * b < 128 ? '#ffffff' : '#000000'
}

function attitudeFields(fields) {
  const find = (names) => fields.find((f) => NUMBER_TYPES.has(f.type) && names.has(f.name.trim().toLowerCase()))
  const direction = find(DIP_DIRECTION)
  const dip = find(DIP)
  return direction && dip ? { direction, dip } : null
}

// The whole degrees a row's attitude symbol shows, { direction, dip }; a level bed has no direction, and its symbol is a
// cross. null without a dip, or without a direction for a bed that is not level.
export function attitudeOf(style, values) {
  if (!style.attitude) return null
  const direction = numberOf(values[style.attitude.direction.id])
  const dip = numberOf(values[style.attitude.dip.id])
  if (dip === null) return null
  const angle = Math.min(90, Math.max(0, Math.round(dip)))
  if (angle === 0) return { direction: null, dip: 0 }
  if (direction === null) return null
  return { direction: Math.round(((direction % 360) + 360) % 360) % 360, dip: angle }
}

// A range's bound as people read it: six digits at most, never with an exponent.
export function boundText(v) {
  const s = String(Number(v.toPrecision(6)))
  return s.includes('e') ? Number(s).toLocaleString('en-US', { useGrouping: false, maximumSignificantDigits: 6 }) : s
}

const NAME = '"((?:[^"]|"")+)"'
const TEXT = "'((?:[^']|'')*)'"
const NUMBER = '(-?\\d+(?:\\.\\d+)?)'
const name = (s) => s.replaceAll('""', '"')
const text = (s) => s.replaceAll("''", "'")
// The conditions the phone's editor writes (Filters.kt), and what they say: [field, how, value].
const WRITTEN = [
  [new RegExp(`^\\(${NAME} IS NULL OR "\\1" <> (?:${TEXT}|${NUMBER})\\)`), (m) => [name(m[1]), 'not', m[2] === undefined ? m[3] : text(m[2])]],
  [new RegExp(`^\\(${NAME} IS NULL OR trim\\("\\1"\\) = ''\\)`), (m) => [name(m[1]), 'empty', '']],
  [new RegExp(`^${NAME} LIKE '%((?:[^']|'')*)%' ESCAPE '\\\\'`), (m) => [name(m[1]), 'contains', text(m[2]).replace(/\\(.)/g, '$1')]],
  [new RegExp(`^\\(CAST\\(trim\\(${NAME}\\) AS REAL\\) = trim\\("\\1"\\) AND CAST\\(trim\\("\\1"\\) AS REAL\\) ([<>]) ${NUMBER}\\)`), (m) => [name(m[1]), m[2], m[3]]],
  [new RegExp(`^${NAME} (=|<|>) (?:${TEXT}|${NUMBER})`), (m) => [name(m[1]), m[2], m[3] === undefined ? m[4] : text(m[3])]],
]

// Reads back what the phone's editor wrote: { conditions, all }; null for a condition written by hand.
export function writtenBy(where) {
  let rest = where.trim()
  const conditions = []
  let all = null
  for (;;) {
    const found = WRITTEN.map(([re, make]) => [re.exec(rest), make]).find(([m]) => m)
    if (!found) return null
    conditions.push(found[1](found[0]))
    rest = rest.slice(found[0][0].length)
    if (!rest) return { conditions, all: all ?? true }
    const and = rest.startsWith(' AND ')
    if ((!and && !rest.startsWith(' OR ')) || (all !== null && all !== and)) return null
    all = and
    rest = rest.slice(and ? 5 : 4)
  }
}
