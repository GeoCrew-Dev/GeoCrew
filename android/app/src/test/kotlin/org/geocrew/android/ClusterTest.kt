package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.geocrew.storage.Workspace

class ClusterTest {
    @Test
    fun pointsAreNeighboursWithinMoreThan0AndUpTo10Kilometres() {
        assertEquals(100.0, clusterMetres("100"))
        assertEquals(10_000.0, clusterMetres("10000"))
        assertNull(clusterMetres("0"))
        assertNull(clusterMetres("10001"))
        assertNull(clusterMetres("百米"))
    }

    @Test
    fun aClusterNeeds1To1000Points() {
        assertEquals(3, clusterLeast("3"))
        assertEquals(1, clusterLeast(" 1 "))
        assertEquals(1000, clusterLeast("1000"))
        assertNull(clusterLeast("0"))
        assertNull(clusterLeast("1001"))
        assertNull(clusterLeast("2.5"))
    }

    @Test
    fun aLayerWithNoPointIsSaidSoNotTakenForAFailure() {
        assertEquals(R.string.thin_nothing, clusterProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.clip_unsaved, clusterProblem("unsaved"))
        assertEquals(R.string.cluster_failed, clusterProblem(Workspace.NOT_POINTS))
    }
}
