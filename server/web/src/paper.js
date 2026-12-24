// A map on paper: sizes, scales and the numbers along its edge. Pure.
import { degreeAt } from './near.js'

// Millimetres, lying.
export const PAPERS = { A4: [297, 210], A3: [420, 297] }
export const SCALES = [500, 1000, 2000, 5000, 10000, 25000, 50000, 100000, 200000, 500000, 1e6, 2e6, 5e6]
// A pixel of a page (CSS) is a 96th of an inch, on paper too.
export const PX = 96 / 25.4
const WORLD = 512 // pixels round the earth at zoom 0

// The zoom at which a map around latitude [lat] is at 1 : [scale] on paper.
export function zoomFor(scale, lat) {
  const metresPerPixel = (scale * 25.4) / 96 / 1000
  return Math.log2((degreeAt(lat).x * 360) / WORLD / metresPerPixel)
}

// The largest usual scale at which a view, { width, height } in metres, fits on a frame of [w] by [h] millimetres.
export function scaleFor({ width, height }, w, h) {
  const need = Math.max((width * 1000) / w, (height * 1000) / h)
  return SCALES.find((s) => s >= need * 0.999) ?? SCALES.at(-1)
}

// A bar of a round length, 20 to 50 millimetres long: { metres, mm }.
export function barFor(scale) {
  const most = (scale * 50) / 1000
  const size = 10 ** Math.floor(Math.log10(most))
  const metres = [5, 2, 1].map((n) => n * size).find((n) => n <= most)
  return { metres, mm: (metres * 1000) / scale }
}

// Degrees, minutes and whole seconds, as map sheets have them along the edge: 108°30′05″ E.
export function dms(value, east) {
  const all = Math.round(Math.abs(value) * 3600)
  const two = (n) => String(n).padStart(2, '0')
  return `${Math.floor(all / 3600)}°${two(Math.floor(all / 60) % 60)}′${two(all % 60)}″${all === 0 ? '' : ` ${east ? (value < 0 ? 'W' : 'E') : value < 0 ? 'S' : 'N'}`}`
}
