package org.geocrew.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccessRulesTest {
    private val team = Workspace(
        leader = "lead",
        roles = mapOf(
            Workspace.BASE to Role(1, emptyMap()),
            "surveyor" to Role(5, emptyMap()),
            "trainee" to Role(0, emptyMap()),
            "editor" to Role(9, emptyMap()),
        ),
        members = mapOf("ana" to listOf("surveyor", "editor"), "bo" to listOf("trainee"), "cy" to listOf("gone"), "lead" to listOf("trainee")),
    )

    // The most senior role a member holds, read off the table above: ana holds 5 and 9, bo only a role below the base one,
    // cy a role the team no longer has, dee none at all; the leader outranks every position.
    @Test
    fun aMembersRankIsTheirMostSeniorRoleAndNeverBelowTheBaseOne() {
        assertEquals(9, team.rank("ana"))
        assertEquals(1, team.rank("bo"), "a role below the base one does not lower anyone")
        assertEquals(1, team.rank("cy"), "a role no longer there counts for nothing")
        assertEquals(1, team.rank("dee"))
        assertEquals(Int.MAX_VALUE, team.rank("lead"))
        assertEquals(0, Workspace("lead", emptyMap(), mapOf("x" to listOf("y"))).rank("x"), "no base role at all")
    }

    private fun me(leader: Boolean, layers: Map<String, Map<String, Level>>, rows: Level = Level.ALL) =
        MyAccess(1, leader, mapOf(Workspace.VIEW_ROWS to rows), layers)

    @Test
    fun aMemberSeesAListedLayerUnlessViewLayerIsOffAndTheLeaderSeesEveryListedOne() {
        val layers = mapOf(
            "faults" to mapOf(Workspace.VIEW_LAYER to Level.NONE),
            "samples" to mapOf(Workspace.VIEW_ROWS to Level.OWN),
            "springs" to emptyMap(),
        )
        val member = me(false, layers)
        assertFalse(member.sees("faults"))
        assertTrue(member.sees("samples"))
        assertTrue(member.sees("springs"), "no view_layer given is all")
        assertFalse(member.sees("nowhere"), "a layer not listed is not shared with this member")
        val leader = me(true, layers)
        assertTrue(leader.sees("faults"))
        assertFalse(leader.sees("nowhere"))
    }

    @Test
    fun onlyOwnRowsShowWhereViewRowsIsOwnOrLessAndNeverForTheLeader() {
        val layers = mapOf("samples" to mapOf(Workspace.VIEW_ROWS to Level.OWN), "faults" to mapOf(Workspace.VIEW_ROWS to Level.NONE), "springs" to mapOf(Workspace.VIEW_ROWS to Level.TEAM))
        val member = me(false, layers)
        assertTrue(member.onlyOwnRows("samples"))
        assertTrue(member.onlyOwnRows("faults"))
        assertFalse(member.onlyOwnRows("springs"))
        assertFalse(member.onlyOwnRows("elsewhere"), "falls back to the overall view_rows, all here")
        assertTrue(me(false, layers, rows = Level.OWN).onlyOwnRows("elsewhere"))
        assertFalse(me(true, layers, rows = Level.NONE).onlyOwnRows("faults"))
    }

    // GitHub's Link header, as its API sends it, and worse: no spaces, the rel unquoted, next not first, a query with an ampersand.
    @Test
    fun theNextPageIsTheAddressMarkedRelNextWhereverItStands() {
        assertEquals(
            "https://api.github.com/repositories/1/releases?per_page=30&page=2",
            Releases.nextPage("""<https://api.github.com/repositories/1/releases?per_page=30&page=2>; rel="next", <https://api.github.com/repositories/1/releases?per_page=30&page=5>; rel="last""""),
        )
        assertEquals("https://x/p?page=3", Releases.nextPage("""<https://x/p?page=1>;rel="prev",<https://x/p?page=3>;rel=next"""))
        assertEquals("https://x/p?page=4", Releases.nextPage(""" <https://x/p?page=1>; rel="first" ,  <https://x/p?page=4> ; rel="next" """))
        assertNull(Releases.nextPage("""<https://x/p?page=9>; rel="last", <https://x/p?page=1>; rel="first""""))
        assertNull(Releases.nextPage(null))
        assertNull(Releases.nextPage(""))
        assertNull(Releases.nextPage("garbage, more garbage"))
    }
}
