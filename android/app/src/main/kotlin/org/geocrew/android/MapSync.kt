package org.geocrew.android

import android.location.Location
import android.os.SystemClock
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.storage.SyncActions
import org.geocrew.storage.Workspace
import org.maplibre.android.maps.MapView
import org.maplibre.android.style.sources.GeoJsonSource

/** What a sync asked for from the map says. */
internal class MapSyncTexts(
    val synced: String,
    val sentOnly: String,
    val dissolved: String,
    val movedOnline: String,
    val movedLocal: String,
    val keyChanged: String,
    val keyCheck: String,
    val view: String,
)

@Composable
internal fun mapSyncTexts() = MapSyncTexts(
    synced = stringResource(R.string.team_synced),
    sentOnly = stringResource(R.string.team_sent_only),
    dissolved = stringResource(R.string.sync_archived),
    movedOnline = stringResource(R.string.sync_moved_online),
    movedLocal = stringResource(R.string.sync_moved_local),
    keyChanged = stringResource(R.string.sync_key_changed),
    keyCheck = stringResource(R.string.map_key_check),
    view = stringResource(R.string.conflicts_view),
)

/**
 * The sync of the project on the map ([data], [team]) with its team. [sync]
 * runs one, [invoke] an action; [failed] words why one did not go through,
 * [renamedIn] the fields that came in under another name, [conflictsOpen] how
 * many conflicts wait, with the way to them ([onConflicts]). [onMoved]: the
 * project went where the team now says members keep it; [onTeam] opens the
 * team's page.
 */
