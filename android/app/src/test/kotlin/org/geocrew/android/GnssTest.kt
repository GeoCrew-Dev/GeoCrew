package org.geocrew.android

import android.location.GnssStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GnssTest {
    @Test
    fun satellitesGoBySystemTheMostUsedFirstWithTheSignalOfThoseUsed() {
        val rows = satelliteRows(
            listOf(
                Satellite(GnssStatus.CONSTELLATION_GPS, used = true, signal = 30f),
                Satellite(GnssStatus.CONSTELLATION_BEIDOU, used = true, signal = 40f),
                Satellite(GnssStatus.CONSTELLATION_BEIDOU, used = true, signal = 44f),
                Satellite(GnssStatus.CONSTELLATION_BEIDOU, used = false, signal = 12f),
                Satellite(GnssStatus.CONSTELLATION_GLONASS, used = false, signal = 20f),
            ),
        )
        assertEquals(listOf(GnssStatus.CONSTELLATION_BEIDOU, GnssStatus.CONSTELLATION_GPS, GnssStatus.CONSTELLATION_GLONASS), rows.map { it.system })
        assertEquals(SatelliteRow(GnssStatus.CONSTELLATION_BEIDOU, used = 2, heard = 3, signal = 42f), rows[0])
        assertNull(rows[2].signal, "none used: no signal to give")
    }

    @Test
    fun everySystemHasANameAndAnUnknownOneTheOther() {
        assertEquals(R.string.gnss_beidou, systemName(GnssStatus.CONSTELLATION_BEIDOU))
        assertEquals(R.string.gnss_irnss, systemName(GnssStatus.CONSTELLATION_IRNSS))
        assertEquals(R.string.gnss_other, systemName(GnssStatus.CONSTELLATION_UNKNOWN))
        assertEquals(R.string.gnss_other, systemName(42))
    }

    @Test
    fun theAgeOfAPositionIsInWholeSecondsAndNeverBelowNothing() {
        assertEquals(3, ageSeconds(1_000_000_000L, 4_900_000_000L))
        assertEquals(0, ageSeconds(5_000_000_000L, 4_000_000_000L))
    }
}
