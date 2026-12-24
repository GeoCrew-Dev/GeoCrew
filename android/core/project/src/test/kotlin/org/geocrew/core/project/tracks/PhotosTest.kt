package org.geocrew.core.project.tracks

import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhotosTest {
    private val china = ZoneId.of("Asia/Shanghai")

    private fun read(vararg tags: Pair<String, String>) = PhotoInfo.of(china) { tags.toMap()[it] }
    private fun ms(utc: String) = Instant.parse(utc).toEpochMilli()

    private val here = arrayOf("GPSLatitude" to "34/1,12/1,3456/100", "GPSLatitudeRef" to "N", "GPSLongitude" to "108/1,57/1,0/1", "GPSLongitudeRef" to "E")

    @Test
    fun aPhonesPhotoSaysWhereAndWhen() {
        val p = read(
            *here, "GPSAltitude" to "4125/10", "GPSAltitudeRef" to "0", "GPSHPositioningError" to "48/10", "GPSImgDirection" to "8712/100", "GPSImgDirectionRef" to "T",
            "DateTimeOriginal" to "2026:12:24 10:11:12", "OffsetTimeOriginal" to "+08:00",
        )
        // 34 + 12/60 + 34.56/3600 and 108 + 57/60, by hand.
        assertEquals(34.2096, p.latitude!!, 1e-9)
        assertEquals(108.95, p.longitude!!, 1e-9)
        assertEquals(listOf(412.5, 4.8, 87.12, null), listOf(p.height, p.accuracy, p.azimuth, p.magneticAzimuth))
        assertEquals(ms("2026-12-24T02:11:12Z"), p.taken)
        val south = read("GPSLatitude" to "33/1,30/1", "GPSLatitudeRef" to "S", "GPSLongitude" to "70.5", "GPSLongitudeRef" to "W", "GPSAltitude" to "12/1", "GPSAltitudeRef" to "1", "GPSImgDirection" to "360/1", "GPSImgDirectionRef" to "M")
        assertEquals(listOf(-33.5, -70.5, -12.0, null, 0.0), listOf(south.latitude, south.longitude, south.height, south.azimuth, south.magneticAzimuth))
    }

    @Test
    fun aPlaceThatIsNoneIsNotTaken() {
        fun place(vararg tags: Pair<String, String>) = read(*here, *tags).placed
        assertTrue(place())
        for ((what, tags) in mapOf(
            "noughts" to arrayOf("GPSLatitude" to "0/1,0/1,0/1", "GPSLongitude" to "0/1,0/1,0/1"),
            "nought over nought" to arrayOf("GPSLatitude" to "0/0,0/0,0/0"),
            "past the pole" to arrayOf("GPSLatitude" to "91/1,0/1,0/1"),
            "no side" to arrayOf("GPSLatitudeRef" to ""),
            "no words" to arrayOf("GPSLongitude" to "   "),
            "words" to arrayOf("GPSLongitude" to "somewhere"),
        )) assertEquals(false, place(*tags), what)
        // On the equator or the meridian one of the two is nought.
        assertTrue(place("GPSLatitude" to "0/1,0/1,0/1"))
    }

    @Test
    fun theClocksZoneIsFoundWhereItCanBe() {
        val clock = "DateTimeOriginal" to "2026:12:24 10:11:12"
        assertEquals(ms("2026-12-24T02:11:12Z"), read(clock).taken, "the phone's")
        assertEquals(ms("2026-12-24T04:41:12Z"), read(clock, "OffsetTimeOriginal" to "+05:30").taken, "its own")
        // The fix is 40 s old, in UTC: ten hours, as in Vladivostok.
        assertEquals(ms("2026-12-24T00:11:12Z"), read(clock, "GPSDateStamp" to "2026:12:24", "GPSTimeStamp" to "00:10:32").taken)
        assertEquals(ms("2026-12-24T00:11:12Z"), read(clock, "GPSDateStamp" to "2026:12:24", "GPSTimeStamp" to "0/1,10/1,3200/100").taken)
        // Seven minutes off any zone, or years off: no help.
        assertEquals(ms("2026-12-24T02:11:12Z"), read(clock, "GPSDateStamp" to "2026:12:24", "GPSTimeStamp" to "02:04:00").taken)
        assertEquals(ms("2026-12-24T02:11:12Z"), read(clock, "GPSDateStamp" to "2019:01:06", "GPSTimeStamp" to "02:11:12").taken)
        for (none in listOf("0000:00:00 00:00:00", "    :  :     :  :  ", "1980:01:01 00:00:00", "2026:13:24 10:11:12", "today", "")) assertNull(read("DateTimeOriginal" to none).taken, none)
        assertNotNull(read("DateTimeDigitized" to "2026-12-24T10:11:12").taken)
        assertNull(read("DateTime" to "2026:12:24 10:11:12").taken, "when the file was changed is not when it was taken")
    }

    // North by 0.001 of a degree a minute from 34 N at 02:00, then a pause of an hour, then on.
    private val track = RecordedTrack("一", listOf(
        List(11) { TrackSpot(108.0, 34.0 + it * 0.001, 400.0 + it, 5.0, ms("2026-12-24T02:00:00Z") + it * 60_000L) },
        List(11) { TrackSpot(108.1, 34.0 + it * 0.001, null, null, ms("2026-12-24T03:10:00Z") + it * 60_000L) },
    ))

    private fun at(utc: String) = PhotoInfo(taken = ms(utc))

    @Test
    fun aPhotoWithoutAPlaceGoesWhereTheTrackWas() {
        val tracks = PhotoTracks(listOf(RecordedTrack("没有时间", listOf(listOf(TrackSpot(1.0, 1.0)))), track))
        val found = tracks.place(at("2026-12-24T02:02:30Z"))
        assertEquals(PhotoPlace.By.TRACK, found.by)
        assertEquals(34.0025, found.spot!!.latitude, 1e-12)
        assertEquals(402.5, found.spot!!.height!!, 1e-9)
        assertEquals(PhotoPlace.Why.GAP, tracks.place(at("2026-12-24T02:40:00Z")).why, "in the pause")
        assertEquals(PhotoPlace(why = PhotoPlace.Why.OUTSIDE, away = 40 * 60_000L), tracks.place(at("2026-12-24T04:00:00Z")))
        assertEquals(PhotoPlace(why = PhotoPlace.Why.OUTSIDE, away = -60_000L), tracks.place(at("2026-12-24T01:59:00Z")))
        // The camera was a minute slow.
        assertEquals(34.0, tracks.place(at("2026-12-24T01:59:00Z"), 60_000).spot!!.latitude)
        assertEquals(PhotoPlace.Why.NO_TIME, tracks.place(PhotoInfo()).why)
        assertEquals(PhotoPlace.Why.NO_TIME, PhotoTracks(emptyList()).place(PhotoInfo()).why, "a track would not help it")
        assertEquals(PhotoPlace.Why.NO_POSITION, PhotoTracks(emptyList()).place(at("2026-12-24T02:02:30Z")).why)
        // Its own position goes before the track's, whatever the time.
        val own = tracks.place(PhotoInfo(109.0, 35.0, accuracy = 4.0, taken = ms("2026-12-24T02:02:30Z")))
        assertEquals(PhotoPlace.By.PHOTO to 109.0, own.by to own.spot!!.longitude)
    }

    @Test
    fun aClockInAnotherZoneIsGuessedForTheUserToTake() {
        val tracks = PhotoTracks(listOf(track))
        // On Beijing time taken for UTC: eight hours ahead.
        val photos = listOf(at("2026-12-24T10:01:00Z"), at("2026-12-24T10:09:30Z"), at("2026-12-24T11:15:00Z"), PhotoInfo(108.0, 34.0), PhotoInfo())
        assertEquals(-8 * 3_600_000L, tracks.suggest(photos))
        assertNull(tracks.suggest(photos, -8 * 3_600_000L), "all are found already")
        assertNull(tracks.suggest(listOf(at("2026-12-20T10:01:00Z"))), "days off is another day's photo")
        assertNull(PhotoTracks(emptyList()).suggest(photos))
    }

    @Test
    fun aDaysPhotosOnADaysTrackTakeNoTime() {
        val start = ms("2026-12-24T00:00:00Z")
        val day = RecordedTrack(null, listOf(List(86_400) { TrackSpot(108.0 + it * 1e-6, 34.0, null, null, start + it * 1000L) }))
        val tracks = PhotoTracks(listOf(day))
        val photos = List(1_000) { PhotoInfo(taken = start + 9 * 3_600_000L + 2 * 86_400_000L + it * 1000L) }
        val began = System.nanoTime()
        // Two days ahead: no zone brings that back.
        assertNull(tracks.suggest(photos))
        assertTrue(photos.all { tracks.place(it, -2 * 86_400_000L).spot != null })
        assertTrue(System.nanoTime() - began < 3_000_000_000L)
    }
}
