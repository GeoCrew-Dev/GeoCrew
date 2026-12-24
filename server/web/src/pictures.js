// The pictures points are drawn with when circles will not do: shapes and attitude symbols, drawn as the phone draws them
// (PointShape.kt, MapLabels.kt) the first time the map asks for one; and what repeats over an area or along a line: a rock's
// pattern, a fault's teeth (StylePatterns.kt). A picture's name says all there is to draw.
import { MARKS, markHeight, marksAlong } from './marks.js'
import { PATTERN_LINE, ROCKS, tileOf } from './rocks.js'
import { css, SHAPES } from './style.js'

// The white rim round a point.
export const RIM = 2
const STRIKE = 11
const TICK = 6
const LEVEL = 8

export const shapeName = (shape, size, color, stroke) => `shape|${shape}|${size}|${color}|${stroke ?? '#ffffff'}`
export const attitudeName = ({ direction, dip }, color) => `attitude|${direction ?? 'level'}|${dip}|${color}`
// The pattern of a row that looks like [look], in the colour of the area's edge; null for none, or for one not known here.
export const patternName = ({ pattern, stroke, color }) => (Object.hasOwn(ROCKS, pattern ?? '') ? `pattern|${pattern}|${seen(stroke) ? stroke : color}` : null)
// The marks along a line that looks like [look], and how wide the line is that carries them.
export const marksName = ({ mark, markLeft, width, color }) => (mark ? `marks|${mark}|${markLeft ? 'left' : 'right'}|${width}|${color}` : null)
export const marksWidth = (width) => 2.3 * markHeight(width)
const seen = (color) => color && !(color.length === 9 && color.endsWith('00'))

// The picture [name] asks for, for a screen of [ratio] dots to a pixel, as Map.addImage takes it; null for another name.
export function pictureOf(name, ratio) {
  const [kind, a, b, color, stroke] = name.split('|')
  if (kind === 'shape' && SHAPES[a]) return drawShape(SHAPES[a], Number(b), css(color), css(stroke), ratio)
  if (kind === 'attitude') return a === 'level' ? drawLevel(css(color), ratio) : drawAttitude(Number(a), Number(b), css(color), ratio)
  if (kind === 'pattern' && ROCKS[a]) return drawPattern(ROCKS[a], css(b), ratio)
  if (kind === 'marks' && MARKS[a]) return drawMarks(a, b === 'left', Number(color), css(stroke), ratio)
  return null
}

// Pixels to a millimetre, as the phone counts them: 160 to the inch.
export const PER_MM = 160 / 25.4

// One tile of a rock's pattern, whole dots each way so that tiles join without a seam.
function drawPattern(rock, color, ratio) {
  const canvas = document.createElement('canvas')
  canvas.width = Math.max(2, Math.round(rock.width * PER_MM * ratio))
  canvas.height = Math.max(2, Math.round(rock.height * PER_MM * ratio))
  const pen = canvas.getContext('2d')
  pen.scale(canvas.width / rock.width, canvas.height / rock.height)
  pen.fillStyle = pen.strokeStyle = color
  pen.lineWidth = PATTERN_LINE
  pen.lineCap = pen.lineJoin = 'round'
  for (const [{ line, dot, ring, patch }, dx, dy] of tileOf(rock)) {
    pen.beginPath()
    for (const [x, y] of line ?? patch ?? []) pen.lineTo(x + dx, y + dy)
    if (dot ?? ring) pen.arc((dot ?? ring)[0] + dx, (dot ?? ring)[1] + dy, (dot ?? ring)[2], 0, 2 * Math.PI)
    if (dot ?? patch) pen.fill()
    else pen.stroke()
  }
  return { image: pen.getImageData(0, 0, canvas.width, canvas.height), options: { pixelRatio: ratio } }
}

// One round of the marks along a line [width] wide that goes to the right, on a strip as high as they reach to both sides.
function drawMarks(mark, left, width, color, ratio) {
  const high = markHeight(width)
  const canvas = document.createElement('canvas')
  canvas.width = Math.max(2, Math.round(MARKS[mark].every * high * ratio))
  canvas.height = Math.max(2, Math.round(marksWidth(width) * ratio))
  const pen = canvas.getContext('2d')
  // MapLibre lays a picture's top on the right of its line: upside down for one that goes to the picture's right.
  pen.setTransform(ratio, 0, 0, -ratio, 0, canvas.height)
  const middle = canvas.height / ratio / 2
  pen.fillStyle = pen.strokeStyle = color
  pen.lineWidth = Math.min(high * 0.3, Math.max(high * 0.12, width * 0.6))
  pen.lineCap = pen.lineJoin = 'round'
  for (const { ring, filled } of marksAlong(mark, [[0, middle], [canvas.width / ratio, middle]], high, left)) {
    pen.beginPath()
    for (const [x, y] of ring) pen.lineTo(x, y)
    if (filled) pen.fill()
    else pen.stroke()
  }
  return { image: pen.getImageData(0, 0, canvas.width, canvas.height), options: { pixelRatio: ratio } }
}

