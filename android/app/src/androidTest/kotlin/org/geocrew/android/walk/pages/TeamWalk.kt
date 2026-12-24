package org.geocrew.android.walk.pages

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** The leader's side of a team, on a real server: sharing a project, the team's page, its members and its chat. */
class TeamWalk : Walk() {
    @Test
    fun leader() {
        val at = server
        val sample = Sample(look.chinese).also { it.make(this) }
        open(sample.project)
        tap(R.string.map_menu)
        tap(R.string.project_section)
        tap(R.string.team_section)
        tap(R.string.team_share)
        type(R.string.team_server_address, at)
        type(R.string.team_nickname, if (look.chinese) "老周" else "Zhou")
        shot("share-filled-in")
        hideKeyboard()
        tap(R.string.team_type)
        shot("types")
        tap(R.string.team_type_shared, nth = 0)
        // In Chinese the type's row says the same word as the button under it.
        tap(R.string.team_share_action, nth = if (look.chinese) 1 else 0)
        see(R.string.team_invite, seconds = 60)
        shot("invite-code")
        tap(R.string.ok)
        see(R.string.team_sync_now)
        shot("team")
        tap(R.string.team_members)
        shot("members")
        tap(R.string.back)
        tap(R.string.team_dissolve)
        shot("dissolve")
        tap(R.string.cancel)
        tap(R.string.back)
        tap(R.string.map_menu)
        tap(R.string.project_section)
        tap(R.string.chat_title)
        see(R.string.chat_lobby)
        shot("channels")
        tap(R.string.chat_lobby)
        type(R.string.chat_hint, if (look.chinese) "明天七点在沟口集合" else "Seven tomorrow, at the mouth of the gully")
        shot("chat-typing")
        tap(R.string.chat_send)
        shot("chat-sent")
    }
}
