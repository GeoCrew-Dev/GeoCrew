package org.geocrew.android.walk.team

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.core.sync.HttpTransport
import org.geocrew.core.sync.ServerError
import org.geocrew.core.sync.SyncClient
import org.junit.Assert.assertThrows
import org.junit.Test

/** Someone uses the user's phone change code on a phone of their own: this one says so, and signs it out (protocol v1 10.2). */
class NewDeviceWalk : Walk() {
    @Test
    fun notMyPhone() {
        val sample = Sample(look.chinese)
        Mate.inTeamOf(this, sample)
        open(sample.project)
        see(R.string.map_menu)
        val code = (act("sync.transfer_code", "{}") as JsonObject).jsonObject.getValue("code").jsonPrimitive.content
        val theirs = SyncClient(HttpTransport(server))
        val joined = theirs.joinWithTransferCode(code, if (look.chinese) "陌生的手机" else "Unknown phone")
        see(R.string.device_added_title, seconds = 30)
        shot("asked")
        tap(R.string.device_not_mine)
        see(R.string.device_out, seconds = 30)
        shot("out")
        assertThrows(ServerError::class.java) { theirs.members(joined.workspace, joined.token) }
        tap(R.string.ok)
        gone(R.string.device_added_title)
    }
}
