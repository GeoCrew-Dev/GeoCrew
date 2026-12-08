package org.geocrew.android

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// A teammate's position leaves the map once as old as the server keeps it (protocol v1 10.3), by when it came.
class TeamPositionsTest {
    @Test
    fun aPositionGoesFifteenMinutesAfterItCame() {
        // Its time on the server's clock says 20 minutes ago, this phone's clock being off: it came just now all the same.
        val p = TeamPosition("m2", "李四", 114.3, 30.6, Instant.parse("2026-12-01T09:40:00Z"), got = 0)
        fun minutes(n: Long) = n * 60_000
        assertFalse(p.expired(minutes(0)))
        assertFalse(p.expired(minutes(6)), "grey, still shown")
        assertFalse(p.expired(minutes(15)))
        assertTrue(p.expired(minutes(16)))
    }
}
