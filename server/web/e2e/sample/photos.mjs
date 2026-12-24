// Photos on some of the points, as phones attach them (protocol v1 9): most with their originals, one whose original has
// not been uploaded yet, and one point with several; a film and a recording.
import { createHash } from 'node:crypto'
import { readFile } from 'node:fs/promises'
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

  // A film with its likeness (clip.mp4, two seconds of a test picture), and what was said at an outcrop.
  const clip = await readFile(new URL('./clip.mp4', import.meta.url))
  const said = await readFile(new URL('./voice.m4a', import.meta.url))
  s.media = { video: s.id('photo:clip'), sound: s.id('photo:said') }
  const { li, zhang } = s.people
  const on = (i) => ({ target_layer: s.layers.points.id, target_row: s.id(`point:${i}`) })
  await li.push([{ layer: 'attachments', row: s.media.video, at: s.at(-2, 11), set: { ...on(3), file: await li.upload(clip, 'video/mp4'), thumb: await li.upload(outcrop(30, 320, 240), 'image/png'), type: 'video/mp4', size: clip.length, name: 'VID_0301.mp4', meta: {} } }])
  await zhang.push([{ layer: 'attachments', row: s.media.sound, at: s.at(-2, 12), set: { ...on(4), file: await zhang.upload(said, 'audio/mp4'), type: 'audio/mp4', size: said.length, name: '录音.m4a', meta: {} } }])
}
