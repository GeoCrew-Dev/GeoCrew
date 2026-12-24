// The team's chat (protocol v1 11): the lobby, a channel, a direct message, with a photo, a mention, a reply, a
// reaction, a place, a feature, a voice message (voice.m4a: three seconds of a plain tone) and a file.
import { readFile } from 'node:fs/promises'
import { outcrop } from './picture.mjs'

export async function chat(s) {
  const { leader, li, zhang, zhao } = s.people
  s.messages = {}
  const say = async (key, who, channel, body) => {
    s.messages[key] = await who.call('POST', `/channels/${channel}/messages`, { id: s.id(`message:${key}`), ...body })
  }
  s.channels = { lobby: 'lobby', samples: s.id('channel:samples') }
  await leader.call('POST', '/channels', { id: s.channels.samples, name: '采样组' })
  await say('morning', leader, 'lobby', { text: '早上好，今天先把北边两条沟走完，中午在桥头碰头。' })
  await say('fault', li, 'lobby', { text: `D012 旁边像是有断层，@${zhang.nickname} 过来看看`, mentions: [zhang.id], ref: { kind: 'feature', layer: s.layers.points.id, row: s.id('point:11') } })
  await say('coming', zhang, 'lobby', { text: '收到，二十分钟到 👍', reply_to: s.id('message:fault') })
  const picture = outcrop(77, 960, 720)
  const thumb = outcrop(77, 320, 240)
  await say('photo', li, 'lobby', { files: [{ sha256: await li.upload(picture, 'image/png'), thumb: await li.upload(thumb, 'image/png'), type: 'image/png', size: picture.length, name: '断层.png' }] })
  const voice = await readFile(new URL('./voice.m4a', import.meta.url))
  await say('voice', zhao, 'lobby', { files: [{ sha256: await zhao.upload(voice, 'audio/mp4'), type: 'audio/mp4', size: voice.length, name: '语音.m4a', duration_ms: 3000 }] })
  const plan = Buffer.from('点号,岩性\nD012,灰岩\n')
  await say('plan', leader, 'lobby', { text: '今天的路线', files: [{ sha256: await leader.upload(plan, 'text/csv'), type: 'text/csv', size: plan.length, name: '路线 12-24.csv' }] })
  await say('here', zhao, 'lobby', { text: '车停在这里', ref: { kind: 'place', lon: 115.905, lat: 39.99 } })
  await leader.call('PUT', `/channels/lobby/messages/${s.id('message:photo')}/reactions/${encodeURIComponent('👍')}`)
  await say('bags', zhao, s.channels.samples, { text: '样品袋还剩 30 个' })
  const dm = await li.call('POST', '/dms', { member: leader.id })
  s.channels.dm = dm.id
  await say('dm', li, dm.id, { text: '王队，明天我想请半天假' })
}
