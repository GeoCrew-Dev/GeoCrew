package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReachTest {
    private var now = 0L
    private val reach = Reach(rest = 15_000) { now }

    @Test
    fun aServerNotHeardToBeSilentIsAsked() {
        repeat(40) { assertTrue(reach.ask("a")) }
        assertFalse(reach.answered("a"), "no news")
    }

    @Test
    fun aSilentServerIsTriedByOneRequestAtATime() {
        now = 10_000
        reach.silent("a")
        assertFalse(reach.ask("a"))
        assertTrue(reach.ask("b"), "each server for itself")
        now = 24_999
        assertFalse(reach.ask("a"))
        now = 25_000
        assertTrue(reach.ask("a"), "one tries again")
        assertFalse(reach.ask("a"), "and only one")
        now = 35_000
        reach.silent("a")
        now = 49_999
        assertFalse(reach.ask("a"), "the wait starts anew when it fails too")
        now = 50_000
        assertTrue(reach.ask("a"))
        assertTrue(reach.answered("a"), "it is back")
        assertFalse(reach.answered("a"), "said once")
        assertTrue(reach.ask("a") && reach.ask("a"))
    }

    @Test
    fun anAnswerToAnotherRequestCountsToo() {
        reach.silent("a")
        assertTrue(reach.answered("a"), "one sent before got through after all")
        assertTrue(reach.ask("a"))
    }
}
