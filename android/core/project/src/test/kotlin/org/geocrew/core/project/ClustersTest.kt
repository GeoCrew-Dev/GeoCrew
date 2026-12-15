package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import org.geocrew.core.project.Shapes.Xy

class ClustersTest {
    @Test
    fun pointsHeapedOnOneSpotGoInTheQueueOnceEach() {
        // 5000 points within a metre of each other, off the grid's lines.
        val heap = List(5000) { Xy(1234.567 + (it % 71) * 0.01, -987.654 + (it % 53) * 0.013) }
        val clusters = Clusters.of(heap, 10.0, 3)
        assertEquals(List(5000) { 1 }, clusters)
        // The first point is taken at the start; the other 4999 come through the queue once each, not 5000 × 5000 times.
        assertEquals(4999, Clusters.queued)
    }

    @Test
    fun aChainGrowsOneClusterAndBorderNoiseAndNoPositionAreKeptApart() {
        val places = listOf(
            Xy(0.0, 0.0), Xy(10.0, 0.0), Xy(20.0, 0.0), Xy(30.0, 0.0), // a chain 10 m apart: each has 2 or 3 within 10 m
            null, // no position
            Xy(1e7, 1e7), // far off: alone
            Xy(40.0, 7.0), // √(10² + 7²) = 12.2 m from (30, 0), the nearest: too far
            Xy(500.0, 500.0), Xy(503.0, 504.0), Xy(506.0, 508.0), // a second chain 5 m apart (3-4-5)
        )
        // With least 2 and 10 m: the first four one cluster (the edge, exactly 10 m, counts), (40, 7) alone, the second chain the second cluster.
        assertEquals(listOf(1, 1, 1, 1, null, null, null, 2, 2, 2), Clusters.of(places, 10.0, 2))
        // With least 3: in the first chain only the middle two are cores; the ends are border points of the same cluster.
        // In the second, (503, 504) has all three within 10 m (5 m each way), so all three are one cluster.
        assertEquals(listOf(1, 1, 1, 1, null, null, null, 2, 2, 2), Clusters.of(places, 10.0, 3))
        // With least 4: no core anywhere.
        assertEquals(List(places.size) { null }, Clusters.of(places, 10.0, 4))
        // A single point is its own cluster with least 1.
        assertEquals(listOf<Int?>(1, null), Clusters.of(listOf(Xy(0.5, 0.5), null), 1.0, 1))
    }
}
