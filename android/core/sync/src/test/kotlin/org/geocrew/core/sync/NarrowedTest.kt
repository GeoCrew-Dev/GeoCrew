package org.geocrew.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Which layers lose rows on the phone after this member's access changed (protocol v1 10.4 step 2).
class NarrowedTest {
    private fun layer(view: Level, seen: Level = Level.ALL) = mapOf(Workspace.VIEW_LAYER to seen, Workspace.VIEW_ROWS to view, Workspace.KEEP_ROWS to Level.ALL)

    private fun access(version: Long, layers: Map<String, Map<String, Level>>, leader: Boolean = false) =
        MyAccess(version, leader, mapOf(Workspace.VIEW_ROWS to Level.ALL, Workspace.KEEP_ROWS to Level.ALL), layers)

    @Test
    fun layersNoLongerSeenAndLoweredToOwnAreNarrowed() {
        val before = access(1, mapOf("L1" to layer(Level.ALL), "L2" to layer(Level.ALL), "L3" to layer(Level.ALL), "L4" to layer(Level.OWN), "L5" to layer(Level.ALL)))
        val now = access(
            2,
            mapOf(
                "L1" to layer(Level.ALL), // as it was
                // L2 is no longer listed: not seen
                "L3" to layer(Level.OWN), // view_rows all to own
                "L4" to layer(Level.OWN), // own already: nothing more goes
                "L5" to layer(Level.ALL, seen = Level.NONE), // listed, but view_layer off
                "L6" to layer(Level.OWN), // newly seen: nothing here to take away
            ),
        )
        assertEquals(Narrowed(hidden = setOf("L2", "L5"), ownOnly = setOf("L3")), now.narrowedFrom(before))
        assertTrue(before.narrowedFrom(before).isEmpty())
        assertTrue(now.narrowedFrom(null).isEmpty(), "a first access takes nothing away")
    }

    @Test
    fun aLevelLeftOutOfTheLayerIsTheOverallOne() {
        val before = MyAccess(1, false, mapOf(Workspace.VIEW_ROWS to Level.ALL), mapOf("L1" to mapOf(Workspace.VIEW_LAYER to Level.ALL)))
        val now = MyAccess(2, false, mapOf(Workspace.VIEW_ROWS to Level.OWN), mapOf("L1" to mapOf(Workspace.VIEW_LAYER to Level.ALL)))
        assertEquals(Narrowed(ownOnly = setOf("L1")), now.narrowedFrom(before))
    }

    @Test
    fun theLeaderSeesAllAndOneNoLongerLeaderMaySeeLess() {
        val leader = access(1, mapOf("L1" to layer(Level.OWN), "L2" to layer(Level.ALL)), leader = true)
        val member = access(2, mapOf("L1" to layer(Level.OWN)))
        assertEquals(Narrowed(hidden = setOf("L2"), ownOnly = setOf("L1")), member.narrowedFrom(leader), "the leader saw every row of L1")
        assertTrue(leader.narrowedFrom(member).isEmpty())
    }

    @Test
    fun aNarrowingNotDoneYetFollowsTheNextAccess() {
        val pending = Narrowed(hidden = setOf("L1", "L2"), ownOnly = setOf("L3", "L4"))
        val now = access(
            3,
            mapOf(
                "L1" to layer(Level.ALL), // seen again with all its rows: nothing goes
                "L2" to layer(Level.OWN), // seen again, only one's own rows
                "L3" to layer(Level.ALL), // all rows again
                // L4 is no longer seen at all
                "L5" to layer(Level.OWN),
            ),
        )
        assertEquals(Narrowed(hidden = setOf("L4", "L6"), ownOnly = setOf("L2", "L5")), pending.plus(Narrowed(hidden = setOf("L6"), ownOnly = setOf("L5")), now))
        assertTrue(pending.plus(Narrowed(), access(3, emptyMap(), leader = true)).isEmpty())
    }
}
