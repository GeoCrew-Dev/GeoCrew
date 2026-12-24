package org.geocrew.android.walk.map

import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.android.R
import org.geocrew.android.walk.Look
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.tracks.RecordedTrack
import org.geocrew.core.project.tracks.TrackGpx
import org.geocrew.core.project.tracks.TrackSpot
import org.geocrew.storage.AttachmentActions
import org.geocrew.storage.Workspace
import org.junit.After
import org.junit.Test

/** A day's photos made points: one that knows its place, two a camera eight hours fast took on the way, and one of nowhere. */
class PhotosWalk : Walk() {
    private val folder get() = File(projects, "DCIM-walk")

    @After
    fun forget() {
        graph.photoPicker = null
        graph.photoPoints = null
        folder.deleteRecursively()
    }

    private fun photo(name: String, colour: Int, place: Pair<Double, Double>? = null, taken: Instant? = null): File {
        val file = File(folder.apply { mkdirs() }, name)
        val picture = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        val exif = ExifInterface(file)
        fun degrees(x: Double): String = "${x.toInt()}/1,${(x * 60 % 60).toInt()}/1,${Math.round(x * 3600 % 60 * 1000)}/1000"
        place?.let { (x, y) ->
            exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, degrees(x))
            exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "E")
            exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE, degrees(y))
            exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
        }
        taken?.let { exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss").format(it.atZone(ZoneId.systemDefault()))) }
        exif.saveAttributes()
        return file
    }

    // A project with a layer for points and a track of ten minutes going north, saved with its times.
    private fun project(points: String) {
        val language = if (look.chinese) "zh" else "en"
        act(Workspace.CREATE, """{"name": "PHOTOS", "language": "$language"}""")
        act(Workspace.LAYER_CREATE, """{"name": "TRACKS", "language": "$language", "template": "track"}""")
        act(Workspace.LAYER_CREATE, """{"name": "$points", "language": "$language"}""")
        val spots = List(11) { TrackSpot(Sample.LONGITUDE, Sample.LATITUDE + it * 5e-4, 400.0, 5.0, BEGAN.toEpochMilli() + it * 60_000L) }
        val gpx = File(projects, "walk.gpx")
        gpx.bufferedWriter().use { TrackGpx.write(it, RecordedTrack("walk", listOf(spots))) }
        val file = act(AttachmentActions.IMPORT, buildJsonObject { put("path", gpx.path); put("type", TrackGpx.TYPE) }.toString())
        gpx.delete()
        act(Editing.START, """{"layer": "TRACKS"}""")
        act(
            Editing.ADD,
            buildJsonObject {
                put("layer", "TRACKS")
                put("geometry", buildJsonObject {
                    put("type", "LineString")
                    putJsonArray("coordinates") { for (s in listOf(spots.first(), spots.last())) add(buildJsonArray { add(s.longitude); add(s.latitude) }) }
                })
                putJsonArray("attachments") { add(file) }
            }.toString(),
        )
        act(Editing.SAVE_ALL)
        act(Workspace.CLOSE)
    }

    private fun toPhotos() {
        tap(R.string.map_menu)
        tap(R.string.menu_edit)
        tap(R.string.photos_title)
    }

    @Test
    fun aBatchOfPhotosBecomesPoints() {
        look.oneOf(Look.ZH_BIG, Look.EN_WIDE)
        val points = if (look.chinese) "照片点" else "Photo points"
        project(points)
        val fast = 8 * 3600L
        val photos = listOf(
            photo("phone.jpg", Color.RED, Sample.LONGITUDE + 0.002 to Sample.LATITUDE + 0.001, BEGAN.plusSeconds(100)),
            photo("camera1.jpg", Color.GREEN, taken = BEGAN.plusSeconds(120 + fast)),
            photo("camera2.jpg", Color.BLUE, taken = BEGAN.plusSeconds(480 + fast)),
            photo("screenshot.jpg", Color.GRAY),
        )
        graph.photoPicker = { photos.map(Uri::fromFile) }
        open("PHOTOS")
        toPhotos()
        see(R.string.photos_about)
        shot("empty")
        tap(R.string.photos_pick)
        see(R.string.photos_pick_layer_first)
        tap(points)
        shot("picked")
        scrollTo("screenshot.jpg")
        scrollTo(R.string.photos_no_time)
        shot("list")
        // The track: the camera's photos are eight hours after it, which the app sees and the user takes.
        scrollTo(R.string.photos_tracks)
        tap("walk")
        scrollTo(R.string.photos_clock)
        tap(words(R.string.photos_guess_ahead, counted(R.plurals.photos_some_hours, 8), counted(R.plurals.photos_guess_finds, 2)))
        shot("clock")
        see(counted(R.plurals.photos_save, 3))
        tap(R.string.photos_on_map)
        see(counted(R.plurals.photos_shown, 3))
        seeOnMap("#ff6d00", Sample.LONGITUDE + 0.002, Sample.LATITUDE + 0.001)
        seeOnMap("#ff6d00", Sample.LONGITUDE, Sample.LATITUDE + 2 * 5e-4)
        shot("on-map")
        tap(R.string.photos_back)
        see(R.string.photos_on_map)
        tap(counted(R.plurals.photos_save, 3))
        see(words(R.string.photos_added, 3, points))
        shot("added")
        val listed = act(AttachmentActions.ALL, """{"layer": "$points"}""").jsonObject.getValue("attachments").jsonArray
        check(listed.size == 3) { "$listed" }
        // Each point has its own photo.
        act("map.go_to", """{"longitude": ${Sample.LONGITUDE}, "latitude": ${Sample.LATITUDE + 8 * 5e-4}, "zoom": 17}""")
        until("the map to be where the point is") { onMap { _, map -> map.cameraPosition.zoom >= 16.9 } }
        tapMap(Sample.LONGITUDE, Sample.LATITUDE + 8 * 5e-4)
        see(R.string.attachment_add)
        see("D003")
        shot("point")
        tap(R.string.close)
        // The same photos again: those there already are not ticked.
        toPhotos()
        tap(R.string.photos_pick)
        tap(points)
        scrollTo("phone.jpg")
        see(R.string.photos_there)
        shot("again")
        tap(R.string.close)
        tap(R.string.photos_drop)
        gone(R.string.photos_pick_more)
    }


    private companion object {
        val BEGAN: Instant = Instant.parse("2026-12-20T02:00:00Z")
    }
}
