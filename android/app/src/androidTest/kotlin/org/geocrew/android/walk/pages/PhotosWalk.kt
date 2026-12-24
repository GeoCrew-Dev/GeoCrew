package org.geocrew.android.walk.pages

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** From a point's form: a photo, a video and a sound taken with the emulator's camera and microphone, and kept on the point. */
class PhotosWalk : Walk() {
    private fun form() {
        open(Sample(look.chinese).also { it.make(this) }.project)
        tapMap(Sample.LONGITUDE, Sample.LATITUDE)
        tap(R.string.attachment_add)
    }

    @Test
    fun aPhoto() {
        form()
        shot("what-to-add")
        tap(R.string.attachment_camera)
        // The shutter says what the menu said.
        see(R.string.attachment_camera)
        shot("camera")
        tap(R.string.attachment_camera)
        see(R.string.attachment_remove, seconds = 40)
        scrollTo(R.string.attachment_remove)
        shot("on-the-form")
        tap(R.string.save)
        see(R.string.map_unsaved_short)
    }

    @Test
    fun aSound() {
        form()
        tap(R.string.note_title)
        see(R.string.note_stop)
        Thread.sleep(2_000)
        shot("recording")
        tap(R.string.note_stop)
        see(R.string.note_keep)
        shot("recorded")
        tap(R.string.note_keep)
        see(R.string.attachment_remove)
        scrollTo(R.string.attachment_remove)
        shot("on-the-form")
    }

    @Test
    fun aVideo() {
        form()
        tap(R.string.film_title)
        see(R.string.film_start)
        tap(R.string.film_start)
        see(R.string.note_stop)
        Thread.sleep(3_000)
        shot("filming")
        tap(R.string.note_stop)
        see(R.string.attachment_remove, seconds = 40)
        scrollTo(R.string.attachment_remove)
        shot("on-the-form")
    }
}
