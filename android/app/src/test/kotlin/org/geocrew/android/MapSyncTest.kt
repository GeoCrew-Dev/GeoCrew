package org.geocrew.android

import androidx.compose.material3.SnackbarHostState
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.storage.SyncActions
import org.geocrew.storage.Workspace
import org.junit.After
import org.junit.Test

// What the map does with a sync's answer and what it says, with a server the test plays.
class MapSyncTest {
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val asked = ArrayList<String>()
    private val data = MapProject()
    private val team = TeamState()
    private val snackbar = SnackbarHostState()
    private var syncs = 0
    private var answer: suspend () -> Outcome = { done("{}") }
    private var renamed: String? = null
    private val went = ArrayList<String>()

    private val play: suspend (String, JsonObject) -> Outcome = { action, _ ->
        asked += action
        when (action) {
            Workspace.CURRENT -> done("""{"id": "p1", "layers": [{"name": "野外点", "id": "a"}, {"name": "新来的", "id": "b"}], "groups": []}""")
            Workspace.FEATURES -> done("""{"fields": [], "features": []}""")
            else -> done("{}")
        }
    }

    private val edits = MapEdits(
        invoke = play,
        history = { false to false },
        namesShown = { NamesShown.NONE },
        sharingPosition = { false },
        data, team, SelectedState(), scope, snackbar,
        FailureTexts(unsaved = "", failed = Failures(emptyMap(), plain = ""), start = ""),
        MapEditTexts("", "", "", "", "", "", "", "", ""),
    )

    private var told = 0

    private val sync = MapSync(
        sync = {
            syncs++
            answer()
        },
        invoke = play, data, team, edits, scope, snackbar,
        MapSyncTexts(synced = "传 %d 收 %d", sentOnly = "传 %d，先保存", dissolved = "解散了", movedOnline = "改在线", movedLocal = "改本地", keyChanged = "密钥变了", keyCheck = "核对", view = "看"),
        failed = { "没成：${(it as? Outcome.Failed)?.code}" },
        renamedIn = { renamed },
        conflictsOpen = { "$it 处冲突" },
        onMoved = { went += "moved" },
        onConflicts = { went += "conflicts" },
        onTeam = { went += "team" },
        sameNames = { n -> if (n > told) "$n 个重号".also { told = n } else null },
        onSameNames = { went += "same names" },
    )

    private fun done(json: String) = Outcome.Done(Json.parseToJsonElement(json).jsonObject)

    // What the line at the bottom says now, taken off so the next can be seen.
    private fun said(act: Boolean = false): String? = snackbar.currentSnackbarData?.let {
        if (act) it.performAction() else it.dismiss()
        it.visuals.message
    }

    @After
    fun stop() = scope.cancel()

    @Test
    fun whatCameInShowsAndItsNewLayersOpenForEditing() {
        answer = { done("""{"sent": 2, "pulled": 5}""") }
        sync.now()
        assertEquals("传 2 收 5", said())
        assertEquals(listOf("野外点", "新来的"), data.layers.map { it["name"].toString().trim('"') })
        assertEquals(2, asked.count { it == Editing.START })
        // With edits not saved nothing comes in: said so, not as nothing received.
        answer = { done("""{"sent": 0, "pulled": null, "moved": "online"}""") }
        sync.now()
        assertEquals("改在线 · 传 0，先保存", said())
        answer = { done("""{"sent": 0, "pulled": 1, "archived": true, "open_conflicts": 3}""") }
        sync.now()
        assertEquals("解散了 · 传 0 收 1 · 3 处冲突", said(act = true))
        assertEquals(listOf("moved", "conflicts"), went)
    }

    @Test
    fun aSyncTheChannelAskedForSaysOnlyWhatIsWorthSaying() {
        answer = { done("""{"sent": 0, "pulled": 9, "open_conflicts": 2}""") }
        sync.now(quiet = true)
        assertNull(said())
        answer = { done("""{"sent": 0, "pulled": 9, "conflicts": 1, "open_conflicts": 2}""") }
        sync.now(quiet = true)
        assertEquals("传 0 收 9 · 2 处冲突", said())
        // Point names two members share, once: with the way to them, and not again while there are no more.
        answer = { done("""{"sent": 0, "pulled": 1, "same_names": 2}""") }
        sync.now(quiet = true)
        assertEquals("传 0 收 1 · 2 个重号", said(act = true))
        sync.now(quiet = true)
        assertEquals(listOf("same names") to null, went.toList() to said())
        went.clear()
        renamed = "深度改成了埋深"
        answer = { done("""{"sent": 0, "pulled": 1}""") }
        sync.now(quiet = true)
        assertEquals("传 0 收 1 · 深度改成了埋深", said())
        for (code in listOf(SyncActions.OFFLINE, "forbidden", SyncActions.CLOSED)) {
            answer = { Outcome.Failed(code, "no") }
            sync.now(quiet = true)
            assertEquals(null to null, data.failure to said())
        }
        // The new key and the team lost are said all the same.
        answer = { Outcome.Failed(SyncActions.KEY_CHANGED, "no") }
        sync.now(quiet = true)
        assertEquals("密钥变了", said(act = true))
        assertEquals(listOf("team"), went)
        answer = { Outcome.Failed(SyncActions.REMOVED_KEPT, "no") }
        sync.now(quiet = true)
        assertEquals("没成：${SyncActions.REMOVED_KEPT}", team.gone)
    }

    @Test
    fun withNoSignalAnOnlineProjectSaysItInALineAndAnyOtherAsAFailure() {
        answer = { Outcome.Failed(SyncActions.OFFLINE, "no") }
        sync.now(offlineSaid = "有信号再传")
        assertEquals("有信号再传" to null, said() to data.failure)
        sync.now()
        assertEquals(null to "没成：${SyncActions.OFFLINE}", said() to data.failure)
    }

    @Test
    fun oneAskedForWhileAnotherIsUnderWayGoesAfterItAndMoreAreNotNeeded() {
        val first = CompletableDeferred<Outcome>()
        answer = { first.await() }
        sync.now()
        assertEquals(true to false, team.syncShown to team.syncAsked)
        sync.now()
        sync.now()
        assertEquals(1 to true, syncs to team.syncAsked)
        answer = { done("""{"sent": 0, "pulled": 0}""") }
        first.complete(done("""{"sent": 1, "pulled": 0}"""))
        assertEquals(2, syncs)
        assertEquals(false to false, team.syncShown to team.syncAsked)
        assertEquals(false to false, team.syncing.isLocked to data.busy.isLocked)
    }
}
