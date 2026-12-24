package org.geocrew.android

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TrackFilesTest {
    private val projects = File("/sdcard/GeoCrew/工程")
    private val track = Track("p", "北坡", 0, emptyList(), 0.0, recording = true)
    private fun takes(vararg paths: String) = takesProjectOf(track, projects, paths.toList())

    @Test
    fun aTrackLosesItsProjectWithItsFolderOrOneAboveOrItsFile() {
        assertTrue(takes("/sdcard/GeoCrew/工程/北坡"))
        assertTrue(takes("/sdcard/GeoCrew/导出/x.zip", "/sdcard/GeoCrew/工程"))
        assertTrue(takes("/sdcard/GeoCrew/工程/北坡/北坡.gpkg"))
        // The phone's storage takes names in any case for the same.
        assertTrue(takes("/sdcard/geocrew/工程/北坡"))
        // Another whose name begins the same, and what is in its folder but not the project.
        assertFalse(takes("/sdcard/GeoCrew/工程/北坡 2"))
        assertFalse(takes("/sdcard/GeoCrew/工程/北坡/快照/2026-12-24.gpkg"))
        assertFalse(takes())
    }
}