// A square of [side] pixels with its middle at 0, 0.
function sheet(side, ratio, draw) {
  const canvas = document.createElement('canvas')
  canvas.width = canvas.height = 2 * Math.ceil((side * ratio) / 2)
  const pen = canvas.getContext('2d')
  pen.translate(canvas.width / 2, canvas.height / 2)
  pen.scale(ratio, ratio)
  draw(pen)
  return { image: pen.getImageData(0, 0, canvas.width, canvas.height), options: { pixelRatio: ratio } }
}

export function trace(pen, corners, size) {
  pen.beginPath()
  if (!corners.length) pen.arc(0, 0, size, 0, 2 * Math.PI)
  corners.forEach(([x, y], i) => (i ? pen.lineTo(x * size, y * size) : pen.moveTo(x * size, y * size)))
  pen.closePath()
}

function drawShape(corners, size, color, stroke, ratio) {
  const reach = Math.max(1, ...corners.flat().map(Math.abs)) * size + RIM + 1
  return sheet(2 * reach, ratio, (pen) => {
    trace(pen, corners, size)
    pen.lineJoin = 'round'
    pen.lineWidth = 2 * RIM
    pen.strokeStyle = stroke
    pen.stroke()
    // A see-through colour shows the map, not the inner half of the rim.
    pen.globalCompositeOperation = 'destination-out'
    pen.fill()
    pen.globalCompositeOperation = 'source-over'
    pen.fillStyle = color
    pen.fill()
  })
}

function strokes(pen, color, lines) {
  pen.lineCap = 'round'
  for (const [width, ink] of [[4, '#ffffff'], [2, color]]) {
    pen.lineWidth = width
    pen.strokeStyle = ink
    pen.beginPath()
    for (const [x1, y1, x2, y2] of lines) {
      pen.moveTo(x1, y1)
      pen.lineTo(x2, y2)
    }
    pen.stroke()
  }
}

const drawLevel = (color, ratio) => sheet(2 * (LEVEL + 3), ratio, (pen) => strokes(pen, color, [[0, -LEVEL, 0, LEVEL], [-LEVEL, 0, LEVEL, 0]]))

// A line along the strike, a tick toward the dip and the dip angle beyond it; north is up.
function drawAttitude(direction, dip, color, ratio) {
  const r = (direction * Math.PI) / 180
  const [dx, dy] = [Math.sin(r), -Math.cos(r)]
  const height = 13
  const width = String(dip).length * 6.5
  const off = TICK + 2 + Math.hypot(width, height) / 2
  const reach = Math.max(STRIKE, off + Math.hypot(width, height) / 2) + 3
  return sheet(2 * reach, ratio, (pen) => {
    strokes(pen, color, [[-dy * STRIKE, dx * STRIKE, dy * STRIKE, -dx * STRIKE], [0, 0, dx * TICK, dy * TICK]])
    pen.font = 'bold 11px system-ui, sans-serif'
    pen.textAlign = 'center'
    pen.textBaseline = 'middle'
    pen.lineWidth = 3
    pen.lineJoin = 'round'
    pen.strokeStyle = '#000000'
    pen.fillStyle = '#ffffff'
    pen.strokeText(String(dip), dx * off, dy * off)
    pen.fillText(String(dip), dx * off, dy * off)
  })
}

// How far right of its point an attitude symbol reaches, with north up: its label starts beyond that.
export function attitudeReach(direction) {
  if (direction === null) return LEVEL
  const r = (direction * Math.PI) / 180
  // The angle counts when it stands beside the label, not above or below it.
  const beside = Math.sin(r) > 0 && 17 * Math.abs(Math.cos(r)) < 15
  return Math.max(STRIKE * Math.abs(Math.cos(r)), TICK * Math.sin(r), beside ? 17 * Math.sin(r) + 7 : 0)
}
