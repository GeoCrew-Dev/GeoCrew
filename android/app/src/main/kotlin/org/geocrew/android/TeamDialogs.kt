package org.geocrew.android

import android.content.Context
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.storage.SyncActions

/** This phone as a team's member list shows it: its maker and model. */
fun deviceName(): String = listOf(Build.MANUFACTURER, Build.MODEL).filter { it.isNotBlank() }.distinct().joinToString(" ").take(64)

/** What a change of fields says of the filters it touched (ADR 0007): one to look at, or one gone with its field; null for none. */
internal fun filtersTouched(context: Context, out: JsonObject): String? {
    fun layers(key: String) = (out[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    return (
        layers("filters_unsure").map { context.getString(R.string.filter_field_unsure, it) } +
            layers("filters_cleared").map { context.getString(R.string.filter_field_cleared, it) }
        ).joinToString("\n").ifEmpty { null }
}

/** What sync.now says of fields of this phone's that took other names, the team having theirs (protocol v1 7.4), and of filters; null for none. */
internal fun renamedFields(context: Context, out: JsonObject): String? = listOfNotNull(renamedOnly(context, out), filtersTouched(context, out)).joinToString("\n").ifEmpty { null }

private fun renamedOnly(context: Context, out: JsonObject): String? {
    val renamed = (out["renamed"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
    return when (renamed.size) {
        0 -> null
        1 -> context.getString(R.string.team_field_renamed, renamed[0].text("from"), renamed[0].text("to"))
        else -> context.resources.getQuantityString(R.plurals.team_fields_renamed, renamed.size, renamed.size)
    }
}

/** What a failed sync action says to the user: short, by what went wrong (protocol v1 3.2). */
internal class SyncTexts(
    private val offline: String,
    private val badInvite: String,
    private val signedOut: String,
    private val unsupported: String,
    private val appTooOld: String,
    private val mixed: String,
    private val notLinked: String,
    private val archived: String,
    private val unsaved: String,
    private val untrusted: String,
    private val keyChanged: String,
    private val forbidden: String,
    private val notUploaded: String,
    private val later: String,
    private val stale: String,
    private val nameTaken: String,
    private val leaderStays: String,
    private val removed: String,
    private val dissolved: String,
    private val removedKept: String,
    private val dissolvedKept: String,
    private val failed: Failures,
) {
    fun of(outcome: Outcome): String = when ((outcome as? Outcome.Failed)?.code) {
        SyncActions.OFFLINE -> offline
        "bad_invite" -> badInvite
        "unauthorized" -> signedOut
        SyncActions.UNSUPPORTED -> unsupported
        SyncActions.APP_TOO_OLD -> appTooOld
        SyncActions.MIXED -> mixed
        SyncActions.NOT_LINKED -> notLinked
        "archived" -> archived
        SyncActions.UNSAVED -> unsaved
        SyncActions.UNTRUSTED -> untrusted
        SyncActions.KEY_CHANGED -> keyChanged
        "forbidden" -> forbidden
        SyncActions.NOT_UPLOADED -> notUploaded
        SyncActions.LATER -> later
        SyncActions.STALE -> stale
        SyncActions.NAME_TAKEN -> nameTaken
        SyncActions.LEADER_MUST_TRANSFER -> leaderStays
        SyncActions.REMOVED -> removed
        SyncActions.DISSOLVED -> dissolved
        SyncActions.REMOVED_KEPT -> removedKept
        SyncActions.DISSOLVED_KEPT -> dissolvedKept
        else -> failed.of(outcome)
    }
}

@Composable
internal fun syncTexts() = SyncTexts(
    offline = stringResource(R.string.sync_offline),
    badInvite = stringResource(R.string.sync_bad_invite),
    signedOut = stringResource(R.string.sync_signed_out),
    unsupported = stringResource(R.string.sync_unsupported),
    appTooOld = stringResource(R.string.sync_app_too_old),
    mixed = stringResource(R.string.sync_mixed),
    notLinked = stringResource(R.string.sync_not_linked),
    archived = stringResource(R.string.sync_archived),
    unsaved = stringResource(R.string.failure_unsaved),
    untrusted = stringResource(R.string.sync_untrusted),
    keyChanged = stringResource(R.string.sync_key_changed),
    forbidden = stringResource(R.string.sync_forbidden),
    notUploaded = stringResource(R.string.attachment_not_uploaded),
    later = stringResource(R.string.attachment_later),
    stale = stringResource(R.string.sync_stale),
    nameTaken = stringResource(R.string.sync_name_taken),
    leaderStays = stringResource(R.string.sync_leader_stays),
    removed = stringResource(R.string.sync_removed_online),
    dissolved = stringResource(R.string.sync_dissolved_online),
    removedKept = stringResource(R.string.sync_removed_kept),
    dissolvedKept = stringResource(R.string.sync_dissolved_kept),
    failed = failures(),
)

// A server's address as typed, https:// in front when no scheme is given. A Chinese keyboard may type full-width
// punctuation (colon, slash, the ideographic full stop): it is read as the ASCII it stands for, and spaces are dropped.
internal fun address(typed: String): String {
    val t = typed.map { c ->
        when (c) {
            in '\uFF01'..'\uFF5E' -> c - 0xFEE0
            '\u3002' -> '.'
            else -> c
        }
    }.joinToString("").filterNot { it.isWhitespace() }
    if (!t.contains("://")) return "https://$t"
    // The scheme as the transport and the key check read it: lower case.
    return t.substringBefore("://").lowercase() + "://" + t.substringAfter("://")
}

// A transfer code as typed, kept to its letters and digits, full-width ones read as ASCII.
internal fun transferCode(typed: String): String =
    typed.map { c -> if (c in '！'..'～') c - 0xFEE0 else c }.filter { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' }.joinToString("").uppercase()

internal fun usable(typed: String): Boolean = address(typed).substringAfter("://").isNotBlank()

/** Sharing project [project] with a new team workspace on a server: its address, the workspace's name, its type and the user's nickname. */
@Composable
fun ShareDialog(
    project: String,
    onDismiss: () -> Unit,
    draft: ShareDraft? = null,
    onShare: (server: String, name: String, nickname: String, type: String) -> Unit,
) {
    // What was filled in before, when it comes back (the server's key not taken yet).
    var server by remember { mutableStateOf(draft?.server.orEmpty()) }
    var name by remember { mutableStateOf(draft?.name ?: project) }
    var nickname by remember { mutableStateOf(draft?.nickname.orEmpty()) }
    // What members see, keep on their phones and export (ADR 0019); shared unless the leader picks another.
    var type by remember { mutableStateOf(draft?.type ?: "shared") }
    var picking by remember { mutableStateOf(false) }
    val ready = usable(server) && name.isNotBlank() && nickname.isNotBlank() && nickname.trim().length <= 32
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        icon = { Icon(Icons.Rounded.GroupAdd, null) },
        title = { Text(stringResource(R.string.team_share)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ServerField(server) { server = it }
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.team_workspace_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(nickname, { nickname = it }, label = { Text(stringResource(R.string.team_nickname)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { picking = true },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.team_type), Modifier.weight(1f))
                    Text(stringResource(workspaceTypeName(type)), color = MaterialTheme.colorScheme.primary)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onShare(address(server), name.trim(), nickname.trim(), type) }, enabled = ready) { Text(stringResource(R.string.team_share_action)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
    if (picking) TypeDialog(type, onDismiss = { picking = false }, onPick = { type = it; picking = false })
}

/** The workspace types (protocol v1 4.8), in the order they are offered; shared is the default. */
val WORKSPACE_TYPES = listOf("shared", "collab", "own", "secret")

/** A workspace type's name (one of [WORKSPACE_TYPES], or custom). */
fun workspaceTypeName(type: String?): Int = when (type) {
    "shared" -> R.string.team_type_shared
    "collab" -> R.string.team_type_collab
    "own" -> R.string.team_type_own
    "secret" -> R.string.team_type_secret
    else -> R.string.team_type_custom
}

private fun typeTerms(type: String): Int = when (type) {
    "shared" -> R.string.team_type_shared_terms
    "collab" -> R.string.team_type_collab_terms
    "own" -> R.string.team_type_own_terms
    else -> R.string.team_type_secret_terms
}

/** The workspace types to pick from, [current] marked; with [onPick] null they are only shown. */
@Composable
fun TypeDialog(current: String?, onDismiss: () -> Unit, onPick: ((String) -> Unit)?) {
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Tune, null) },
        title = { Text(stringResource(R.string.team_type)) },
        text = {
            Column {
                for (type in WORKSPACE_TYPES) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp)
                            .selectable(selected = current == type, enabled = onPick != null, role = Role.RadioButton) { onPick?.invoke(type) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = current == type, onClick = null, enabled = onPick != null)
                        Column(Modifier.padding(start = 16.dp)) {
                            Text(stringResource(workspaceTypeName(type)))
                            Text(stringResource(typeTerms(type)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(if (onPick == null) R.string.ok else R.string.cancel)) } },
    )
}

/** The days without the server after which members' phones put team-kept rows away, 0 for never; [onSet] null shows it only. */
@Composable
fun LeaseDialog(days: Int, onDismiss: () -> Unit, onSet: ((Int) -> Unit)?) {
    var typed by remember { mutableStateOf(days.toString()) }
    val value = typed.trim().toIntOrNull()?.takeIf { it in 0..365 }
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        icon = { Icon(Icons.Rounded.Timer, null) },
        title = { Text(stringResource(R.string.team_lease_title)) },
        text = {
            OutlinedTextField(
                typed, { typed = it.filter(Char::isDigit).take(3) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.team_lease_days)) },
                singleLine = true,
                enabled = onSet != null,
                isError = value == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        },
        confirmButton = {
            if (onSet == null) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) }
            } else {
                TextButton(onClick = { value?.let(onSet) }, enabled = value != null) { Text(stringResource(R.string.ok)) }
            }
        },
        dismissButton = if (onSet == null) null else ({ TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }),
    )
}

/** Joining a team workspace: the server's address, and the invite code with the user's nickname, or a transfer code. */
@Composable
fun JoinDialog(
    server0: String = "",
    code0: String = "",
    onDismiss: () -> Unit,
    nickname0: String = "",
    transfer0: Boolean = false,
    onJoin: (server: String, code: String, nickname: String?) -> Unit,
) {
    var server by remember { mutableStateOf(server0) }
    var code by remember { mutableStateOf(code0) }
    var nickname by remember { mutableStateOf(nickname0) }
    // An invite code makes a new member; a transfer code (protocol v1 5.3) signs the member in again on this phone.
    var transfer by remember { mutableStateOf(transfer0) }
    val ready = usable(server) && code.isNotBlank() && (transfer || (nickname.isNotBlank() && nickname.trim().length <= 32))
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        icon = { Icon(Icons.Rounded.GroupAdd, null) },
        title = { Text(stringResource(R.string.team_join)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(false to R.string.team_invite, true to R.string.team_transfer_code).forEachIndexed { i, (isTransfer, label) ->
                        SegmentedButton(selected = transfer == isTransfer, onClick = { transfer = isTransfer }, shape = SegmentedButtonDefaults.itemShape(i, 2)) {
                            Text(stringResource(label))
                        }
                    }
                }
                ServerField(server) { server = it }
                OutlinedTextField(
                    code, { code = it.uppercase() },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(if (transfer) R.string.team_transfer_code else R.string.team_invite)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, keyboardType = KeyboardType.Ascii),
                )
                if (!transfer) {
                    OutlinedTextField(nickname, { nickname = it }, label = { Text(stringResource(R.string.team_nickname)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    // A transfer code may be typed with spaces or dashes between its groups, or in full-width letters.
                    if (transfer) onJoin(address(server), transferCode(code), null) else onJoin(address(server), code.trim(), nickname.trim())
                },
                enabled = ready,
            ) { Text(stringResource(R.string.team_join_action)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun ServerField(value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.team_server_address)) },
        placeholder = { Text("https://") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
    )
}

/** What the share dialog had filled in, to come back to it as it was. */
data class ShareDraft(val server: String, val name: String, val nickname: String, val type: String)

/** What sharing or joining on a server needs first about its key (ADR 0014, protocol v1 3.4). */
internal sealed interface KeyCheck {
    /** A certificate authority vouches for the server (or it is plain HTTP, in debug builds): nothing to pin. */
    data object Vouched : KeyCheck

    /** The user checks [fingerprint] with the leader; it is pinned once they say it matches. */
    data class Ask(val fingerprint: String) : KeyCheck

    data class Failed(val outcome: Outcome) : KeyCheck
}

internal suspend fun checkKey(graph: AppGraph, server: String): KeyCheck {
    if (!server.startsWith("https://")) return KeyCheck.Vouched
    val done = graph.invoke(SyncActions.KEY, buildJsonObject { put("server", server) })
    if (done !is Outcome.Done) return KeyCheck.Failed(done)
    val key = done.output.jsonObject
    val fingerprint = (key["fingerprint"] as? JsonPrimitive)?.contentOrNull
        ?: return KeyCheck.Failed(Outcome.Failed(SyncActions.UNTRUSTED, "the server showed no key"))
    return if ((key["trusted"] as? JsonPrimitive)?.booleanOrNull == true) KeyCheck.Vouched else KeyCheck.Ask(fingerprint)
}

/** A key fingerprint in groups of four, to read out and compare. */
internal fun grouped(fingerprint: String): String = fingerprint.chunked(4).joinToString(" ")

/** The server's key, to check with the leader's before it is taken. */
@Composable
fun KeyDialog(fingerprint: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Key, null) },
        title = { Text(stringResource(R.string.team_check_key)) },
        text = { Text(grouped(fingerprint), style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.team_key_matches)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * The server shows a key other than the one pinned (ADR 0014): the key it had
 * and the one it shows now ([now], null while it is read), to check with the
 * leader; the new one is taken only when the user says it matches.
 */
@Composable
fun KeyChangedDialog(before: String?, now: String?, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Key, null) },
        title = { Text(stringResource(R.string.team_key_changed_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.team_key_changed_body))
                before?.let { Text(stringResource(R.string.team_key_before, grouped(it)), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
                if (now == null) {
                    CircularProgressIndicator()
                } else {
                    Text(stringResource(R.string.team_key_now, grouped(now)), style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace)
                }
            }
        },
        confirmButton = { TextButton(enabled = now != null, onClick = onConfirm) { Text(stringResource(R.string.team_key_matches)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * A transfer code (protocol v1 5.3), large, with what the other phone needs
 * besides: the server and, for a key pinned here, its fingerprint to check.
 */
@Composable
fun TransferDialog(code: String, until: String?, server: String, fingerprint: String?, unsent: Int, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Smartphone, null) },
        title = { Text(stringResource(R.string.team_transfer)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(grouped(code), style = MaterialTheme.typography.headlineMedium, fontFamily = FontFamily.Monospace)
                Text(server, style = MaterialTheme.typography.bodyMedium)
                fingerprint?.let {
                    Column {
                        Text(stringResource(R.string.team_fingerprint), style = MaterialTheme.typography.labelMedium)
                        Text(grouped(it), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
                    }
                }
                until?.let { Text(stringResource(R.string.team_transfer_until, it), style = MaterialTheme.typography.bodyMedium) }
                if (unsent > 0) {
                    Text(pluralStringResource(R.plurals.team_transfer_unsent, unsent, unsent), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = { clipboard.setText(AnnotatedString(code)) }) { Text(stringResource(R.string.copy)) } },
    )
}

/** Handing the lead to one of [members] (id to nickname, this phone's member left out), picked from the list. */
@Composable
fun HandOverDialog(members: List<Pair<String, String>>, onDismiss: () -> Unit, onHandOver: (member: String) -> Unit) {
    var picked by remember { mutableStateOf<String?>(null) }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.team_hand_over)) },
        text = {
            if (members.isEmpty()) {
                Text(stringResource(R.string.team_no_members))
            } else {
                Column {
                    for ((id, nickname) in members) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = picked == id, role = Role.RadioButton) { picked = id },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = picked == id, onClick = null)
                            Text(nickname, Modifier.padding(start = 16.dp))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { picked?.let(onHandOver) }, enabled = picked != null) { Text(stringResource(R.string.team_hand_over_action)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** What joining team [name] means for this phone, said before joining it ([lines]: string resources; ADR 0018, 0019). */
@Composable
fun JoinTermsDialog(name: String, lines: List<Int>, onDismiss: () -> Unit, onJoin: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.CloudQueue, null) },
        title = { Text(name) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { lines.forEach { Text(stringResource(it)) } } },
        confirmButton = { TextButton(onClick = onJoin) { Text(stringResource(R.string.team_join_action)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** A workspace's invite code, large, to read out or copy. */
@Composable
fun InviteDialog(code: String, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.PersonAdd, null) },
        title = { Text(stringResource(R.string.team_invite)) },
        text = { Text(code, style = MaterialTheme.typography.displaySmall) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = { clipboard.setText(AnnotatedString(code)) }) { Text(stringResource(R.string.copy)) } },
    )
}
