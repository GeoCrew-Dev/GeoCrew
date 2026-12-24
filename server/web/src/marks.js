// What stands along a line to say what it is of, as the phone has it (LineMark.kt): the teeth of a thrust, the ticks of a
// normal fault, the arrows of a strike-slip one, the dots of an unconformity. Pure; y goes down.

// Per mark: how far from one to the next, in heights of one; and whether it stands on one side of the line, the right as
// it was drawn unless the style says the left.
export const MARKS = {
  thrust: { every: 3.6, sided: true },
  normal: { every: 2.4, sided: true },
  left_slip: { every: 9, sided: false },
  right_slip: { every: 9, sided: false },
  unconformity: { every: 2, sided: true },
}
const MOST = 5000

// How high marks are on a line [width] pixels wide: seen beside a thin line, in keeping with a wide one.
export const markHeight = (width, least = 7) => Math.max(width * 2.2, least)

// One mark, 1 high, for a line going right with its middle at 0, 0: { ring, filled }, a filled shape or a line.
function one(mark, left) {
  const side = left ? -1 : 1
  // An arrow going [way] along the line at [off] from it, its barb on the outer side.
  const arrow = (way, off) => ({ ring: [[-1.6 * way, off], [1.6 * way, off], [0.8 * way, off * 1.75]], filled: false })
  switch (mark) {
    case 'thrust':
      return [{ ring: [[-0.6, 0], [0.6, 0], [0, side]], filled: true }]
    case 'normal':
      return [{ ring: [[0, 0], [0, side]], filled: false }]
    case 'unconformity':
      return [{ ring: Array.from({ length: 10 }, (_, k) => [0.27 * Math.cos((k * Math.PI) / 5), 0.6 * side + 0.27 * Math.sin((k * Math.PI) / 5)]), filled: true }]
    // Seen across the line, its left going forward is what lies there going right.
    case 'right_slip':
      return [arrow(1, -0.55), arrow(-1, 0.55)]
    case 'left_slip':
      return [arrow(-1, -0.55), arrow(1, 0.55)]
  }
}

// The marks along [line], each [high] high; none on a line too short for one. They follow its bends: a tooth's foot lies on
// the line at both ends.
export function marksAlong(mark, line, high, left = false) {
  const { every, sided } = MARKS[mark]
  const lengths = line.slice(1).map(([x, y], i) => Math.hypot(x - line[i][0], y - line[i][1]))
  const whole = lengths.reduce((a, b) => a + b, 0)
  const step = every * high
  const count = Math.min(MOST, whole >= step ? Math.trunc(whole / step) : whole >= high * 1.2 ? 1 : 0)
  if (!(high > 0) || !count || !Number.isFinite(whole)) return []
  const shapes = one(mark, left && sided)
  const place = (s) => {
    let i = 0
    let before = 0
    while (i < lengths.length - 1 && before + lengths[i] < s) before += lengths[i++]
    const k = lengths[i] ? Math.min(1, Math.max(0, (s - before) / lengths[i])) : 0
    return [line[i][0] + (line[i + 1][0] - line[i][0]) * k, line[i][1] + (line[i + 1][1] - line[i][1]) * k]
  }
  return Array.from({ length: count }, (_, k) => (whole * (k + 0.5)) / count).flatMap((s) => {
    const reach = Math.min(0.6 * high, whole / 2)
    const [a, b] = [place(s - reach), place(s + reach)]
    const far = Math.hypot(b[0] - a[0], b[1] - a[1])
    // Folded back on itself there: no way to stand on.
    if (far < reach * 0.2) return []
    const [c, d] = [((b[0] - a[0]) / far) * high, ((b[1] - a[1]) / far) * high]
    const [x, y] = [(a[0] + b[0]) / 2, (a[1] + b[1]) / 2]
    return shapes.map(({ ring, filled }) => ({ ring: ring.map(([p, q]) => [x + p * c - q * d, y + p * d + q * c]), filled }))
  })
}
