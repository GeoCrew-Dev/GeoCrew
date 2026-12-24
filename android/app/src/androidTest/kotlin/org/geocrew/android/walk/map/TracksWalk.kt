package org.geocrew.android.walk.map

import java.io.File
import org.geocrew.android.R
import org.geocrew.android.walk.Look
import org.geocrew.android.walk.Phone
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.tracks.TrackGpx
import org.geocrew.core.project.tracks.TrackStats
import org.geocrew.storage.Projects
import org.geocrew.storage.Workspace
import org.junit.After
import org.junit.Test

/** Tracks: a pause kept, times and heights that go out as GPX, a project deleted with its track unfinished, and one whose project is gone already. */
class TracksWalk : Walk() {
    @After
    fun forget() = graph.tracks.discard()

    private fun project(name: String) {
        act(Workspace.CREATE, """{"name": "$name", "language": "${if (look.chinese) "zh" else "en"}"}""")
        act(Workspace.CLOSE)
    }

    private fun startTrack() {
        tap(R.string.map_menu)
        tap(R.string.menu_location)
        tap(R.string.tool_track)
    }

    // Walks north so many steps of 20 m, from [from].
    private fun walkOn(from: Int, steps: Int) {
        for (i in from until from + steps) {
            val before = graph.tracks.track.value?.points?.size ?: 0
            Phone.standAt(Sample.LONGITUDE, Sample.LATITUDE + i * 1.8e-4)
            until("a point of the track", 30) { (graph.tracks.track.value?.points?.size ?: 0) > before }
        }
    }

    private fun onMapNear() = until("the map to be where the phone is") { onMap { _, map -> map.cameraPosition.zoom >= 15.9 } }

    @Test
    fun aTrackIsSavedWithItsTimes() {
        look.oneOf(Look.ZH_DARK, Look.EN_WIDE)
        project("TRACK")
        open("TRACK")
        Phone.standAt(Sample.LONGITUDE, Sample.LATITUDE)
        startTrack()
        walkOn(1, 4)
        tap(R.string.track_pause)
        see(R.string.track_paused)
        shot("paused")
        tap(R.string.track_resume)
        walkOn(8, 3)
        tap(R.string.track_finish)
        shot("new-layer")
        tap(R.string.project_create)
        shot("form")
        tap(R.string.save)
        until("the track to be in the project") { graph.tracks.track.value == null }
        // What the track comes to, from its line's form, and again on the map.
        // Close enough for the line of a hundred metres to be on the map at all.
        act("map.go_to", """{"longitude": ${Sample.LONGITUDE}, "latitude": ${Sample.LATITUDE + 3 * 1.8e-4}, "zoom": 16}""")
        onMapNear()
        tapMap(Sample.LONGITUDE, Sample.LATITUDE + 3 * 1.8e-4)
        tap(R.string.track_details)
        see(R.string.track_climb)
        shot("details")
        tap(R.string.track_replay)
        see(R.string.replay_slider)
        shot("replay")
        until("the replay to end", 40) { shows(words(R.string.replay_play)) }
        shot("replay-end")
        tap(R.string.close)
        gone(R.string.replay_slider)
        tap(R.string.save)
        tap(R.string.map_menu)
        tap(R.string.menu_data)
        tap(R.string.layer_export)
        tap(R.string.format_gpx)
        see(R.string.share)
        shot("gpx")
        val file = File(projects, Projects.EXPORTS).listFiles().orEmpty().single { it.extension == "gpx" }
        val track = file.inputStream().use { TrackGpx.read(it) }.single()
        check(track.timed && track.parts.size == 2 && track.parts.all { p -> p.all { it.height != null } }) { "the file has no times, heights or pause: ${file.readText().take(600)}" }
        check(TrackStats.of(track).metres in 90.0..150.0) { "length ${TrackStats.of(track).metres}" }
        tap(R.string.ok)
    }

    @Test
    fun aProjectWithItsTrackUnfinished() {
        look.oneOf(Look.ZH_BIG, Look.EN_LIGHT)
        project("GOING")
        project("OTHER")
        open("GOING")
        Phone.standAt(Sample.LONGITUDE, Sample.LATITUDE)
        startTrack()
        walkOn(1, 2)
        tap(R.string.track_pause)
        tap(R.string.map_leave)
        // In the file manager, its folder.
        tap(R.string.files)
        tap(ProjectFormat.PROJECTS)
        tap(R.string.files_more, beside = "GOING")
        tap(R.string.delete)
        see(words(R.string.files_delete_track_title, "GOING"))
        shot("delete")
        tap(R.string.cancel)
        // Another app deletes it all the same: from any project, the track can be brought in or thrown away.
        check(File(projects, "${ProjectFormat.PROJECTS}/GOING").deleteRecursively())
        open()
        open("OTHER")
        startTrack()
        see(words(R.string.track_of_gone_project, "GOING"))
        shot("gone")
        tap(R.string.track_take_over)
        see(R.string.project_create)
        shot("taken-over")
        tap(R.string.cancel)
        check(graph.tracks.track.value?.projectName == "OTHER")
        tap(R.string.track_discard)
        shot("discard")
        tap(R.string.track_discard)
        until("no track") { graph.tracks.track.value == null }
    }
}
