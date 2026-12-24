// The record of who changed what (protocol v1 5.7), in words. Pure but for the words.
import { t } from './i18n.js'
import { BASE } from './roles.js'

const KNOWN = {
  remove_member: 'logRemoved', leave: 'logLeft', transfer_leader: 'logLeader', revoke_device: 'logDeviceOut', transfer_code: 'logCode', transfer_code_used: 'logCodeUsed',
  web_login: 'logWeb', ai_settings: 'logAi', ai_quota: 'logAiQuota', ai_logging: 'logAiLogging', create_role: 'logRoleMade', update_role: 'logRoleChanged', delete_role: 'logRoleGone',
  create_ogc_token: 'logOgcMade', revoke_ogc_token: 'logOgcGone',
  set_roles: 'logRolesGiven', set_override: 'logOverride', ai_link: 'logAiLink', ai_link_delete: 'logAiLinkGone', ai_task: 'logAiTask',
}

// What one entry says; [names] are members by id, [roles] and [layers] lists of { id, name }, [entries] the others that
// are here: a role deleted since is named by the entry that made it.
export function said(e, { names, roles, layers, entries = [] }) {
  const person = (id) => names[id] ?? t('leftTeam')
  const role = (id) => (id === BASE ? t('baseRole') : roles.find((r) => r.id === id)?.name ?? (e.target === id ? d.name : undefined) ?? entries.find((x) => x.action === 'create_role' && x.target === id)?.detail?.name ?? t('goneRole'))
  const d = e.detail ?? {}
  const args = {
    // Done on the server's command line, nobody of the team did it.
    by: e.by ? (e.by === e.target && d.nickname) || person(e.by) : t('serverAdmin'),
    name: d.nickname ?? person(e.action === 'revoke_device' ? d.member : e.target),
    device: d.device ?? '',
    // What a token for QGIS was made for (protocol v1 17.1).
    token: d.name ?? '',
    role: role(e.action === 'set_override' ? d.role : e.target),
    layer: layers.find((l) => l.id === e.target)?.name || t('goneLayer'),
    roles: d.roles?.length ? d.roles.map(role).join(t('comma')) : t('noRoles'),
    link: d.link ?? d.name ?? '',
    action: e.action,
  }
  if (e.action === 'ai_write') return t(d.on ? 'logAiWriteOn' : 'logAiWriteOff', args)
  return t(KNOWN[e.action] ?? 'logOther', args)
}
