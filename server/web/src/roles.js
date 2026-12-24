// Members, roles and who may change which, as the server decides it (protocol v1 4). Pure.

export const BASE = 'member'

// Every permission a role can give (4.2), in the order they are listed, with its levels from the least to the most.
const SWITCH = [false, true]
export const GROUPS = [
  ['permTeam', { manage_members: SWITCH, manage_roles: SWITCH, manage_workspace: SWITCH, manage_settings: SWITCH, post_announcements: SWITCH }],
  ['permLayers', { edit_rows: ['none', 'own', 'all'], delete_rows: ['none', 'own', 'all'], review: SWITCH, assign_tasks: SWITCH, manage_layers: SWITCH, edit_schema: SWITCH }],
  ['permData', { view_rows: ['own', 'all'], keep_rows: ['none', 'own', 'team', 'all'], export_data: SWITCH, create_view_links: SWITCH, create_ai_links: SWITCH }],
  ['permTalk', { send_messages: SWITCH, start_rollcall: SWITCH, delete_messages: SWITCH, manage_channels: SWITCH, view_locations: SWITCH }],
  ['permPlugins', { manage_plugins: SWITCH }],
]
const LEVELS = Object.assign({}, ...GROUPS.map(([, perms]) => perms))

// What a role gives of [perm]: what it does not say is the least, but everyone sees and keeps every row unless told otherwise.
export function levelOf(role, perm) {
  const said = role?.permissions?.[perm]
  if (said !== undefined) return said
  return role?.id === BASE && (perm === 'view_rows' || perm === 'keep_rows') ? 'all' : LEVELS[perm][0]
}

const height = (perm, level) => LEVELS[perm].indexOf(level)

// [team] is { leader, me, roles, members, access }: the leader's id, one's own, GET /roles, GET /members, GET /access.
const holds = (team, perm) => team.me === team.leader || !!team.access?.permissions?.[perm]
const roleOf = (team, id) => team.roles.find((r) => r.id === id)

// How high a member stands: as high as the highest of their roles, and the leader above everyone (4.5).
export function rankOf(team, id) {
  if (id === team.leader) return Infinity
  const roles = team.members.find((m) => m.id === id)?.roles ?? []
  return Math.max(0, ...roles.map((r) => roleOf(team, r)?.position ?? 0))
}

// Whether one may change a role ([via] manage_roles) or give it to someone ([via] manage_members).
export function mayRole(team, role, via = 'manage_roles') {
  if (team.me === team.leader) return true
  // What everyone has binds those above one as well.
  return role.id !== BASE && holds(team, via) && role.position < rankOf(team, team.me)
}

// Whether one may take a role's [perm] from what it is to [level]: only up to what one has oneself, and nothing that is
// already above it.
export function mayGrant(team, role, perm, level) {
  if (team.me === team.leader) return true
  const mine = height(perm, team.access?.permissions?.[perm] ?? LEVELS[perm][0])
  return mayRole(team, role) && height(perm, level) <= mine && height(perm, levelOf(role, perm)) <= mine
}

export function mayMember(team, id) {
  if (id === team.leader || id === team.me) return false
  return team.me === team.leader || (holds(team, 'manage_members') && rankOf(team, id) < rankOf(team, team.me))
}

// The most senior first, what everyone has last.
export const byRank = (roles) => [...roles].sort((a, b) => (a.id === BASE) - (b.id === BASE) || b.position - a.position || (a.name < b.name ? -1 : 1))

// What can be set for one layer (4.4, 5.5), with its levels from the least to the most.
export const PER_LAYER = { view_layer: SWITCH, view_rows: LEVELS.view_rows, keep_rows: LEVELS.keep_rows, edit_rows: LEVELS.edit_rows, delete_rows: LEVELS.delete_rows }

// Whether one may put [set] (permission → level) on a role for a layer: a role one manages, and nothing above what one
// has oneself. What is set for everyone binds those above one as well, so only the leader sets that.
export function mayOverride(team, role, set) {
  if (team.me === team.leader) return true
  const above = ([perm, level]) => PER_LAYER[perm].indexOf(level) > (perm === 'view_layer' ? 1 : height(perm, team.access?.permissions?.[perm] ?? LEVELS[perm][0]))
  return mayRole(team, role) && !Object.entries(set).some(above)
}

// The kinds of team (4.8): what each says of everyone's role. A team is of a kind while that role is as it says.
const kind = (view, keep, edit, out) => ({ view_rows: view, keep_rows: keep, edit_rows: edit, delete_rows: edit, export_data: out, create_view_links: out, create_ai_links: out })
export const KINDS = {
  shared: kind('all', 'all', 'all', true),
  collab: kind('all', 'team', 'all', true),
  own: kind('own', 'own', 'own', true),
  secret: kind('all', 'none', 'all', false),
}

// The kind of team its base role makes it, or 'custom'.
export function kindOfTeam(role) {
  return Object.keys(KINDS).find((k) => Object.entries(KINDS[k]).every(([perm, level]) => levelOf(role, perm) === level)) ?? 'custom'
}
