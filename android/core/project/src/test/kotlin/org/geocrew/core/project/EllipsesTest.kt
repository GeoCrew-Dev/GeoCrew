package org.geocrew.core.project

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.geocrew.core.project.Shapes.Xy

class EllipsesTest {
    @Test
    fun aCrossTurnedThirtyDegreesGivesHalfAxesOfItsArmsOverRootTwo() {
        // Arms ±8 along a bearing of 30° (east of north) and ±3 across it, round a centre far off the grid.
        val cx = 512345.678
        val cy = 3456789.012
        val along = Xy(sin(Math.toRadians(30.0)), cos(Math.toRadians(30.0)))
        val across = Xy(along.y, -along.x)
        val points = listOf(8.0 to 0.0, -8.0 to 0.0, 0.0 to 3.0, 0.0 to -3.0).map { (s, t) ->
            Xy(cx + s * along.x + t * across.x, cy + s * along.y + t * across.y)
        }
        val e = Ellipses.of(points)!!
        // By hand: the spread along is (64 + 64) / 4 = 32, across (9 + 9) / 4 = 4.5, and none between them.
        assertEquals(cx, e.centre.x, 1e-6)
        assertEquals(cy, e.centre.y, 1e-6)
        assertEquals(sqrt(32.0), e.major, 1e-9)
        assertEquals(sqrt(4.5), e.minor, 1e-9)
        assertEquals(30.0, e.azimuth, 1e-9)
        // The ring: closed, its first point the major axis's end, every point on the ellipse.
        val ring = Ellipses.ring(e)
        assertEquals(73, ring.size)
        assertEquals(ring.first(), ring.last())
        assertEquals(sqrt(32.0), hypot(ring[0].x - cx, ring[0].y - cy), 1e-6)
        for (p in ring) {
            val dx = p.x - cx
            val dy = p.y - cy
            val s = dx * along.x + dy * along.y
            val t = dx * across.x + dy * across.y
            assertEquals(1.0, s * s / 32.0 + t * t / 4.5, 1e-9)
        }
    }

    @Test
    fun aBearingPastSouthFoldsBackAndPointsOnOneLineGiveNone() {
        // Spread along north-west to south-east: a bearing of 135°, not −45°.
        val e = Ellipses.of(listOf(Xy(-10.0, 10.0), Xy(10.0, -10.0), Xy(1.0, 1.0), Xy(-1.0, -1.0)))!!
        assertEquals(135.0, e.azimuth, 1e-9)
        assertNull(Ellipses.of(listOf(Xy(0.0, 0.0), Xy(1.0, 1.0), Xy(2.0, 2.0), Xy(1e6, 1e6))), "all on one line, the far one too")
        assertNull(Ellipses.of(listOf(Xy(0.0, 0.0), Xy(1.0, 2.0))))
        assertNull(Ellipses.of(List(5) { Xy(3.0, 4.0) }), "all on one spot")
    }
}
