// The team: its leader and four members, each a phone of their own; the last one has a long name and no data yet.
import { Phone } from './phone.mjs'

export async function people(s) {
  const leader = await Phone.create(s.url, { name: s.name, nickname: '王队' })
  const { invite_code } = await leader.call('GET', '')
  s.invite = invite_code
  s.people = { leader }
  for (const [key, nickname] of [['li', '李工'], ['zhang', '小张'], ['zhao', '老赵'], ['guest', 'Alexandra Montgomery-Smith（实习）']]) {
    s.people[key] = await Phone.join(s.url, invite_code, nickname)
  }
}
