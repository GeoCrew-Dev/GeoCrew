// Photos on some of the points, as phones attach them (protocol v1 9): most with their originals, one whose original has
// not been uploaded yet, and one point with several.
import { createHash } from 'node:crypto'
import { outcrop } from './picture.mjs'

export async function photos(s) {
  const by = ['li', 'zhang', 'zhao']
  s.photos = []
  const plan = [0, 1, 2, 5, 8, 8, 8, 13, 21, 34]
  for (const [n, i] of plan.entries()) {
    const phone = s.people[by[i % 3]]
    const thumb = outcrop(n + 1, 320, 240)
    const original = outcrop(n + 1, 960, 720)
    const waiting = n === 3
    const file = waiting ? createHash('sha256').update(original).digest('hex') : await phone.upload(original, 'image/png')
    const row = s.id(`photo:${n}`)
    const set = {
      target_layer: s.layers.points.id, target_row: s.id(`point:${i}`), file, thumb: await phone.upload(thumb, 'image/png'),
      type: 'image/png', size: original.length, name: `IMG_${2001 + n}.png`, meta: { azimuth: (n * 40) % 360 },
    }
    await phone.push([{ layer: 'attachments', row, at: s.at(Math.floor(i / 9) - 6, 9 + (i % 9)), set }])
    s.photos.push({ row, point: i, waiting })
  }
}