internal class MapSync(
    private val sync: suspend () -> Outcome,
    private val invoke: suspend (action: String, params: JsonObject) -> Outcome,
    private val data: MapProject,
    private val team: TeamState,
    private val edits: MapEdits,
    private val scope: CoroutineScope,
    private val snackbar: SnackbarHostState,
    private val texts: MapSyncTexts,
    private val failed: (Outcome) -> String,
    private val renamedIn: (JsonObject) -> String?,
    private val conflictsOpen: (Int) -> String,
    private val onMoved: () -> Unit,
    private val onConflicts: () -> Unit,
    private val onTeam: () -> Unit,
    /** Words for this many point names that members share, or null when that was said before; [onSameNames] shows them. */
    private val sameNames: (Int) -> String? = { null },
    private val onSameNames: () -> Unit = {},
) {
    /**
     * Sends the project's saved edits to its team and brings in the team's (ADR 0008): the map then shows what came in,
     * new layers too, open for editing like the others.
     * With [offlineSaid], a server out of reach is said so in a line, not as a failure: an online project's save or opening.
     * [quiet]: a sync the realtime channel asked for, which says only what is worth saying and no failure but losing the team.
     */
    fun now(offlineSaid: String? = null, quiet: Boolean = false) = scope.launch {
        // Not under once's lock: while the phone waits on the server, adding points, saving and the rest go on (ADR 0010).
        // One asked for while another is under way goes after it: that one may have sent what there was already, without
        // what was just saved. More than one waiting would do the same again.
        if (!quiet) {
            if (team.syncAsked) return@launch
            team.syncAsked = true
            team.syncShown = true
        } else {
            // Nor more than one of these: with a poor signal, a save after each point would put ten before the user's own.
            if (team.quietAsked || team.syncAsked) return@launch
            team.quietAsked = true
        }
        team.syncing.lock()
        try {
            if (quiet) {
                team.quietAsked = false
                // The user asked for one meanwhile: that does it all, and says what came of it.
                if (team.syncAsked) return@launch
            } else {
                team.syncAsked = false
            }
            val done = sync()
            // The map is shown anew only once no other operation is under way: one started while the sync waited finishes first.
            data.busy.withLock {
                when (done) {
                    is Outcome.Done -> show(done.output.jsonObject, quiet)
                    is Outcome.Failed -> said(done, offlineSaid, quiet)
                    else -> if (!quiet) data.failure = failed(done)
                }
            }
        } finally {
            team.syncShown = team.syncAsked
            team.syncing.unlock()
        }
    }

    private suspend fun show(out: JsonObject, quiet: Boolean) {
        (invoke(Workspace.CURRENT, NONE) as? Outcome.Done)?.let { edits.show(it.output.jsonObject) }
        for (name in data.layers.mapNotNull { it.name() }.filterNot { data.collections[it].flag("editing") }) {
            invoke(Editing.START, buildJsonObject { put("layer", name) })
        }
        edits.reload()
        val sent = (out["sent"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
        // Nothing comes in while edits are unsaved (pulled is null then): said so, not as nothing received.
        val pulled = (out["pulled"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
        val renamed = renamedIn(out)
        // A dissolved team takes nothing more: said first.
        val archived = (out["archived"] as? JsonPrimitive)?.contentOrNull == "true"
        // The project moved where the team now says members keep it (ADR 0018).
        val moved = when ((out["moved"] as? JsonPrimitive)?.contentOrNull) {
            "online" -> texts.movedOnline
            "local" -> texts.movedLocal
            else -> null
        }
        if (moved != null) onMoved()
        val said = listOfNotNull(
            if (archived) texts.dissolved else null,
            moved,
            if (pulled == null) texts.sentOnly.format(sent) else texts.synced.format(sent, pulled),
            renamed,
        ).joinToString(" · ")
        // Conflicts waiting are said with it (protocol v1 8.4), with the way to them.
        val open = (out["open_conflicts"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
        val received = (out["conflicts"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
        val same = (out["same_names"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()?.let(sameNames)
        if (quiet && !archived && moved == null && renamed == null && received == 0 && same == null) return
        scope.launch {
            if (open == 0 && same != null) {
                if (snackbar.showSnackbar("$said · $same", actionLabel = texts.view, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) onSameNames()
            } else if (open == 0) {
                snackbar.showSnackbar(said, duration = if (renamed == null) SnackbarDuration.Short else SnackbarDuration.Long)
            } else {
                val shown = listOfNotNull(said, conflictsOpen(open), same).joinToString(" · ")
                if (snackbar.showSnackbar(shown, actionLabel = texts.view, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) onConflicts()
            }
        }
    }

    private fun said(done: Outcome.Failed, offlineSaid: String?, quiet: Boolean) {
        when {
            // The project was closed, or left its team, while it waited.
            overtaken(done) -> {}
            done.code in setOf(SyncActions.REMOVED, SyncActions.DISSOLVED, SyncActions.REMOVED_KEPT, SyncActions.DISSOLVED_KEPT) -> team.gone = failed(done)
            // Said even after a quiet sync: nothing goes to the team until the new key is checked (ADR 0014).
            done.code == SyncActions.KEY_CHANGED -> scope.launch {
                snackbar.currentSnackbarData?.dismiss()
                if (snackbar.showSnackbar(texts.keyChanged, actionLabel = texts.keyCheck, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) onTeam()
            }
            quiet -> {}
            offlineSaid != null && done.code == SyncActions.OFFLINE ->
                scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(offlineSaid, duration = SnackbarDuration.Long) }
            else -> data.failure = failed(done)
        }
    }
}

/**
 * What the team's realtime channel does while the map is in front ([inFront]):
 * the team's changes come in, the teammates show where they are, and this
 * phone says where it is ([phone]) while sharing is on.
 */
@Composable
internal fun TeamLive(
    graph: AppGraph,
    mapView: MapView,
    data: MapProject,
    team: TeamState,
    sync: MapSync,
    inFront: Boolean,
    phone: () -> Location?,
    styleLoads: Int,
    pictures: StylePictures,
) {
    val density = LocalDensity.current.density
    val savedOfflineText = stringResource(R.string.saved_offline)
    val openedOfflineText = stringResource(R.string.online_opened_offline)

    // The team's realtime channel while the map is in front (protocol v1 10): when the team changed something, or this
    // phone's access did, it comes in quietly; reminders close together make one sync.
    LaunchedEffect(data.id, team.linked, inFront) {
        val id = data.id
        if (!team.linked || !inFront || id == null) return@LaunchedEffect
        val reminders = Channel<Unit>(Channel.CONFLATED)
        launch {
            for (r in reminders) {
                delay(LIVE_SETTLE_MS)
                // Another action or a sync under way would make this one give way, and the team's change would not come in: it waits.
                while (data.busy.isLocked || team.syncing.isLocked) delay(LIVE_SETTLE_MS)
                sync.now(quiet = true).join()
            }
        }
        graph.followTeam(id) { message ->
            when ((message["type"] as? JsonPrimitive)?.contentOrNull) {
                "changes", "access_changed", "workspace_changed" -> {
                    reminders.trySend(Unit)
                    // Which tasks a member sees goes by their roles too.
                    if ((message["type"] as? JsonPrimitive)?.contentOrNull == "access_changed") {
                        team.taskReminders.trySend(true)
                        team.reviewReminders.trySend(true)
                    }
                }
                "tasks_changed" -> team.taskReminders.trySend(false)
                "reviews_changed" -> team.reviewReminders.trySend(false)
                "hello" -> {
                    reminders.trySend(Unit)
                    team.taskReminders.trySend(false)
                    team.reviewReminders.trySend(false)
                    val self = (message["member"] as? JsonPrimitive)?.contentOrNull
                    val got = SystemClock.elapsedRealtime()
                    val seen = message["positions"]?.jsonArray.orEmpty().mapNotNull { (it as? JsonObject)?.let { o -> teamPosition(o, got) } }.filter { it.member != self }
                    withContext(Dispatchers.Main) {
                        team.me = self
                        team.teammates.clear()
                        seen.forEach { team.teammates[it.member] = it }
                    }
                }
                "position" -> teamPosition(message, SystemClock.elapsedRealtime())?.let { p -> withContext(Dispatchers.Main) { if (p.member != team.me) team.teammates[p.member] = p } }
                "position_stop" -> (message["member"] as? JsonPrimitive)?.contentOrNull?.let { m -> withContext(Dispatchers.Main) { team.teammates.remove(m) } }
            }
        }
    }

    // No team, no teammates: the dots go once the project is no longer a team's.
    LaunchedEffect(team.linked) { if (!team.linked) team.teammates.clear() }

    // Sharing stopped from the notification that says it goes on.
    LaunchedEffect(graph.settings.sharingTurns) { data.id?.let { team.sharing = team.linked && graph.settings.sharingPosition(it) } }

    // This phone's position to the team every few seconds while sharing is on and the map in front; said to stop when
    // turned off (protocol v1 10.3). Elsewhere it goes on only for a project that stays connected (TeamLineService).
    LaunchedEffect(team.sharing, team.linked, inFront) {
        if (!team.sharing || !team.linked || !inFront) return@LaunchedEffect
        while (true) {
            val id = data.id
            phone()?.let { at -> if (id != null) graph.lines.share(id, SHARE_EVERY_MS / 2) { positionMessage(at) } }
            delay(SHARE_EVERY_MS)
        }
    }

    // Teammates' positions on the map, greyed once old; looked at again each minute for that.
    LaunchedEffect(styleLoads, team.teammates.toMap()) {
        val style = mapView.awaitMap().style ?: return@LaunchedEffect
        while (true) {
            style.getSourceAs<GeoJsonSource>(TEAM_SOURCE)?.setGeoJson(teamGeoJson(team.teammates.values, Instant.now(), SystemClock.elapsedRealtime(), pictures.on(style), density).toString())
            delay(60_000)
        }
    }

    LaunchedEffect(team.comingIn) {
        if (team.comingIn) {
            team.comingIn = false
            // Opened with no signal, an online project has only what this phone had still to send.
            sync.now(offlineSaid = if (team.afterSave) savedOfflineText else openedOfflineText)
            team.afterSave = false
        }
    }

    // Saved in a project kept on the phone: teammates need not wait for the next sync. With no signal it stays on the
    // phone, as saved, and goes once the realtime channel is back.
    LaunchedEffect(team.toSend) {
        if (team.toSend) {
            team.toSend = false
            sync.now(quiet = true)
        }
    }
}

// How long a reminder from the realtime channel waits for others to come with it before the sync.
private const val LIVE_SETTLE_MS = 800L

private val NONE = JsonObject(emptyMap())

private fun JsonObject.name(): String? = text("name")

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject?.flag(name: String): Boolean = (this?.get(name) as? JsonPrimitive)?.booleanOrNull == true
