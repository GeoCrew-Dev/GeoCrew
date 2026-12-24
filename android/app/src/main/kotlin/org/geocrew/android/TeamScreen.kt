package org.geocrew.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.GroupOff
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.core.sync.Releases
import org.geocrew.storage.SyncActions

/**
 * The team a project syncs with (ADR 0008), on a page of its own, opened from
 * the project's settings or the map's menu: sharing the project, or, once
 * shared, its server, syncing, what the team left to settle, inviting,
 * switching phones, and leaving or ending the team. Everything goes through
 * actions (ADR 0010).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TeamScreen(
    graph: AppGraph,
    project: String,
    onBack: () -> Unit,
    onMembers: () -> Unit,
    onConflicts: () -> Unit,
    onSameNames: () -> Unit,
    onRejected: () -> Unit,
    onTasks: () -> Unit,
    onReviews: () -> Unit,
    onStats: () -> Unit,
    onDesktop: () -> Unit,
    // The project is gone from the phone: an online one, deleted on leaving (ADR 0018).
    onGone: () -> Unit,
) {
    // The team the project syncs with (sync.status), its invite code when this member may invite, and what is under way.
    var team by remember { mutableStateOf<JsonObject?>(null) }
    var invite by remember { mutableStateOf<String?>(null) }
    // This app's version, to tell a team to update together; none for a development build (versionCode 1).
    val appVersion = LocalContext.current.let { c ->
        remember { c.packageManager.getPackageInfo(c.packageName, 0).takeIf { it.longVersionCode > 1 }?.versionName }
    }
    var sharing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var shownInvite by remember { mutableStateOf<String?>(null) }
    var keyToCheck by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    // What the share dialog had, should the user go back to it from checking the server's key.
    var shareDraft by remember { mutableStateOf<ShareDraft?>(null) }
    var leaving by remember { mutableStateOf(false) }
    // The leader ends the team rather than leaving it: the workspace archived.
    var dissolving by remember { mutableStateOf(false) }
    // Leaving or dissolving found no server: this phone may let go of the team all the same.
    var unreachable by remember { mutableStateOf(false) }
    // The members the leader may hand the lead to, by id and nickname, once listed.
    var successors by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    // A transfer code issued: the code, until when, the server and its pinned key.
    var transfer by remember { mutableStateOf<JsonObject?>(null) }
    // Where members keep the team, shown to pick from (the leader) or to read.
    var typeShown by remember { mutableStateOf(false) }
    var leaseShown by remember { mutableStateOf(false) }
    // The team's AI model service as the server tells it, once asked for (protocol v1 13).
    var teamAi by remember { mutableStateOf<JsonObject?>(null) }
    // The server's key changed (ADR 0014): the key it shows now, once read; "" while it is read.
    var newKey by remember { mutableStateOf<String?>(null) }
    // The server is somewhere else now: its new address asked for.
    var serverMoved by rememberSaveable { mutableStateOf(false) }
    // The team let go of from here: opened again for everyone, or given up, once confirmed.
    var reopening by rememberSaveable { mutableStateOf(false) }
    var forgetting by rememberSaveable { mutableStateOf(false) }
    var aiRecord by remember { mutableStateOf(false) }
    // Said, and then home: the online project is gone from the phone.
    var gone by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var failure by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val sync = syncTexts()
    val dissolvedText = stringResource(R.string.sync_archived)
    val noInviteText = stringResource(R.string.team_invite_none)
    val texts = FailureTexts(
        unsaved = stringResource(R.string.failure_unsaved),
        failed = failures(),
        start = stringResource(R.string.start_failed),
    )

    LaunchedEffect(project) {
        val opened = graph.open(project)
        if (opened !is Outcome.Done) {
            failure = texts.of(opened)
            return@LaunchedEffect
        }
        team = (graph.invoke(SyncActions.STATUS) as? Outcome.Done)?.output?.jsonObject
    }

    // The invite code from the server, asked for when wanted: actions run one at a time, and a server out of reach
    // would hold the others up for as long as the call waits.
    fun showInvite() = scope.launch {
        invite?.let { shownInvite = it; return@launch }
        busy = true
        val done = graph.invoke(SyncActions.INVITE)
        busy = false
        when (done) {
            is Outcome.Done -> done.output.jsonObject.text("invite_code").let { code ->
                if (code == null) failure = noInviteText else { invite = code; shownInvite = code }
            }
            else -> failure = sync.of(done)
        }
    }

    // Sends the project's saved edits and brings in the team's; the counts come again after.
    fun syncNow() = scope.launch {
        busy = true
        val done = graph.sync()
        busy = false
        // The project was closed, or left its team, meanwhile.
        if (overtaken(done)) return@launch
        // The team let this phone go, and the online project went with it (ADR 0018).
        if (done is Outcome.Failed && done.code in setOf(SyncActions.REMOVED, SyncActions.DISSOLVED, SyncActions.REMOVED_KEPT, SyncActions.DISSOLVED_KEPT)) {
            gone = sync.of(done)
            return@launch
        }
        // The server shows another key: what it shows now, to check with the leader (ADR 0014).
        if (done is Outcome.Failed && done.code == SyncActions.KEY_CHANGED) {
            // Read whatever vouches for it: a server moved to a certificate an authority vouches for is checked the same way.
            val server = team?.text("server")
            if (server != null) {
                newKey = ""
                val key = graph.invoke(SyncActions.KEY, buildJsonObject { put("server", server) })
                val fingerprint = ((key as? Outcome.Done)?.output as? JsonObject)?.text("fingerprint")
                if (fingerprint != null) {
                    newKey = fingerprint
                    return@launch
                }
                newKey = null
            }
            failure = sync.of(done)
            return@launch
        }
        failure = when {
            done !is Outcome.Done -> sync.of(done)
            done.output.jsonObject.text("archived") == "true" -> dissolvedText
            else -> renamedFields(context, done.output.jsonObject)
        }
        team = (graph.invoke(SyncActions.STATUS) as? Outcome.Done)?.output?.jsonObject
    }

    // A transfer code for this member's next phone (protocol v1 5.3).
    fun issueTransfer() = scope.launch {
        busy = true
        val done = graph.invoke(SyncActions.TRANSFER)
        busy = false
        if (done is Outcome.Done) transfer = done.output.jsonObject else failure = sync.of(done)
    }

    // The team left: the project stays here as this phone's own.
    fun leave() = scope.launch {
        busy = true
        val online = team?.text("online") == "true"
        val done = graph.invoke(SyncActions.LEAVE)
        busy = false
        if (done is Outcome.Done && online) return@launch onGone()
        // The leader, not known here yet, is told to hand over first; the status then offers it.
        if (done is Outcome.Failed && done.code == SyncActions.OFFLINE) unreachable = true else if (done !is Outcome.Done) failure = sync.of(done)
        team = (graph.invoke(SyncActions.STATUS) as? Outcome.Done)?.output?.jsonObject
    }

    // The team let go of on this phone only: the server is not asked, and this phone's member stays there.
    fun leaveHere() = scope.launch {
        busy = true
        val online = team?.text("online") == "true"
        val done = graph.invoke(SyncActions.LEAVE, buildJsonObject { put("here_only", true) })
        busy = false
        if (done is Outcome.Done && online) return@launch onGone()
        if (done !is Outcome.Done) failure = sync.of(done)
        team = (graph.invoke(SyncActions.STATUS) as? Outcome.Done)?.output?.jsonObject
    }

    // The members as the server lists them now, for the leader to pick who leads next.
    fun listSuccessors() = scope.launch {
        busy = true
        val done = graph.invoke(SyncActions.MEMBERS)
        busy = false
        if (done !is Outcome.Done) {
            failure = sync.of(done)
            return@launch
        }
        successors = done.output.jsonObject["members"]?.jsonArray.orEmpty().map { it.jsonObject }
            .filter { it.text("me") != "true" }
            .map { it.text("id").orEmpty() to it.text("nickname").orEmpty() }
    }

    fun handOver(member: String) = scope.launch {
        busy = true
        val done = graph.invoke(SyncActions.HAND_OVER, buildJsonObject { put("member", member) })
        busy = false
        if (done !is Outcome.Done) failure = sync.of(done)
        team = (graph.invoke(SyncActions.STATUS) as? Outcome.Done)?.output?.jsonObject
    }

    // The team ended: members keep their projects and send nothing more; this one stays here as this phone's own.
    fun dissolve() = scope.launch {
        busy = true
        val done = graph.invoke(SyncActions.DISSOLVE)
        busy = false
        if (done is Outcome.Failed && done.code == SyncActions.OFFLINE) unreachable = true else if (done !is Outcome.Done) failure = sync.of(done)
        team = (graph.invoke(SyncActions.STATUS) as? Outcome.Done)?.output?.jsonObject
    }

    // Back to the team this phone let go of, dissolved or only disconnected: tied again, then synced.
    val signedOut = stringResource(R.string.team_back_out)
    val dissolvedByLeader = stringResource(R.string.team_back_dissolved)
    fun backToTeam() = scope.launch {
        busy = true
        val done = graph.invoke(SyncActions.BACK)
        busy = false
        team = (graph.invoke(SyncActions.STATUS) as? Outcome.Done)?.output?.jsonObject
        if (done is Outcome.Done) syncNow() else failure = (done as? Outcome.Failed)?.let {
            when (it.code) {
                "unauthorized", "not_found", "forbidden" -> signedOut
                SyncActions.DISSOLVED -> dissolvedByLeader
                else -> null
            }
        } ?: sync.of(done)
    }

    fun forgetTeam() = scope.launch {
        busy = true
        val done = graph.invoke(SyncActions.FORGET)
        busy = false
        if (done !is Outcome.Done) failure = sync.of(done)
        team = (graph.invoke(SyncActions.STATUS) as? Outcome.Done)?.output?.jsonObject
    }

    // The workspace type and the keep lease, set by the leader (ADR 0019).
    fun setting(action: String, params: kotlinx.serialization.json.JsonObject) = scope.launch {
        busy = true
        val done = graph.invoke(action, params)
        busy = false
        if (done !is Outcome.Done) failure = sync.of(done)
        team = (graph.invoke(SyncActions.STATUS) as? Outcome.Done)?.output?.jsonObject
    }

    fun share(server: String, name: String, nickname: String, type: String, pin: String?) = scope.launch {
        busy = true
        val params = buildJsonObject {
            put("server", server)
            pin?.let { put("pin", it) }
            put("name", name)
            put("nickname", nickname)
            put("device", deviceName())
            put("type", type)
        }
        val done = graph.invoke(SyncActions.SHARE, params)
        busy = false
        when (done) {
            is Outcome.Done -> {
                invite = done.output.jsonObject.text("invite_code")
                shownInvite = invite
            }
            else -> failure = sync.of(done)
        }
        team = (graph.invoke(SyncActions.STATUS) as? Outcome.Done)?.output?.jsonObject
    }

    // The server's key first: one no certificate authority vouches for is checked with the leader's, then pinned.
    fun checkThenShare(server: String, name: String, nickname: String, type: String) = scope.launch {
        busy = true
        val key = checkKey(graph, server)
        busy = false
        when (key) {
            KeyCheck.Vouched -> share(server, name, nickname, type, null)
            is KeyCheck.Ask -> keyToCheck = key.fingerprint to { share(server, name, nickname, type, key.fingerprint) }
            is KeyCheck.Failed -> failure = sync.of(key.outcome)
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.team_section)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
                },
                actions = { HelpButton(Help.TEAM) },
            )
        },
    ) { padding ->
        // List items take the screen's own colour, so the page has no bands.
        val clear = ListItemDefaults.colors(containerColor = Color.Transparent)
        val progress: @Composable () -> Unit = { if (busy) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp) }
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            val left = team?.text("left")
            if (left != null) {
                item(key = "back") {
                    ListItem(
                        headlineContent = { Text(stringResource(if (left == "dissolved") R.string.team_reopen else R.string.team_back)) },
                        supportingContent = {
                            Text(stringResource(if (left == "dissolved") R.string.team_reopen_body else R.string.team_back_body) + "\n" + team?.text("left_server").orEmpty())
                        },
                        leadingContent = { Icon(Icons.Rounded.GroupAdd, null) },
                        trailingContent = progress,
                        colors = clear,
                        modifier = Modifier.clickable(enabled = !busy) { if (left == "dissolved") reopening = true else backToTeam() },
                    )
                }
                item(key = "forget") {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.team_forget)) },
                        supportingContent = { Text(stringResource(R.string.team_forget_body)) },
                        leadingContent = { Icon(Icons.Rounded.LinkOff, null) },
                        colors = clear,
                        modifier = Modifier.clickable(enabled = !busy) { forgetting = true },
                    )
                }
            } else if (!team.flag("linked")) {
                item {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.team_share)) },
                        leadingContent = { Icon(Icons.Rounded.GroupAdd, null) },
                        trailingContent = progress,
                        colors = clear,
                        modifier = Modifier.clickable(enabled = !busy && team != null) { shareDraft = null; sharing = true },
                    )
                }
            } else {
                // First what waits for the user, or on a small screen it is found only by scrolling.
                // Conflicts the team's edits left (protocol v1 6.5), to settle one by one.
                (team?.number("conflicts") ?: 0).takeIf { it > 0 }?.let { open ->
                    item {
                        ListItem(
                            headlineContent = { Text(stringResource(R.string.conflicts)) },
                            supportingContent = { Text(pluralStringResource(R.plurals.conflicts_open, open, open)) },
                            leadingContent = { Icon(Icons.Rounded.Warning, null) },
                            colors = clear,
                            modifier = Modifier.clickable(enabled = !busy, onClick = onConflicts),
                        )
                    }
                }
                // Changes the server refused (protocol v1 4.6), to send again or give up.
                (team?.number("rejected") ?: 0).takeIf { it > 0 }?.let { refused ->
                    item {
                        ListItem(
                            headlineContent = { Text(stringResource(R.string.rejected_title)) },
                            supportingContent = { Text(pluralStringResource(R.plurals.rejected_count, refused, refused)) },
                            leadingContent = { Icon(Icons.Rounded.CloudOff, null) },
                            colors = clear,
                            modifier = Modifier.clickable(enabled = !busy, onClick = onRejected),
                        )
                    }
                }
                // Files the server refused as over its limit (protocol v1 9.2): said once, not counted as waiting.
                (team?.number("too_large") ?: 0).takeIf { it > 0 }?.let { big ->
                    item {
                        val limit = team?.text("max_file_size")?.toLongOrNull() ?: 0
                        ListItem(
                            headlineContent = { Text(pluralStringResource(R.plurals.team_too_large, big, big, sizeLimit(limit))) },
                            leadingContent = { Icon(Icons.Rounded.Block, null) },
                            colors = clear,
                        )
                    }
                }
                item {
                    val serverVersion = team?.text("server_version")
                    // The leader's phone is the server itself (ADR 0021): that is always here.
                    val canMove = team != null && team?.text("server") != HERE
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.team_server)) },
                        supportingContent = {
                            Column {
                                Text(team?.text("server").orEmpty())
                                if (canMove) Text(stringResource(R.string.team_server_moved_hint))
                                // Before 1.0, a team updates together (protocol/docs/releases.md section 6).
                                if (serverVersion != null && appVersion != null && Releases.sameSeries(appVersion, serverVersion) == false) {
                                    Text(
                                        stringResource(R.string.team_update_together, serverVersion, appVersion),
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        },
                        leadingContent = { Icon(Icons.Rounded.Dns, null) },
                        colors = clear,
                        modifier = if (canMove) Modifier.clickable(enabled = !busy) { serverMoved = true } else Modifier,
                    )
                }
                team?.text("fingerprint")?.let { fingerprint ->
                    item {
                        ListItem(
                            headlineContent = { Text(stringResource(R.string.team_fingerprint)) },
                            supportingContent = { Text(grouped(fingerprint), fontFamily = FontFamily.Monospace) },
                            leadingContent = { Icon(Icons.Rounded.Key, null) },
                            colors = clear,
                        )
                    }
                }
                item {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.team_sync_now)) },
                        supportingContent = { Text(teamState(team)) },
                        leadingContent = { Icon(Icons.Rounded.Sync, null) },
                        trailingContent = progress,
                        colors = clear,
                        modifier = Modifier.clickable(enabled = !busy) { syncNow() },
                    )
                }
                item { StayConnected(graph, team, enabled = !busy, colors = clear) { on -> setting(SyncActions.BACKGROUND, buildJsonObject { put("on", on) }) } }
                // What the members were given to do (protocol v1 14).
                item {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.task_title)) },
                        leadingContent = { Icon(Icons.Rounded.Checklist, null) },
                        colors = clear,
                        modifier = Modifier.clickable(enabled = !busy, onClick = onTasks),
                    )
                }
                // Which features passed the team's review (protocol v1 15).
                item {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.review_title)) },
                        leadingContent = { Icon(Icons.Rounded.Verified, null) },
                        colors = clear,
                        modifier = Modifier.clickable(enabled = !busy, onClick = onReviews),
                    )
                }
                // What everyone collected (protocol v1 16).
                item {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.stats_title)) },
                        leadingContent = { Icon(Icons.Rounded.BarChart, null) },
                        colors = clear,
                        modifier = Modifier.clickable(enabled = !busy, onClick = onStats),
                    )
                }
                // Points two members gave the same name.
                item {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.same_names_title)) },
                        leadingContent = { Icon(Icons.Rounded.ContentCopy, null) },
                        colors = clear,
                        modifier = Modifier.clickable(enabled = !busy, onClick = onSameNames),
                    )
                }
                // The team's data in QGIS on a computer (protocol v1 17).
                item {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.desktop_title)) },
                        leadingContent = { Icon(Icons.Rounded.Computer, null) },
                        colors = clear,
                        modifier = Modifier.clickable(enabled = !busy, onClick = onDesktop),
                    )
                }
                // The workspace type (ADR 0019): the leader picks, the others see it.
                item {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.team_type)) },
                        supportingContent = { Text(team?.text("type")?.let { stringResource(workspaceTypeName(it)) } ?: "—") },
                        leadingContent = { Icon(Icons.Rounded.Tune, null) },
                        colors = clear,
                        modifier = Modifier.clickable(enabled = !busy) { typeShown = true },
                    )
                }
                // Rows kept only while in the team go after so many days without the server (protocol v1 4.9).
                if (team?.text("type") == "collab" || team?.text("type") == "custom") {
                    item {
                        val days = team?.text("keep_lease_days")?.toIntOrNull() ?: 3
                        ListItem(
                            headlineContent = { Text(stringResource(R.string.team_lease)) },
                            supportingContent = { Text(if (days == 0) stringResource(R.string.team_lease_off) else pluralStringResource(R.plurals.team_lease_after, days, days)) },
                            leadingContent = { Icon(Icons.Rounded.Timer, null) },
                            colors = clear,
                            modifier = Modifier.clickable(enabled = !busy) { leaseShown = true },
                        )
                    }
                }
                // The team's AI model service: asked for when wanted, as the invite code is.
                item {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.ai_team_title)) },
                        leadingContent = { Icon(Icons.Rounded.AutoAwesome, null) },
                        colors = clear,
                        modifier = Modifier.clickable(enabled = !busy) {
                            scope.launch {
                                busy = true
                                val done = graph.invoke(SyncActions.TEAM_AI)
                                busy = false
                                if (done is Outcome.Done) teamAi = done.output.jsonObject else failure = sync.of(done)
                            }
                        },
                    )
                }
                item {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.team_members)) },
                        leadingContent = { Icon(Icons.Rounded.Groups, null) },
                        colors = clear,
                        modifier = Modifier.clickable(enabled = !busy, onClick = onMembers),
                    )
                }
                item {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.team_invite)) },
                        supportingContent = invite?.let { code -> { Text(code) } },
                        leadingContent = { Icon(Icons.Rounded.PersonAdd, null) },
                        colors = clear,
                        modifier = Modifier.clickable(enabled = !busy) { showInvite() },
                    )
                }
                item {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.team_transfer)) },
                        leadingContent = { Icon(Icons.Rounded.Smartphone, null) },
                        colors = clear,
                        modifier = Modifier.clickable(enabled = !busy) { issueTransfer() },
                    )
                }
                // Leaving is a right no setting takes away (protocol v1 5.2); the project stays here. The leader of a team
                // still open hands it over first, or ends it.
                val leads = team?.text("leader") == "true" && team?.text("archived") != "true"
                if (leads) {
                    item {
                        ListItem(
                            headlineContent = { Text(stringResource(R.string.team_hand_over)) },
                            leadingContent = { Icon(Icons.Rounded.SwapHoriz, null) },
                            colors = clear,
                            modifier = Modifier.clickable(enabled = !busy) { listSuccessors() },
                        )
                    }
                }
                item {
                    if (leads) {
                        ListItem(
                            headlineContent = { Text(stringResource(R.string.team_dissolve), color = MaterialTheme.colorScheme.error) },
                            leadingContent = { Icon(Icons.Rounded.GroupOff, null, tint = MaterialTheme.colorScheme.error) },
                            colors = clear,
                            modifier = Modifier.clickable(enabled = !busy) { dissolving = true },
                        )
                    } else {
                        ListItem(
                            headlineContent = { Text(stringResource(R.string.team_leave), color = MaterialTheme.colorScheme.error) },
                            leadingContent = { Icon(Icons.AutoMirrored.Rounded.Logout, null, tint = MaterialTheme.colorScheme.error) },
                            colors = clear,
                            modifier = Modifier.clickable(enabled = !busy) { leaving = true },
                        )
                    }
                }
            }
        }
    }

    transfer?.let { t ->
        val until = t.text("expires_at")?.let { at ->
            runCatching { java.time.Instant.parse(at).atZone(java.time.ZoneId.systemDefault()).toLocalTime().withNano(0).withSecond(0).toString() }.getOrNull()
        }
        TransferDialog(
            code = t.text("code").orEmpty(),
            until = until,
            server = t.text("server").orEmpty(),
            fingerprint = t.text("fingerprint"),
            // What a sync sends first; the refused changes it does not send stay listed in their own row.
            unsent = listOf("waiting", "files", "structure").sumOf { team?.number(it) ?: 0 },
            onDismiss = { transfer = null },
        )
    }
    if (leaving) {
        // What has not reached the team yet does not after leaving: said, with how much.
        val unsent = listOf("waiting", "rejected", "files", "structure").sumOf { team?.number(it) ?: 0 }
        AppDialog(
            onDismissRequest = { leaving = false },
            title = { Text(stringResource(R.string.team_leave_title)) },
            text = {
                Text(
                    listOfNotNull(
                        stringResource(
                            when {
                                team?.text("online") != "true" -> R.string.team_leave_body
                                team?.text("keeps_after_leaving") == "true" -> R.string.team_leave_keeps_own
                                else -> R.string.team_leave_online_body
                            },
                        ),
                        if (unsent > 0) pluralStringResource(R.plurals.team_leave_unsent, unsent, unsent) else null,
                    ).joinToString("\n"),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    leaving = false
                    // The leader of a team already dissolved cannot hand over: the archived team is let go of as on dissolving.
                    if (team?.text("leader") == "true" && team?.text("archived") == "true") dissolve() else leave()
                }) { Text(stringResource(R.string.team_leave_action), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { leaving = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (unreachable) {
        AppDialog(
            onDismissRequest = { unreachable = false },
            title = { Text(stringResource(R.string.sync_offline)) },
            text = { Text(stringResource(if (team?.text("leader") == "true") R.string.team_leave_here_leader else R.string.team_leave_here_body)) },
            confirmButton = {
                TextButton(onClick = {
                    unreachable = false
                    leaveHere()
                }) { Text(stringResource(R.string.team_leave_here), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { unreachable = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    successors?.let { members ->
        HandOverDialog(
            members = members,
            onDismiss = { successors = null },
            onHandOver = { member ->
                successors = null
                handOver(member)
            },
        )
    }
    if (dissolving) {
        val unsent = listOf("waiting", "rejected", "files", "structure").sumOf { team?.number(it) ?: 0 }
        AppDialog(
            onDismissRequest = { dissolving = false },
            title = { Text(stringResource(R.string.team_dissolve_title)) },
            text = {
                Text(
                    listOfNotNull(
                        stringResource(R.string.team_dissolve_body),
                        if (unsent > 0) pluralStringResource(R.plurals.team_dissolve_unsent, unsent, unsent) else null,
                    ).joinToString("\n"),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    dissolving = false
                    dissolve()
                }) { Text(stringResource(R.string.team_dissolve_action), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { dissolving = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (reopening) {
        AppDialog(
            onDismissRequest = { reopening = false },
            title = { Text(stringResource(R.string.team_reopen)) },
            text = { Text(stringResource(R.string.team_reopen_sure)) },
            confirmButton = { TextButton(onClick = { reopening = false; backToTeam() }) { Text(stringResource(R.string.team_reopen_action)) } },
            dismissButton = { TextButton(onClick = { reopening = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (forgetting) {
        AppDialog(
            onDismissRequest = { forgetting = false },
            title = { Text(stringResource(R.string.team_forget)) },
            text = { Text(stringResource(R.string.team_forget_sure)) },
            confirmButton = {
                TextButton(onClick = { forgetting = false; forgetTeam() }) { Text(stringResource(R.string.team_forget_action), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { forgetting = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (sharing) {
        ShareDialog(
            project = project,
            onDismiss = { sharing = false; shareDraft = null },
            draft = shareDraft,
            onShare = { server, name, nickname, type ->
                sharing = false
                shareDraft = ShareDraft(server, name, nickname, type)
                checkThenShare(server, name, nickname, type)
            },
        )
    }
    keyToCheck?.let { (fingerprint, go) ->
        // Not checked yet: back to what was filled in, not to nothing.
        KeyDialog(fingerprint, onDismiss = { keyToCheck = null; sharing = shareDraft != null }, onConfirm = { keyToCheck = null; shareDraft = null; go() })
    }
    shownInvite?.let { code -> InviteDialog(code, onDismiss = { shownInvite = null }) }
    // Only the leader of a team still open changes these; the others read them.
    val leads = team?.text("leader") == "true" && team?.text("archived") != "true"
    teamAi?.let { ai ->
        val leadsHere = team?.text("leader") == "true" && team?.text("archived") != "true"
        TeamAiDialog(ai, leadsHere, onDismiss = { teamAi = null }, onLogs = { aiRecord = true }, onSave = { settings, record ->
            scope.launch {
                busy = true
                var done = settings?.let { graph.invoke(SyncActions.TEAM_AI_SET, it) }
                if ((done == null || done is Outcome.Done) && record != null) done = graph.invoke(SyncActions.TEAM_AI_LOGGING, record)
                busy = false
                if (done == null || done is Outcome.Done) teamAi = null else failure = sync.of(done)
            }
        })
    }
    if (serverMoved) {
        ServerMoveDialog(graph, team?.text("server").orEmpty(), team?.text("fingerprint"), onDismiss = { serverMoved = false }, onMoved = {
            serverMoved = false
            syncNow()
        })
    }
    if (aiRecord) AiRecordDialog(graph, onDismiss = { aiRecord = false })
    newKey?.let { key ->
        KeyChangedDialog(team?.text("fingerprint"), key.ifEmpty { null }, onDismiss = { newKey = null }, onConfirm = {
            newKey = null
            scope.launch {
                busy = true
                val done = graph.invoke(SyncActions.REPIN, buildJsonObject { put("fingerprint", key) })
                busy = false
                if (done is Outcome.Done) syncNow() else failure = sync.of(done)
            }
        })
    }
    if (typeShown) {
        val current = team?.text("type")
        TypeDialog(
            current,
            onDismiss = { typeShown = false },
            onPick = if (leads) { choice -> typeShown = false; if (choice != current) setting(SyncActions.WORKSPACE_TYPE, buildJsonObject { put("type", choice) }) } else null,
        )
    }
    if (leaseShown) {
        LeaseDialog(
            team?.text("keep_lease_days")?.toIntOrNull() ?: 3,
            onDismiss = { leaseShown = false },
            onSet = if (leads) { days -> leaseShown = false; setting(SyncActions.KEEP_LEASE, buildJsonObject { put("days", days) }) } else null,
        )
    }
    failure?.let { message ->
        AppDialog(
            onDismissRequest = { failure = null },
            confirmButton = { TextButton(onClick = { failure = null }) { Text(stringResource(R.string.ok)) } },
            text = { Text(message) },
        )
    }
    gone?.let { message ->
        AppDialog(
            onDismissRequest = onGone,
            confirmButton = { TextButton(onClick = onGone) { Text(stringResource(R.string.ok)) } },
            text = { Text(message) },
        )
    }
}

/**
 * Where a linked project stands with its team, as sync.status has it ([team]):
 * what still waits to go or was refused, or up to date; a dissolved team said
 * first.
 */
