package org.geocrew.android.walk.pages

import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Teammate
import org.geocrew.android.walk.Walk
import org.geocrew.storage.SyncActions
import org.geocrew.storage.Workspace
import org.junit.Test

/** What a team's phones show each other, with a real server and a teammate ([Teammate]) on it. */
class TwoPhonesWalk : Walk() {
    private val language get() = if (look.chinese) "zh" else "en"

    // The sample, a team's now, and its invite code; closed, on its card at home.
    private fun shared(sample: Sample, at: String): String {
        act(Workspace.OPEN, """{"name": "${sample.project}"}""")
        val code = act(SyncActions.SHARE, """{"server": "$at", "nickname": "${if (look.chinese) "老周" else "Zhou"}", "device": "Phone 1"}""")
            .jsonObject.getValue("invite_code").jsonPrimitive.content
        act(Workspace.CLOSE)
        return code
    }

    private fun project(what: Int) {
        tap(R.string.map_menu)
        tap(R.string.project_section)
        tap(what)
    }

    @Test
    fun conflict() {
        val at = server
        val sample = Sample(look.chinese).also { it.make(this) }
        val (name, rock) = if (look.chinese) "点名" to "岩性" else "Name" to "Rock"
        val li = Teammate(at, if (look.chinese) "小李" else "Li")
        li.joins(shared(sample, at), language)
        // Both name the rock of one outcrop, neither knowing of the other's.
        act(Workspace.OPEN, """{"name": "${sample.project}"}""")
        Teammate.change(::act, sample.points, name, "D002", rock, if (look.chinese) "闪长岩" else "Diorite")
        act(Workspace.CLOSE)
        li.changes(sample.points, name, "D002", rock, if (look.chinese) "辉长岩" else "Gabbro")
        open(sample.project)
        project(R.string.team_section)
        see(R.string.conflicts, seconds = 60)
        shot("team")
        tap(R.string.conflicts)
        see(R.string.conflict_now)
        shot("conflict")
        tap(R.string.conflict_use_other)
        see(R.string.conflicts_none, seconds = 30)
        shot("settled")
    }

    @Test
    fun aMemberIsRefused() {
        val at = server
        val chinese = look.chinese
        val chief = Teammate(at, if (chinese) "老周" else "Zhou")
        val (project, layer) = if (chinese) "南沟泉水" to "泉点" else "South gully springs" to "Springs"
        val code = chief.starts(project, layer, "S1", language)
        open()
        tap(R.string.team_join)
        type(R.string.team_server_address, at)
        type(R.string.team_invite, code)
        type(R.string.team_nickname, if (chinese) "小李" else "Li")
        shot("join-filled-in")
        hideKeyboard()
        tap(R.string.team_join_action)
        see(R.string.map_menu, seconds = 60)
        shot("joined")
        tap(R.string.map_leave)
        see(R.string.team_join)
        // Changed with no signal; meanwhile the leader closed the layer to changes.
        act(Workspace.OPEN, """{"name": "$project"}""")
        Teammate.change(::act, layer, if (chinese) "点名" else "Name", "S1", if (chinese) "描述" else "Description", if (chinese) "干了" else "Dry")
        act(Workspace.CLOSE)
        chief.act(SyncActions.LAYER_READ_ONLY, """{"layer": "$layer", "on": true}""")
        open(project)
        project(R.string.team_section)
        see(R.string.rejected_title, seconds = 60)
        shot("team-as-member")
        tap(R.string.rejected_title)
        see(R.string.rejected_discard)
        shot("refused")
        tap(R.string.rejected_discard)
        shot("discard")
        tap(R.string.cancel)
        tap(R.string.rejected_retry)
        until("the answer to sending again") { shows(words(R.string.rejected_retry)) }
        shot("refused-again")
    }

    @Test
    fun aComputerSignsIn() {
        val at = server
        val sample = Sample(look.chinese).also { it.make(this) }
        shared(sample, at)
        open(sample.project)
        project(R.string.web_login_title)
        type(R.string.web_login_code, Teammate.computerAsks(at, "Windows · Chrome"))
        shot("code-typing")
        tap(R.string.web_login_next)
        see(words(R.string.web_login_confirm, "Windows · Chrome"))
        shot("allow")
        tap(R.string.web_login_allow)
        see(words(R.string.web_login_done, "Windows · Chrome"))
        shot("signed-in")
        tap(R.string.ok)
        // The leader closes a layer to the members' changes.
        tap(R.string.map_menu)
        tap(R.string.map_layers)
        tap(R.string.files_more, beside = sample.points)
        tap(R.string.layer_read_only)
        see(R.string.layer_read_only_switch)
        shot("read-only")
        tap(R.string.cancel)
    }

    @Test
    fun online() {
        val at = server
        val chinese = look.chinese
        val chief = Teammate(at, if (chinese) "老周" else "Zhou")
        val (project, layer) = if (chinese) "北坡探槽" to "探槽点" else "North trench" to "Trench points"
        // Of a team that lets nothing stay on its members' phones; the leader's own keeps it all.
        val code = chief.starts(project, layer, "T1", language, "secret")
        open()
        tap(R.string.team_join)
        type(R.string.team_server_address, at)
        type(R.string.team_invite, code)
        type(R.string.team_nickname, if (chinese) "小李" else "Li")
        hideKeyboard()
        tap(R.string.team_join_action)
        // Asked first, for nothing of it stays on this phone.
        see(R.string.team_online_join, seconds = 60)
        shot("join-online")
        tap(R.string.team_join_action)
        see(R.string.map_menu, seconds = 60)
        shot("map")
        tap(R.string.map_menu)
        tap(R.string.menu_data)
        gone(R.string.layer_export)
        shot("nothing-to-hand-out")
        tap(R.string.back)
        tap(R.string.project_section)
        tap(R.string.team_section)
        see(R.string.team_sync_now)
        shot("team")
    }
}
