package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.hypot
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.project.LongWork
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ContoursInViewTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.filesDir, "contours")
    private val dem = File(folder, "dem.asc")

    // A cone 1000 m high at 110° E, 34° N, 100 cells of 0.001° each way, down 10 m a cell; its eastern edge without data.
    private val info = Json.parseToJsonElement("""{"extent": [109.95, 33.95, 110.05, 34.05]}""").jsonObject

    @Before
    fun setUp() {
        NativeData.setup(context)
        folder.deleteRecursively()
        folder.mkdirs()
        val rows = (0 until 100).joinToString("\n") { r -> (0 until 100).joinToString(" ") { c -> if (c > 95) "-9999" else "%.2f".format(java.util.Locale.ROOT, 1000 - 10 * hypot(c - 49.5, r - 49.5)) } }
        dem.writeText("ncols 100\nnrows 100\nxllcorner 109.95\nyllcorner 33.95\ncellsize 0.001\nNODATA_value -9999\n$rows\n")
        File(folder, "dem.prj").writeText("""GEOGCS["WGS 84",DATUM["WGS_1984",SPHEROID["WGS 84",6378137,298.257223563]],PRIMEM["Greenwich",0],UNIT["degree",0.0174532925199433]]""")
    }

    private fun draw(view: List<Double>, zoom: Double) = ContoursInView.of(dem, info, view, zoom, folder)

    @Test
    fun theContoursOfAConeAreRingsRoundItsTop() {
        val drawn = assertNotNull(draw(listOf(109.9, 33.9, 110.1, 34.1), 12.5))
        assertEquals(20.0, drawn.interval)
        assertTrue(drawn.lines.all { it.height % 20 == 0.0 && it.height <= 1000 })
        // At 900 m the ring is ten cells, 0.01°, from the top.
        val ring = drawn.lines.filter { it.height == 900.0 }
        assertTrue(ring.isNotEmpty())
        for (p in ring.flatMap { it.line }) assertEquals(0.01, hypot(p.x - 110, p.y - 34), 0.0006)
        // Where there is no data there is no edge to climb: nothing beyond it, and no line at a height nobody has.
        assertTrue(drawn.lines.flatMap { it.line }.all { it.x < 110.0461 })
        assertTrue(drawn.lines.minOf { it.height } >= 280)
        assertEquals(setOf("dem.asc", "dem.prj"), folder.list().orEmpty().filterNot { it.endsWith(".aux.xml") }.toSet())
    }

    @Test
    fun onlyWhatTheMapShowsIsDrawnAndCloserWhenNearer() {
        val view = listOf(110.0, 34.0, 110.01, 34.01)
        val drawn = assertNotNull(draw(view, 15.0))
        // 140 m from the top down to the corner, 1000 - 10 * 14: fourteen lines at the 10 m usual for this zoom, half of what the zoom above has.
        assertEquals(10.0, drawn.interval)
        assertTrue(drawn.lines.flatMap { it.line }.all { it.x in 109.9999..110.0101 && it.y in 33.9999..34.0101 })
        assertNull(draw(listOf(120.0, 34.0, 120.1, 34.1), 12.0))
        // All of it in the part without data.
        assertNull(draw(listOf(110.047, 34.0, 110.049, 34.002), 16.0))
    }

    @Test
    fun aMapThatMovesOnStopsIt() {
        val work = LongWork().also { it.stop() }
        LongWork.current.set(work)
        try {
            assertFailsWith<LongWork.Stopped> { draw(listOf(109.9, 33.9, 110.1, 34.1), 12.5) }
        } finally {
            LongWork.current.remove()
        }
        assertTrue(folder.listFiles().orEmpty().none { it.isDirectory })
    }
}
