package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConflictsLiveTest {
    @Test
    fun aNewLeaderLearnsItOnTheConflictsPageWithoutASync() {
        assertTrue(rereadsTeam("access_changed"), "the lead handed over: this member's access changed")
        assertTrue(rereadsTeam("hello"), "on connecting, in case it changed while away")
        assertFalse(rereadsTeam("position"))
        assertFalse(rereadsTeam("changes"))
        assertFalse(rereadsTeam(null))
    }
}
