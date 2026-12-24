package org.geocrew.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.storage.SyncActions
import org.geocrew.storage.Workspace

/** A member of the team as sync.members lists them: who it is, whether it leads or is this phone's, and whether it only looks (ADR 0009). */
private data class Member(val id: String, val nickname: String, val leader: Boolean, val me: Boolean, val readOnly: Boolean = false)

/**
 * The team's members, as the server lists them now (protocol v1 5.2), from
 * the team's page. The leader may hand the lead to one, issue a transfer code
 * for one who lost their phone (5.3) or take one out. Everything goes through
 * actions (ADR 0010).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MembersScreen(graph: AppGraph, project: String, onBack: () -> Unit) {
    var members by remember { mutableStateOf<List<Member>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    // The member whose ⋮ is open, and the one an action waits to be confirmed for.
    var menuOf by remember { mutableStateOf<String?>(null) }
    var handingTo by remember { mutableStateOf<Member?>(null) }
    var removing by remember { mutableStateOf<Member?>(null) }
    // A transfer code issued for a member: the code, until when, the server and its pinned key.
    var transfer by remember { mutableStateOf<JsonObject?>(null) }
    // Who is on now, as the team's realtime channel says while this page is open (protocol v1 10.2); unknown till it does.
    var online by remember { mutableStateOf<Set<String>?>(null) }
    val scope = rememberCoroutineScope()
    val sync = syncTexts()
    val texts = FailureTexts(
        unsaved = stringResource(R.string.failure_unsaved),
        failed = failures(),
        start = stringResource(R.string.start_failed),
    )

    suspend fun load() {
        busy = true
        val done = graph.invoke(SyncActions.MEMBERS)
        busy = false
        if (done !is Outcome.Done) {
            failure = sync.of(done)
            return
        }
        members = done.output.jsonObject["members"]?.jsonArray.orEmpty().map { it.jsonObject }.map {
            Member(it.text("id").orEmpty(), it.text("nickname").orEmpty(), it.text("leader") == "true", it.text("me") == "true", it.text("read_only") == "true")
        }
    }

    LaunchedEffect(project) {
        val opened = graph.open(project)
        if (opened !is Outcome.Done) {
            failure = texts.of(opened)
            return@LaunchedEffect
        }
        load()
        val id = (graph.invoke(Workspace.CURRENT) as? Outcome.Done)?.output?.jsonObject?.text("id") ?: return@LaunchedEffect
        graph.followTeam(id) { m ->
            when (m.text("type")) {
                "hello" -> {
                    val now = m["online"]?.jsonArray.orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet()
                    withContext(Dispatchers.Main) { online = now }
                }
                "presence" -> {
                    val who = m.text("member") ?: return@followTeam
                    val on = m["online"] == JsonPrimitive(true)
                    withContext(Dispatchers.Main) {
                        online = online.orEmpty().let { if (on) it + who else it - who }
                        // Someone not on the list yet, as from a server that does not say who joined: the list again.
                        if (on && members?.none { it.id == who } == true) load()
                    }
                }
                "members_changed" -> withContext(Dispatchers.Main) { load() }
                // Out of reach: who is on is not known again until the next hello.
                SyncActions.LIVE_LOST -> withContext(Dispatchers.Main) { online = null }
            }
        }
    }

    // The read-only preset on one member, or off (ADR 0009); the role is made the first time, under the name the user reads.
    val readOnlyName = stringResource(R.string.role_read_only)
    fun readOnly(member: Member, on: Boolean) = scope.launch {
        busy = true
        val done = graph.invoke(SyncActions.MEMBER_READ_ONLY, buildJsonObject { put("member", member.id); put("on", on); put("name", readOnlyName) })
        busy = false
        if (done is Outcome.Done) load() else failure = sync.of(done)
    }

    // An action on one member, then the list as the server has it after.
    fun act(action: String, member: Member) = scope.launch {
        busy = true
        val done = graph.invoke(action, buildJsonObject { put("member", member.id) })
        busy = false
        // The list again once it changed; a failure stays said as it is.
        if (done is Outcome.Done) load() else failure = sync.of(done)
    }

    fun issueTransfer(member: Member) = scope.launch {
        busy = true
        val done = graph.invoke(SyncActions.TRANSFER, buildJsonObject { put("member", member.id) })
        busy = false
        if (done is Outcome.Done) transfer = done.output.jsonObject else failure = sync.of(done)
    }

    // The leader acts on the others; the list says who leads.
    val leads = members?.any { it.me && it.leader } == true
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.team_members)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
                },
                actions = {
                    if (busy) CircularProgressIndicator(Modifier.padding(end = 16.dp).size(24.dp), strokeWidth = 3.dp)
                    HelpButton(Help.MEMBERS)
                },
            )
        },
    ) { padding ->
        val clear = ListItemDefaults.colors(containerColor = Color.Transparent)
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            items(members.orEmpty(), key = { it.id }) { member ->
                ListItem(
                    headlineContent = { Text(member.nickname) },
                    supportingContent = listOfNotNull(
                        stringResource(R.string.team_leader_tag).takeIf { member.leader },
                        stringResource(R.string.team_me_tag).takeIf { member.me },
                        stringResource(R.string.role_read_only).takeIf { member.readOnly },
                        stringResource(R.string.team_online_tag).takeIf { online?.contains(member.id) == true },
                    ).joinToString(" · ").takeIf { it.isNotEmpty() }?.let { tags -> { Text(tags) } },
                    // On now: the person in the theme's colour, else muted.
                    leadingContent = {
                        Icon(Icons.Rounded.Person, null, tint = if (online?.contains(member.id) == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    },
                    trailingContent = if (leads && !member.me) {
                        {
                            Box(contentAlignment = Alignment.Center) {
                                IconButton(onClick = { menuOf = member.id }, enabled = !busy) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.files_more)) }
                                DropdownMenu(expanded = menuOf == member.id, onDismissRequest = { menuOf = null }) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.team_hand_over)) },
                                        onClick = { menuOf = null; handingTo = member },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(if (member.readOnly) R.string.team_unset_read_only else R.string.team_set_read_only)) },
                                        onClick = { menuOf = null; readOnly(member, !member.readOnly) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.team_issue_transfer)) },
                                        onClick = { menuOf = null; issueTransfer(member) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.team_remove), color = MaterialTheme.colorScheme.error) },
                                        onClick = { menuOf = null; removing = member },
                                    )
                                }
                            }
                        }
                    } else {
                        null
                    },
                    colors = clear,
                )
            }
        }
    }

    handingTo?.let { member ->
        AppDialog(
            onDismissRequest = { handingTo = null },
            title = { Text(stringResource(R.string.team_hand_over_to, member.nickname)) },
            confirmButton = {
                TextButton(onClick = {
                    handingTo = null
                    act(SyncActions.HAND_OVER, member)
                }) { Text(stringResource(R.string.team_hand_over_action)) }
            },
            dismissButton = { TextButton(onClick = { handingTo = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    removing?.let { member ->
        AppDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.team_remove_title, member.nickname)) },
            text = { Text(stringResource(R.string.team_remove_body)) },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    act(SyncActions.REMOVE_MEMBER, member)
                }) { Text(stringResource(R.string.team_remove), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    transfer?.let { t ->
        val until = t.text("expires_at")?.let { at ->
            runCatching { java.time.Instant.parse(at).atZone(java.time.ZoneId.systemDefault()).toLocalTime().withNano(0).withSecond(0).toString() }.getOrNull()
        }
        // What the member's lost phone had not sent is beyond reach: nothing to say about it here.
        TransferDialog(
            code = t.text("code").orEmpty(),
            until = until,
            server = t.text("server").orEmpty(),
            fingerprint = t.text("fingerprint"),
            unsent = 0,
            onDismiss = { transfer = null },
        )
    }
    failure?.let { message ->
        AppDialog(
            onDismissRequest = { failure = null },
            confirmButton = { TextButton(onClick = { failure = null }) { Text(stringResource(R.string.ok)) } },
            text = { Text(message) },
        )
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
