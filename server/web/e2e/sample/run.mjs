// node e2e/sample/run.mjs http://127.0.0.1:8080 [登录码]: makes the sample team on a server that runs already, prints how
// to get in, and, given the code a sign-in page shows, signs that page in as the leader. See README.md.
import { makeSample } from './index.mjs'

const [url, ...codes] = process.argv.slice(2)
if (!url) {
  console.error('node e2e/sample/run.mjs http://127.0.0.1:8080 [code on the sign-in page]')
  process.exit(2)
}
const s = await makeSample(url.replace(/\/$/, ''))
for (const code of codes) await s.people.leader.approve(code)
console.log(JSON.stringify({ workspace: s.people.leader.ws, invite: s.invite, people: Object.fromEntries(Object.entries(s.people).map(([k, p]) => [k, { id: p.id, nickname: p.nickname, token: p.token }])) }, null, 2))
