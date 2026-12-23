package org.geocrew.android

import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Test

class RasterPyramidTest {
    @Test
    fun aRasterThatGotAPyramidIsOpenedAndDrawnAnew() {
        val dir = Files.createTempDirectory("rasters").toFile()
        try {
            val tif = File(dir, "影像.tif").apply { writeText("a raster") }
            val before = RasterTiles.version(tif)
            assertEquals(tif.path, RasterTiles.source(tif).path)
            File(dir, "影像.tif.ovr").writeText("its smaller copies")
            // The native library keeps what it opened by path: another path, the same file.
            val source = RasterTiles.source(tif)
            assertNotEquals(tif.path, source.path)
            assertEquals(tif.canonicalPath, source.canonicalPath)
            assertTrue(source.exists())
            // MapLibre keeps sources and tiles by version: another one, and the same however the file is written.
            assertNotEquals(before, RasterTiles.version(tif))
            assertEquals(RasterTiles.version(tif), RasterTiles.version(source))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aRasterSaysHowBigItsPyramidWouldBe() {
        fun of(extra: String) = listedRasters(Json.parseToJsonElement("""{"rasters": [{"id": "r", "name": "影像", "path": "/a.tif", "info": {}$extra}]}""").jsonObject).single().pyramid
        assertEquals(11_000_000_000L, of(""", "wants_pyramid": 11000000000"""))
        assertNull(of(""))
    }
}
