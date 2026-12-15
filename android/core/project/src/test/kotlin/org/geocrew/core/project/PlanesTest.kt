package org.geocrew.core.project

import kotlin.math.atan
import kotlin.math.tan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlanesTest {
    private fun plane(dd: Double?, dip: Double) = Planes.of(dd, dip)!!

    @Test
    fun aPlaneNeedsADirectionOnlyWhereItDips() {
        assertEquals(Planes.Plane(null, 0.0), Planes.of(null, 0.0))
        assertEquals(Planes.Plane(null, 0.0), Planes.of(123.0, 0.0), "a level plane keeps no direction")
        assertNull(Planes.of(null, 30.0))
        assertNull(Planes.of(90.0, -1.0))
        assertNull(Planes.of(90.0, 90.5))
        assertNull(Planes.of(361.0, 30.0))
        assertNull(Planes.of(90.0, null))
        assertEquals(Planes.Plane(0.0, 30.0), Planes.of(360.0, 30.0))
    }

    @Test
    fun steepBedsDippingEitherWayOfTheVerticalMeetNearTheVertical() {
        // 8 at 90/85 and 2 at 270/85. Their poles plunge 5° east or west; turned to one side and summed: x = 10 cos 5°,
        // z = (8 - 2) sin 5°, so the mean pole plunges atan(6 sin 5° / 10 cos 5°) = 3.005° west and the plane is 90/86.995.
        // Summing the poles as they are gives 90/81.7, which is what this guards against.
        val mean = Planes.mean(List(8) { plane(90.0, 85.0) } + List(2) { plane(270.0, 85.0) })!!
        assertEquals(90.0, mean.plane.dipDirection!!, 1e-9)
        assertEquals(90 - Math.toDegrees(atan(6 * Math.sin(Math.toRadians(5.0)) / (10 * Math.cos(Math.toRadians(5.0))))), mean.plane.dip, 1e-9)
        assertEquals(10, mean.count)
    }

    @Test
    fun aLevelBedWithNoDirectionCountsInTheMean() {
        // A level bed and one at 90/20: the poles are 20° apart, so the mean is half way, 90/10.
        val mean = Planes.mean(listOf(plane(null, 0.0), plane(90.0, 20.0)))!!
        assertEquals(90.0, mean.plane.dipDirection!!, 1e-9)
        assertEquals(10.0, mean.plane.dip, 1e-9)
        assertEquals(2, mean.count)
        // Beds that all but lie level: the mean dips under 0.05°, so it has no direction.
        val level = Planes.mean(listOf(plane(90.0, 0.02), plane(90.0, 0.03), plane(null, 0.0)))!!
        assertEquals(Planes.Plane(null, 0.0), level.plane)
        // One plane: no k and no cone; two alike: no k, a cone of nothing.
        val one = Planes.mean(listOf(plane(200.0, 33.3)))!!
        assertNull(one.k)
        assertNull(one.alpha95)
        val two = Planes.mean(listOf(plane(200.0, 33.3), plane(200.0, 33.3)))!!
        assertNull(two.k)
        assertEquals(0.0, two.alpha95!!, 1e-6)
        assertNull(Planes.mean(emptyList()))
    }

    @Test
    fun kAndTheConeComeFromTheLengthOfTheSum() {
        // Three poles: two 10° either side of a third, all in one vertical plane. R = 1 + 2 cos 10°;
        // k = 2 / (3 - R), α95 = acos(1 - (3 - R) / R (20^(1/2) - 1)).
        val mean = Planes.mean(listOf(plane(0.0, 40.0), plane(0.0, 50.0), plane(0.0, 60.0)))!!
        val r = 1 + 2 * Math.cos(Math.toRadians(10.0))
        assertEquals(0.0, mean.plane.dipDirection!!, 1e-9)
        assertEquals(50.0, mean.plane.dip, 1e-9)
        assertEquals(2 / (3 - r), mean.k!!, 1e-9)
        assertEquals(Math.toDegrees(Math.acos(1 - (3 - r) / r * (Math.sqrt(20.0) - 1))), mean.alpha95!!, 1e-9)
    }

    @Test
    fun theHingeOfAPlungingFoldIsTheLineTheLimbsHold() {
        // An axis plunging 20° to 090: a plane dipping towards dd holds it where tan 20° = tan dip × cos(dd − 90).
        fun holding(dd: Double) = plane(dd, Math.toDegrees(atan(tan(Math.toRadians(20.0)) / Math.cos(Math.toRadians(dd - 90)))))
        val limbs = listOf(holding(30.0), holding(150.0), holding(10.0), holding(170.0), holding(90.0), holding(61.7))
        val (axis, why) = Planes.foldAxis(limbs)
        assertNull(why)
        assertEquals(90.0, axis!!.trend, 1e-6)
        assertEquals(20.0, axis.plunge, 1e-6)
        // A level axis trending 045 or 225: given as 045.
        val (level, _) = Planes.foldAxis(listOf(plane(135.0, 30.0), plane(315.0, 50.0), plane(135.0, 70.0)))
        assertEquals(45.0, level!!.trend, 1e-6)
        assertEquals(0.0, level.plunge, 1e-6)
    }

    @Test
    fun oneLimbOrOnePlaneGivesNoHinge() {
        // Ten beds within two degrees of 120/40: one limb, no girdle.
        val limb = (0 until 10).map { plane(120.0 + (it % 3 - 1) * 1.7, 40.0 + (it % 4 - 1.5) * 0.9) }
        assertEquals(Planes.NoAxis.ONE_LIMB, Planes.foldAxis(limb).second)
        assertNull(Planes.foldAxis(limb).first)
        assertEquals(Planes.NoAxis.TOO_FEW, Planes.foldAxis(listOf(plane(10.0, 10.0))).second)
    }

    @Test
    fun apparentDipFallsWithTheAngleToTheSection() {
        val p = plane(90.0, 30.0)
        assertEquals(30.0, Planes.apparentDip(p, 90.0).first, 1e-9)
        assertEquals(90.0, Planes.apparentDip(p, 90.0).second!!, 1e-9)
        assertEquals(30.0, Planes.apparentDip(p, 270.0).first, 1e-9)
        assertEquals(90.0, Planes.apparentDip(p, 270.0).second!!, 1e-9)
        val across = Planes.apparentDip(p, 0.0)
        assertEquals(0.0, across.first, 1e-9)
        assertNull(across.second)
        val slant = Planes.apparentDip(p, 45.0)
        assertEquals(Math.toDegrees(atan(tan(Math.toRadians(30.0)) * Math.cos(Math.toRadians(45.0)))), slant.first, 1e-9)
        assertEquals(45.0, slant.second!!, 1e-9)
        assertEquals(0.0 to null, Planes.apparentDip(plane(null, 0.0), 33.0))
        assertEquals(90.0, Planes.apparentDip(plane(90.0, 90.0), 30.0).first, 1e-9)
    }

    @Test
    fun theEigenvectorsOfASymmetricMatrixSatisfyIt() {
        val m = arrayOf(doubleArrayOf(4.0, 1.3, -0.2), doubleArrayOf(1.3, 2.5, 0.7), doubleArrayOf(-0.2, 0.7, 1e-6))
        val found = Planes.eigen(m)
        for ((value, v) in found) {
            for (i in 0..2) assertEquals(value * v[i], (0..2).sumOf { m[i][it] * v[it] }, 1e-9)
            assertEquals(1.0, Math.sqrt(v.sumOf { it * it }), 1e-9)
        }
        assertEquals(true, found.zipWithNext().all { (a, b) -> a.first <= b.first })
        assertEquals(4.0 + 2.5 + 1e-6, found.sumOf { it.first }, 1e-9)
    }

    // A plane dipping 45° east has its upward pole leaning 45° east: (sin 45°, 0, cos 45°) in east, north, up.
    // Either way along the pole, and at any length, it is the same plane.
    @Test
    fun aPoleEitherWayAndAtAnyLengthGivesItsPlane() {
        val s = Math.sqrt(0.5)
        for (v in listOf(doubleArrayOf(s, 0.0, s), doubleArrayOf(-s, 0.0, -s), doubleArrayOf(1000.0, 0.0, 1000.0), doubleArrayOf(1e-9, 0.0, 1e-9))) {
            val p = Planes.planeOf(v)
            assertEquals(90.0, p.dipDirection!!, 1e-9)
            assertEquals(45.0, p.dip, 1e-9)
        }
        // A pole 0.01° off the vertical is below the 0.05° that counts as level: no dip direction.
        val nearly = Math.toRadians(0.01)
        assertEquals(Planes.Plane(null, 0.0), Planes.planeOf(doubleArrayOf(Math.sin(nearly), 0.0, Math.cos(nearly))))
        assertEquals(Planes.Plane(null, 0.0), Planes.planeOf(doubleArrayOf(0.0, 0.0, -3.0)))
        // A level pole is a vertical plane, dipping 90° to one side of it or the other.
        val upright = Planes.planeOf(doubleArrayOf(0.0, 1.0, 0.0))
        assertEquals(90.0, upright.dip, 1e-9)
        kotlin.test.assertTrue(upright.dipDirection!! == 0.0 || upright.dipDirection == 180.0)
    }

    // (0, 1, −1) points north and down at 45°; the same line given upwards is turned down. A level line is given trending below 180°.
    @Test
    fun aLineEitherWayIsGivenPlungingDownAndALevelOneTrendingBelow180() {
        for (v in listOf(doubleArrayOf(0.0, 1.0, -1.0), doubleArrayOf(0.0, -1.0, 1.0), doubleArrayOf(0.0, 1e-9, -1e-9))) {
            val l = Planes.lineOf(v)
            assertEquals(0.0, l.trend, 1e-9)
            assertEquals(45.0, l.plunge, 1e-9)
        }
        assertEquals(90.0, Planes.lineOf(doubleArrayOf(-5.0, 0.0, 0.0)).trend, 1e-9)
        assertEquals(90.0, Planes.lineOf(doubleArrayOf(5.0, 0.0, 0.0)).trend, 1e-9)
        val almostLevel = Planes.lineOf(doubleArrayOf(0.0, -1.0, 1e-15))
        assertEquals(0.0, almostLevel.trend, 1e-9)
        assertEquals(0.0, almostLevel.plunge, 1e-9)
        assertEquals(90.0, Planes.lineOf(doubleArrayOf(0.0, 0.0, 2.0)).plunge, 1e-9)
    }

    // The sum of each vector times itself, by hand: e₁e₁ + e₂e₂ + (0.6, 0.8, 0)(0.6, 0.8, 0).
    @Test
    fun theOrientationMatrixSumsEachVectorTimesItself() {
        val m = Planes.orientation(listOf(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 1.0, 0.0), doubleArrayOf(0.6, 0.8, 0.0)))
        val expected = listOf(listOf(1.36, 0.48, 0.0), listOf(0.48, 1.64, 0.0), listOf(0.0, 0.0, 0.0))
        for (i in 0..2) for (j in 0..2) assertEquals(expected[i][j], m[i][j], 1e-12)
        kotlin.test.assertTrue(Planes.orientation(emptyList()).all { row -> row.all { it == 0.0 } })
    }
}
