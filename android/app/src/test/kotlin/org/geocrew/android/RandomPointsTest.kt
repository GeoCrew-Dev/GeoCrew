package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.geocrew.storage.Workspace

class RandomPointsTest {
    @Test
    fun anAreaGetsOneTo1000Points() {
        assertEquals(1, randomCount("1"))
        assertEquals(25, randomCount(" 25 "))
        assertEquals(1000, randomCount("1000"))
        assertNull(randomCount("0"))
        assertNull(randomCount("1001"))
        assertNull(randomCount("2.5"))
        assertNull(randomCount("十"))
    }

    @Test
    fun tooManyPointsIsSaidSoNotTakenForAFailure() {
        assertEquals(R.string.random_too_many, randomProblem(Workspace.TOO_MANY_POINTS))
        assertEquals(R.string.nearest_bad_within, randomProblem(Workspace.OUT_OF_RANGE))
        assertEquals(R.string.random_nothing, randomProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.buffer_unsaved, randomProblem("unsaved"))
        assertEquals(R.string.random_failed, randomProblem(null))
    }
}