@Composable
internal fun teamState(team: JsonObject?): String {
    val waiting = team?.number("waiting") ?: 0
    val rejected = team?.number("rejected") ?: 0
    val files = team?.number("files") ?: 0
    val structure = team?.number("structure") ?: 0
    val state = listOfNotNull(
        pluralStringResource(R.plurals.team_structure, structure, structure).takeIf { structure > 0 },
        pluralStringResource(R.plurals.team_waiting, waiting, waiting).takeIf { waiting > 0 },
        pluralStringResource(R.plurals.team_rejected, rejected, rejected).takeIf { rejected > 0 },
        pluralStringResource(R.plurals.team_files, files, files).takeIf { files > 0 },
        stringResource(R.string.team_files_wifi).takeIf { team?.text("for_wifi") == "true" },
    ).joinToString(" · ").ifEmpty { stringResource(R.string.team_up_to_date) }
    return if (team?.text("archived") == "true") stringResource(R.string.sync_archived) + " · " + state else state
}

/**
 * A size limit as people say it: in the largest unit of 1024 it is at least
 * one of, whole when it is, otherwise to one place ("1 GB", "1.5 GB").
 */
internal fun sizeLimit(bytes: Long): String {
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.coerceAtLeast(0).toDouble()
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    val rounded = Math.round(value * 10) / 10.0
    val number = if (rounded == Math.floor(rounded)) rounded.toLong().toString() else String.format(java.util.Locale.ROOT, "%.1f", rounded)
    return "$number ${units[unit]}"
}

private fun JsonObject?.flag(key: String): Boolean = (this?.get(key) as? JsonPrimitive)?.contentOrNull == "true"

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.number(key: String): Int? = (this[key] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
