package org.geocrew.core.sync

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Who may write to whom directly when the workspace turns members' direct messages off (protocol v1 11.2).
class DirectTest {
    private val team = Workspace(
        leader = "lead",
        roles = mapOf(Workspace.BASE to Role(0, emptyMap()), "deputy" to Role(5, mapOf(Workspace.MANAGE_MEMBERS to Level.ALL))),
        members = mapOf("lead" to emptyList(), "dep" to listOf("deputy"), "a" to emptyList(), "b" to emptyList()),
    )

    @Test
    fun withMembersDirectMessagesOffOnlyTheLeaderOrAManagerIsOneSide() {
        assertFalse(team.mayMessageDirectly(false, "a", "b"))
        assertTrue(team.mayMessageDirectly(false, "a", "lead"))
        assertTrue(team.mayMessageDirectly(false, "dep", "b"))
        assertTrue(team.mayMessageDirectly(true, "a", "b"))
    }
}
