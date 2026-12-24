import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import { en, zh } from '../src/i18n.js'
import { byRank, GROUPS, KINDS, kindOfTeam, levelOf, mayGrant, mayMember, mayOverride, mayRole, PER_LAYER, rankOf } from '../src/roles.js'

const { workspace, cases } = JSON.parse(readFileSync(new URL('../../../protocol/testdata/permissions/cases.json', import.meta.url)))
const roles = Object.entries(workspace.roles).map(([id, r]) => ({ id, name: id, ...r }))
const members = Object.entries(workspace.members).map(([id, list]) => ({ id, roles: list }))
const PERMS = Object.assign({}, ...GROUPS.map(([, perms]) => perms))

// What GET /access answers: every permission, the highest level any of one's roles gives.
const accessOf = (id) => ({
  permissions: !workspace.members[id] ? {} : Object.fromEntries(Object.keys(PERMS).map((p) => {
    const mine = roles.filter((r) => r.id === 'member' || workspace.members[id].includes(r.id))
    return [p, PERMS[p][Math.max(...mine.map((r) => PERMS[p].indexOf(levelOf(r, p))))]]
  })),
})
const as = (me) => ({ leader: workspace.leader, me, roles, members, access: accessOf(me) })
const named = (perm, level) => (PERMS[perm][0] === false ? level === 'all' : level)

test('who may change which role, give which permission and manage whom is what the server and the phone say', () => {
  let asked = 0
  for (const c of cases) {
    const team = as(c.who)
    if (c.manage_role) assert.equal(mayRole(team, roles.find((r) => r.id === c.manage_role.role), c.manage_role.via), c.expect, c.name)
    else if (c.manage_member) assert.equal(mayMember(team, c.manage_member), c.expect, c.name)
    else if (c.grant) {
      const { role, perm, level } = c.grant
      assert.equal(mayGrant(team, roles.find((r) => r.id === role), perm, named(perm, level)), c.expect, c.name)
    } else if (c.override && Object.keys(c.override.set).every((p) => PER_LAYER[p])) {
      assert.equal(mayOverride(team, roles.find((r) => r.id === c.override.role), c.override.set), c.expect, c.name)
    } else continue
    asked++
  }
  assert.ok(asked >= 28, `only ${asked} cases were asked`)
})

test('what a role has above oneself is not theirs to take away', () => {
  const chief = as('chief')
  const guest = { id: 'guest', name: 'guest', position: 5, permissions: { export_data: true, edit_rows: 'all' } }
  assert.equal(mayGrant(chief, guest, 'export_data', false), false)
  assert.equal(mayGrant(chief, guest, 'edit_rows', 'own'), false)
  assert.equal(mayGrant(chief, guest, 'send_messages', true), true)
  assert.equal(mayGrant(as('dep'), { ...guest }, 'edit_rows', 'none'), true)
})

test('the base role is last, whatever stands below nothing', () => {
  assert.deepEqual(byRank(roles).map((r) => r.id).slice(0, 2), ['deputy', 'sampler'])
  assert.equal(byRank(roles).at(-1).id, 'member')
  assert.equal(rankOf(as('lead'), 'lead'), Infinity)
  assert.equal(rankOf(as('lead'), 'both'), 20)
})

test('every permission has a name and is explained, in both languages', () => {
  for (const [group, perms] of GROUPS) {
    assert.ok(zh[group] && en[group], group)
    for (const [p, levels] of Object.entries(perms)) {
      for (const words of [zh, en]) {
        assert.ok(words[`perm_${p}`], p)
        assert.ok(words[`why_${p}`], `why ${p}`)
        if (levels[0] !== false) for (const l of levels) assert.ok(words[`level_${p}_${l}`] ?? words[`level_${l}`], `${p} ${l}`)
      }
    }
  }
})

test('a team is of the kind the table of the protocol says, and custom once one thing differs', () => {
  // Copied from protocol v1 4.8: view_rows, keep_rows, edit_rows and delete_rows, export_data, create_view_links and create_ai_links.
  const table = { shared: 'all all all true true', collab: 'all team all true true', own: 'own own own true true', secret: 'all none all false false' }
  for (const [k, row] of Object.entries(table)) {
    const [view, keep, edit, out, links] = row.split(' ')
    assert.deepEqual(KINDS[k], { view_rows: view, keep_rows: keep, edit_rows: edit, delete_rows: edit, export_data: out === 'true', create_view_links: links === 'true', create_ai_links: links === 'true' })
    assert.equal(kindOfTeam({ id: 'member', permissions: { ...KINDS[k], send_messages: false } }), k)
    assert.equal(kindOfTeam({ id: 'member', permissions: { ...KINDS[k], export_data: out !== 'true' } }), 'custom')
  }
  // One that does not say sees and keeps all.
  const { view_rows, keep_rows, ...rest } = KINDS.shared
  assert.equal(kindOfTeam({ id: 'member', permissions: rest }), 'shared')
})
