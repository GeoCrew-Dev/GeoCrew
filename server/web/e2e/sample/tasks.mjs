// Tasks (protocol v1 14), kept by name in s.tasks: a point with two people on it, a line walked and reported with a
// photo, an area past its time, one for the leader, one at a feature, one cancelled.
import { outcrop } from './picture.mjs'

export async function tasks(s) {
  const { leader, li, zhang, zhao } = s.people
  const hours = (n) => new Date(Date.now() + n * 3600e3).toISOString()
  s.tasks = {}
  const give = async (key, by, assignees, body) => {
    s.tasks[key] = await by.call('POST', '/tasks', { id: s.id(`task:${key}`), assignees: assignees.map((p) => p.id), ...body })
  }
  const report = (key, who, body) => who.call('PUT', `/tasks/${s.id(`task:${key}`)}/report`, body)
  const square = (lon, lat, r) => [[[lon - r, lat - r], [lon + r, lat - r], [lon + r, lat + r], [lon - r, lat + r], [lon - r, lat - r]]]

  await give('fault', leader, [li, zhang], { text: '把这条断层往北追到沟口，拍两张照片', due: hours(5), geometry: { type: 'Point', coordinates: [115.898, 40.013] } })
  await report('fault', li, { state: 'doing' })
  await report('fault', zhang, { state: 'seen' })

  await give('walk', leader, [zhao], { text: '沿着小路走一遍，看路通不通', geometry: { type: 'LineString', coordinates: [[115.88, 39.985], [115.89, 39.988], [115.896, 39.983]] } })
  const picture = outcrop(9, 960, 720)
  await report('walk', zhao, {
    state: 'done', note: '沟口被滑坡盖住了，追到桥边',
    files: [{ sha256: await zhao.upload(picture, 'image/png'), thumb: await zhao.upload(outcrop(9, 320, 240), 'image/png'), type: 'image/png', size: picture.length, name: '滑坡.png' }],
  })

  await give('gap', leader, [zhang], { text: '这一块还没有点，补 5 个', due: hours(-2), geometry: { type: 'Polygon', coordinates: square(115.922, 39.988, 0.004) } })
  await give('bags', li, [leader], { text: '带 50 个样品袋上来', geometry: { type: 'Point', coordinates: [115.905, 39.992] } })
  const row = s.id('point:6')
  await give('dip', leader, [li], { text: '倾角像是读错了，再量一次', geometry: { type: 'Point', coordinates: s.places['point:6'] }, ref: { kind: 'feature', layer: s.layers.points.id, row } })
  await give('off', leader, [zhang], { text: '去水库边看看', geometry: { type: 'Point', coordinates: [115.93, 40.02] } })
  await leader.call('PATCH', `/tasks/${s.id('task:off')}`, { cancelled: true, base_version: 1 })
}
