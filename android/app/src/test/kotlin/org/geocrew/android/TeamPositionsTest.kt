package org.geocrew.android

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// A teammate's position leaves the map once as old as the server keeps it (protocol v1 10.3).
class TeamPositionsTest {
    @Test
    fun aPositionGoesAfterFifteenMinutes() {
        val now = Instant.parse("2026-12-01T10:00:00Z")
        fun at(minutesAgo: Long) = TeamPosition("m2", "李四", 114.3, 30.6, now.minusSeconds(minutesAgo * 60))
        assertFalse(at(6).expired(now), "grey, still shown")
        assertFalse(at(15).expired(now))
        assertTrue(at(16).expired(now))
    }
}
