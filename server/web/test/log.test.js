import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import { zh } from '../src/i18n.js'
import { said } from '../src/log.js'
import { LANG } from '../src/i18n.js'

const team = { names: { a: '王队', b: '李工' }, roles: [{ id: 'r1', name: '采样员' }], layers: [{ id: 'l1', name: '地质点' }], entries: [{ action: 'create_role', target: 'r0', detail: { name: '访客' } }] }
const fill = (key, args) => (LANG === 'en' ? null : zh[key].replace(/\{(\w+)\}/g, (_, k) => args[k]))

test('every kind of entry the server writes has its own words', () => {
  const src = readFileSync(new URL('../../internal/store/v1/v1.go', import.meta.url), 'utf8')
  const actions = [...src.matchAll(/^\tAudit\w+ += "(\w+)"/gm)].map((m) => m[1])
  assert.ok(actions.length >= 15, `${actions.length} actions`)
  const other = said({ by: 'a', action: 'x', target: '', detail: null }, team).replace('x', '')
  for (const action of actions) {
    const text = said({ by: 'a', action, target: 'b', detail: {} }, team)
    assert.notEqual(text.replace(action, ''), other, action)
    assert.doesNotMatch(text, /undefined|\{/, action)
  }
})

test('people, roles and layers are named, those that are gone too', () => {
  const say = (e) => said({ by: 'a', target: '', detail: null, ...e }, team)
  assert.match(say({ action: 'set_roles', target: 'b', detail: { roles: ['r1', 'r0'] } }), /王队.*李工.*采样员.*访客/)
  assert.match(say({ action: 'set_override', target: 'l1', detail: { role: 'r1', set: {} } }), /地质点.*采样员|采样员.*地质点/)
  assert.match(say({ action: 'delete_role', target: 'r0' }), /访客/)
  assert.match(say({ action: 'delete_role', target: 'r7', detail: { name: '临时工' } }), /临时工/)
  assert.match(say({ action: 'remove_member', target: 'z', detail: { nickname: '小赵' } }), /王队.*小赵/)
  assert.match(say({ by: 'z', action: 'leave', target: 'z', detail: { nickname: '小赵' } }), /小赵/)
  assert.match(say({ action: 'revoke_device', target: 'd9', detail: { member: 'b' } }), /李工/)
  if (LANG !== 'en') assert.equal(say({ by: '', action: 'transfer_leader', target: 'b' }), fill('logLeader', { by: zh.serverAdmin, name: '李工' }))
})
