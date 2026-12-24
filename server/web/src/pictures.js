// The pictures points are drawn with when circles will not do: shapes and attitude symbols, drawn as the phone draws them
// (PointShape.kt, MapLabels.kt) the first time the map asks for one. A picture's name says all there is to draw.
import { css, SHAPES } from './style.js'

// The white rim round a point.
export const RIM = 2
const STRIKE = 11
const TICK = 6
const LEVEL = 8

export const shapeName = (shape, size, color, stroke) => `shape|${shape}|${size}|${color}|${stroke ?? '#ffffff'}`
export const attitudeName = ({ direction, dip }, color) => `attitude|${direction ?? 'level'}|${dip}|${color}`

// The picture [name] asks for, for a screen of [ratio] dots to a pixel, as Map.addImage takes it; null for another name.
export function pictureOf(name, ratio) {
  const [kind, a, b, color, stroke] = name.split('|')
  if (kind === 'shape' && SHAPES[a]) return drawShape(SHAPES[a], Number(b), css(color), css(stroke), ratio)
  if (kind === 'attitude') return a === 'level' ? drawLevel(css(color), ratio) : drawAttitude(Number(a), Number(b), css(color), ratio)
  return null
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
