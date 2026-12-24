package org.geocrew.android.walk.team

import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Assert.assertEquals
import org.junit.Test

/** Opening the team's data in QGIS (protocol v1 17), on a real server: from the team's page, a token made, seen once and ended. */
class DesktopWalk : Walk() {
    @Test
    fun aTokenForTheOffice() {
        val sample = Sample(look.chinese)
        Mate.inTeamOf(this, sample)
        open(sample.project)
        tap(R.string.map_menu)
        tap(R.string.project_section)
        tap(R.string.team_section)
        tap(R.string.desktop_title)
        see(R.string.desktop_address, seconds = 30)
        shot("none-yet")
        tap(R.string.desktop_new)
        val name = if (look.chinese) "办公室的电脑" else "Office computer"
        type(R.string.desktop_name, name)
        shot("naming")
        hideKeyboard()
        tap(R.string.desktop_make)
        see(R.string.desktop_once, seconds = 30)
        shot("made")
        // Given only once: the phone turning dark, or light, must not take it away.
        dark(!look.dark)
        see(R.string.desktop_once)
        dark(look.dark)
        tap(R.string.desktop_noted)
        see(R.string.desktop_unused)
        shot("listed")
        // Nobody gets in without it.
        assertEquals(401, status(null))
        assertEquals(401, status("ABCDE-FGHJK-LMNPQ-RSTUV"))
        tap(words(R.string.desktop_end_one, name))
        shot("ending")
        tap(R.string.desktop_end)
        see(R.string.desktop_no_tokens, seconds = 30)
        shot("ended")
    }

    private fun status(token: String?): Int {
        val to = URL(server.trimEnd('/') + "/ogc/collections").openConnection() as HttpURLConnection
        token?.let { to.setRequestProperty("Authorization", "Basic " + Base64.getEncoder().encodeToString("qgis:$it".toByteArray())) }
        return try { to.responseCode } finally { to.disconnect() }
    }
}
