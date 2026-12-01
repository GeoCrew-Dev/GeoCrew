package org.geocrew.android

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

// A track file the process died writing: the line cut short is ended, so the next point is a line of its own.
class TrackFileTest {
    private val file = File(createTempDirectory("track").toFile(), "track.csv")

    @Test
    fun aLineCutShortIsEndedAndTheNextPointKept() {
        file.writeText("geocrew-track 1,p,0,工程\n1,114.3,30.6,,5.0\n2,114.3")
        endLine(file)
        file.appendText("3,114.4,30.7,,4.0\n")
        assertEquals(listOf("geocrew-track 1,p,0,工程", "1,114.3,30.6,,5.0", "2,114.3", "3,114.4,30.7,,4.0"), file.readLines())
        endLine(file)
        assertEquals(4, file.readLines().size, "a whole file is left as it is")
        File(file.parentFile, "empty").apply { writeText("") }.also { endLine(it); assertEquals("", it.readText()) }
    }
}
