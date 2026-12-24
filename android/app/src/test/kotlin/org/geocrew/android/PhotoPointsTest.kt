package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.project.tracks.PhotoInfo
import org.geocrew.core.project.tracks.PhotoTracks
import org.geocrew.core.project.tracks.RecordedTrack
import org.geocrew.core.project.tracks.TrackSpot

class PhotoPointsTest {
    private fun photo(name: String) = PhotoFile("content://photos/$name", name, 1, null)

    private val track = RecordedTrack(null, listOf(List(3) { TrackSpot(108.0 + it, 34.0, null, 6.04, 1_000_000L + it * 60_000) }))

    private fun batch(vararg photos: Pair<String, PhotoInfo?>) = PhotoPoints("测区").apply {
        this.photos = photos.map { photo(it.first) }
        for ((name, info) in photos) read["content://photos/$name"] = info
    }

    @Test
    fun onlyPhotosWithAPlaceThatAreTickedGo() {
        val state = batch("a.jpg" to PhotoInfo(108.5, 34.5), "b.jpg" to PhotoInfo(taken = 1_030_000), "c.jpg" to null, "d.jpg" to PhotoInfo(), "e.jpg" to PhotoInfo(109.5, 34.5))
        state.left = setOf("content://photos/e.jpg")
        assertEquals(listOf("a.jpg"), state.fates(PhotoTracks(emptyList())).filter { it.goes }.map { it.photo.name })
        assertEquals(listOf("b.jpg", "a.jpg"), state.fates(PhotoTracks(listOf(track))).filter { it.goes }.map { it.photo.name })
        // With the clock put right by an hour it was not on the track.
        state.setBehind(3_600_000)
        assertEquals(listOf("a.jpg"), state.fates(PhotoTracks(listOf(track))).filter { it.goes }.map { it.photo.name })
    }

    // A camera eight hours behind and a phone that is right: only the camera's times are changed, and the numbers go by when they were taken.
    @Test
    fun photosGoInTheOrderTheyWereTakenByTheRightTime() {
        val hour = 3_600_000L
        val long = RecordedTrack(null, listOf(List(10) { TrackSpot(108.0 + it / 10.0, 34.0, null, 5.0, it * hour) }))
        val state = batch("z.jpg" to PhotoInfo(), "phone 2.jpg" to PhotoInfo(108.5, 34.5, taken = 9 * hour), "camera.jpg" to PhotoInfo(taken = hour / 2), "phone 1.jpg" to PhotoInfo(108.1, 34.5, taken = 8 * hour))
        state.setBehind(8 * hour)
        val fates = state.fates(PhotoTracks(listOf(long)))
        assertEquals(listOf("phone 1.jpg", "camera.jpg", "phone 2.jpg", "z.jpg"), fates.map { it.photo.name })
        assertEquals(listOf(8 * hour, 8 * hour + hour / 2, 9 * hour, null), fates.map { it.place?.spot?.time })
        assertEquals("D013", firstNumber(Json.parseToJsonElement("""{"fields": [{"name": "点名", "type": "string"}], "features": [{"properties": {"点名": "D012"}}]}""").jsonObject))
        assertNull(firstNumber(Json.parseToJsonElement("""{"fields": [{"name": "岩性", "type": "string"}], "features": []}""").jsonObject))
    }

    @Test
    fun theClocksErrorIsTypedInParts() {
        val state = PhotoPoints("测区")
        assertEquals(0, state.behind)
        state.setBehind(-(8 * 3600 + 5) * 1000L)
        assertEquals(listOf("8", "0", "5"), listOf(state.hours, state.minutes, state.seconds))
        assertEquals(true, state.ahead)
        assertEquals(-28_805_000, state.behind)
        state.minutes = " 7 "
        assertEquals(-29_225_000, state.behind)
        for (bad in listOf("-1", "1.5", "一")) {
            state.seconds = bad
            assertNull(state.behind, bad)
        }
    }

    @Test
    fun pointsAreNamedOnAndSayHowTheyWereFound() {
        val going = batch("IMG 2.x.HEIC" to PhotoInfo(taken = 1_030_000), "IMG_1.jpg" to PhotoInfo(108.5, 34.5, accuracy = 4.804, taken = 1_000_000), "~.jpg" to PhotoInfo(1.0, 1.0)).fates(PhotoTracks(listOf(track)))
        val layer = Json.parseToJsonElement(
            """{"fields": [{"name": "点名", "type": "string"}, {"name": "定位误差（米）", "type": "real"}, {"name": "定位方式", "type": "string"}],
                "features": [{"properties": {"点名": "D009"}}, {"properties": {"点名": null}}], "hidden": [{"properties": {"点名": "D0112"}}]}""",
        ).jsonObject
        val how = { by: Any -> "$by" }
        assertEquals(
            listOf("""{"点名":"D0113","定位误差（米）":4.8,"定位方式":"PHOTO"}""", """{"点名":"D0114","定位误差（米）":6.04,"定位方式":"TRACK"}""", """{"点名":"D0115","定位方式":"PHOTO"}"""),
            photoValues(layer, going, numbered = true, how).map { it.toString() }, "on from the last one, also of those a filter leaves out",
        )
        assertEquals(listOf("IMG_1", "IMG 2.x", "~"), photoValues(layer, going, numbered = false, how).map { it["点名"].toString().trim('"') })
        // A name that is picked from a list takes no other; a layer with no name has none.
        val picky = Json.parseToJsonElement("""{"fields": [{"name": "点名", "type": "string", "options": ["甲"]}], "features": []}""").jsonObject
        assertEquals("{}", photoValues(picky, going, true, how).first().toString())
        assertEquals("{}", photoValues(null, going, true, how).first().toString())
    }

    @Test
    fun aPickersAddressIsAPathWhereItIsOne() {
        fun path(id: String) = documentPath(id, "/storage/emulated/0")
        assertEquals("/storage/emulated/0/DCIM/Camera/a b.jpg", path("primary:DCIM/Camera/a b.jpg"))
        assertEquals("/storage/1A2B-3C4D/DCIM/a.jpg", path("1A2B-3C4D:DCIM/a.jpg"))
        for (none in listOf("primary:../../data/x.jpg", "msf:123", "home", "acc=1;doc=encoded=x")) assertNull(path(none), none)
    }

    @Test
    fun anAttachmentSaysWhatThePhotoDoes() {
        assertNull(photoNote(PhotoInfo(), null))
        assertEquals(
            """{"azimuth":87.1,"longitude":108.5,"latitude":34.5,"accuracy":4.8,"taken":"1970-01-01T00:16:40Z"}""",
            photoNote(PhotoInfo(108.5, 34.5, 400.0, 4.8, azimuth = 87.1, taken = 5), 1_000_000).toString(),
        )
    }
}
