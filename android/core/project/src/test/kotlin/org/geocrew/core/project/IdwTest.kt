package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class IdwTest {
    @Test
    fun aFarSampleWeighsLittleAndTinyValuesKeepTheirSize() {
        // Two samples 50 m either side and one 100 km straight off. Worked out by hand as weights over their sum:
        // 1/2500 each and 1/100000², so the far one's share is 1/(1 + 2 × 10¹⁰/2500) = 1/8000001 and the value is
        // 15 (1 - 1/8000001) + 1000/8000001.
        val samples = listOf(Triple(0.0, 0.0, 10.0), Triple(100.0, 0.0, 20.0), Triple(50.0, 100_000.0, 1000.0))
        val far = 1.0 / 8_000_001
        assertEquals(15 * (1 - far) + 1000 * far, Idw.at(samples, 50.0, 0.0, 2.0)!!, 1e-12)
        // Power 1 at a place a third of the way: weights 3/100 and 3/200, so (10 × 2 + 20) / 3.
        assertEquals(40.0 / 3, Idw.at(samples.take(2), 100.0 / 3, 0.0, 1.0)!!, 1e-12)
        // Values of a few parts in ten million do not round to nothing: half way, the mean.
        val tiny = listOf(Triple(0.0, 0.0, 3.2e-7), Triple(0.0, 7.3, 4.1e-7))
        assertEquals(3.65e-7, Idw.at(tiny, 0.0, 3.65, 2.0)!!, 1e-20)
    }

    @Test
    fun aPlaceOnSamplesTakesTheirMeanAndBrokenSamplesArePassedOver() {
        // Two samples on the same spot (and one within half a millimetre): their mean, whatever the others.
        val samples = listOf(
            Triple(5.0, 5.0, 1.0), Triple(5.0, 5.0, 3.0), Triple(5.0004, 5.0, 5.0), Triple(500.0, 5.0, 1e6),
            Triple(Double.NaN, 0.0, 7.0), Triple(1.0, 1.0, Double.NaN),
        )
        assertEquals(3.0, Idw.at(samples, 5.0, 5.0, 2.0)!!, 1e-12)
        // Only the broken ones: no value.
        assertNull(Idw.at(samples.takeLast(2), 0.0, 0.0, 2.0))
        assertNull(Idw.at(emptyList(), 0.0, 0.0, 2.0))
    }
}
