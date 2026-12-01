package org.geocrew.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals

// Which layers to pull again from the start after this member's access changed (protocol v1 10.4 step 3).
class WidenedTest {
    private fun layer(view: Level, keep: Level = Level.ALL) = mapOf(Workspace.VIEW_LAYER to Level.ALL, Workspace.VIEW_ROWS to view, Workspace.KEEP_ROWS to keep)

    private fun access(version: Long, layers: Map<String, Map<String, Level>>, leader: Boolean = false) =
        MyAccess(version, leader, mapOf(Workspace.VIEW_ROWS to Level.ALL, Workspace.KEEP_ROWS to Level.ALL), layers)

    @Test
    fun newlySeenLayersAndRaisedLevelsComeAgain() {
        val before = access(1, mapOf("L1" to layer(Level.ALL), "L2" to layer(Level.OWN), "L3" to layer(Level.ALL, keep = Level.OWN), "L4" to layer(Level.ALL)))
        val now = access(
            2,
            mapOf(
                "L1" to layer(Level.ALL), // as it was
                "L2" to layer(Level.ALL), // view_rows own to all
                "L3" to layer(Level.ALL, keep = Level.TEAM), // keep_rows raised
                "L4" to layer(Level.OWN), // narrowed: nothing to pull
                "L5" to layer(Level.ALL), // newly seen
            ),
        )
        assertEquals(setOf("L2", "L3", "L5"), now.widenedFrom(before))
    }

    @Test
    fun aNewLeaderPullsEveryLayerAndAFirstAccessNone() {
        val before = access(1, mapOf("L1" to layer(Level.ALL)))
        val now = access(2, mapOf("L1" to layer(Level.ALL), "L2" to layer(Level.ALL)), leader = true)
        assertEquals(setOf("L1", "L2"), now.widenedFrom(before))
        assertEquals(emptySet(), now.widenedFrom(null), "a first pull starts from the start anyway")
        assertEquals(emptySet(), before.widenedFrom(before))
    }

    @Test
    fun aLevelLeftOutOfTheLayerIsTheOverallOne() {
        val before = MyAccess(1, false, mapOf(Workspace.VIEW_ROWS to Level.OWN), mapOf("L1" to mapOf(Workspace.VIEW_LAYER to Level.ALL)))
        val now = MyAccess(2, false, mapOf(Workspace.VIEW_ROWS to Level.ALL), mapOf("L1" to mapOf(Workspace.VIEW_LAYER to Level.ALL)))
        assertEquals(setOf("L1"), now.widenedFrom(before))
    }
}
