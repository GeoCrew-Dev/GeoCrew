package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.geocrew.nativelib.VectorDataset
import org.junit.runner.RunWith

/** The maps under a project's layers, several over each other, kept in the project. */
@RunWith(AndroidJUnit4::class)
class BasemapsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-basemaps")
    private lateinit var projects: Projects
    private lateinit var project: Project

    @BeforeTest
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        root.mkdirs()
        projects = Projects(root, File(context.noBackupFilesDir, "journals-basemaps"))
        project = projects.create("底图", emptyList())
    }

    @AfterTest
    fun tearDown() {
        project.close()
        root.deleteRecursively()
    }

    private fun again(): Basemaps {
        project.close()
        project = projects.open("底图")
        return project.basemaps
    }

    private fun tables(): String = VectorDataset.open(project.file.path, false).use { ds -> rows(ds, "SELECT name FROM sqlite_master WHERE name LIKE 'geocrew%'").joinToString { it["name"].orEmpty() } }

    @Test
    fun aProjectThatNeverSaidHasTheUsualTwoAndIsNotWrittenTo() {
        assertEquals(Basemaps.USUAL, project.basemaps.list)
        assertFalse(project.basemaps.chosen)
        assertFalse("geocrew_basemaps" in tables())
        // What it set of them before projects said which they have goes with them.
        project.setDisplay(basemap = "img", opacity = 0.4)
        project.setDisplay(basemap = "cia", visible = false)
        assertFalse(project.basemaps.chosen)
        project.basemaps.add("own:7", "地质图")
        // Over the imagery, and under its place names.
        assertEquals(listOf(Triple("tianditu:cia", false, 1.0), Triple("own:7", true, 1.0), Triple("tianditu:img", true, 0.4)), again().list.map { Triple(it.source, it.visible, it.opacity) })
        assertTrue(project.basemaps.chosen)
    }

    @Test
    fun theyAreAddedMovedAndTakenOffAndStaySo() {
        val maps = project.basemaps
        val geology = maps.add("own:a b".replace(" ", "-"), "  地质'图\" ", at = 1)
        assertEquals("地质'图\"", geology.name)
        val vector = maps.add("tianditu:cva", "", at = 99)
        project.setDisplay(basemap = geology.id, opacity = 0.5)
        maps.move(geology.id, 3)
        assertEquals(listOf("tianditu:cia", "tianditu:img", "tianditu:cva", "own:a-b"), again().list.map { it.source })
        assertEquals(0.5, project.basemaps.list.last().opacity)
        project.basemaps.remove("img")
        project.basemaps.remove(vector.id)
        assertEquals(listOf("tianditu:cia", "own:a-b"), again().list.map { it.source })
        // None at all is a choice too, not the usual ones come back.
        for (b in project.basemaps.list) project.basemaps.remove(b.id)
        assertEquals(emptyList(), again().list)
        for (wrong in listOf<(Basemaps) -> Unit>(
            { it.remove("img") }, { it.move("img", 0) }, { it.add("https://a/{z}?key=1", "x") }, { it.add("tianditu:sat", "x") }, { it.add("own:", "x") },
        )) assertFailsWith<IllegalArgumentException> { wrong(project.basemaps) }
        assertEquals(emptyList(), project.basemaps.list)
    }

    @Test
    fun aNewOneGoesUnderTheNamesOnTopUnlessItIsNamesItself() {
        val maps = project.basemaps
        maps.add("own:1", "")
        maps.add("own:2", "")
        maps.add("tianditu:cta", "")
        assertEquals(listOf("tianditu:cta", "tianditu:cia", "own:2", "own:1", "tianditu:img"), again().list.map { it.source })
        project.basemaps.replace(listOf("tianditu:cia" to ""))
        project.basemaps.add("own:3", "")
        assertEquals(listOf("tianditu:cia", "own:3"), again().list.map { it.source })
        project.basemaps.add("own:4", "", at = 0)
        assertEquals("own:4", again().list.first().source)
    }

    @Test
    fun aSetMayComeWithHowEachShows() {
        project.basemaps.replace(listOf("tianditu:cva" to "", "tianditu:vec" to ""), mapOf("tianditu:cva" to (false to 1.0), "tianditu:vec" to (true to 0.4)))
        assertEquals(listOf(Triple("tianditu:cva", false, 1.0), Triple("tianditu:vec", true, 0.4)), again().list.map { Triple(it.source, it.visible, it.opacity) })
    }

    @Test
    fun anotherSetTakesTheirPlaceAndThoseThatStayKeepTheirLook() {
        project.setDisplay(basemap = "img", visible = false, opacity = 0.3)
        project.basemaps.replace(listOf("own:7" to "地质图", "tianditu:img" to "影像"))
        val now = again().list
        assertEquals(listOf("own:7" to 1.0, "tianditu:img" to 0.3), now.map { it.source to it.opacity })
        assertTrue(now.all { it.visible }, "one just picked shows")
        assertEquals("img", now[1].id)
        project.basemaps.replace(listOf("tianditu:cta" to "", "tianditu:ter" to ""))
        assertEquals(listOf("tianditu:cta", "tianditu:ter"), again().list.map { it.source })
        // Nothing half done: one of them wrong, all stay.
        assertFailsWith<IllegalArgumentException> { project.basemaps.replace(listOf("tianditu:img" to "", "tianditu:img" to "")) }
        assertFailsWith<IllegalArgumentException> { project.basemaps.replace((1..11).map { "own:$it" to "" }) }
        assertEquals(listOf("tianditu:cta", "tianditu:ter"), again().list.map { it.source })
        // The layers' own display is not touched by any of it.
        val left = VectorDataset.open(project.file.path, false).use { ds -> rows(ds, "SELECT layer_id FROM geocrew_layer_display WHERE layer_id LIKE 'basemap:%'").size }
        assertEquals(2, left, "nothing of those gone stays behind")
    }
}
