package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.serialization.json.JsonObject
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.ProjectFormat.quote
import org.geocrew.nativelib.GeoCrewNative
import org.geocrew.nativelib.VectorDataset
import org.junit.Before
import org.junit.runner.RunWith

// Layers, rasters and basemaps in one list (ADR 0017, step 3), and a project from before it.
@RunWith(AndroidJUnit4::class)
class LayerListTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-list")
    private lateinit var projects: Projects
    private lateinit var project: Project

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        root.mkdirs()
        projects = Projects(root, File(context.noBackupFilesDir, "journals-list").apply { deleteRecursively() })
        project = projects.create("一棵树", emptyList())
        for (name in listOf("甲", "乙", "丙")) project.createLayer(name, org.geocrew.core.project.Templates.FIELD_POINT, "zh")
        for (name in listOf("影像", "晕渲")) raster(name)
    }

    @AfterTest
    fun tearDown() {
        project.close()
        root.deleteRecursively()
    }

    private fun raster(name: String) = project.addRaster(File(root, "$name.tif").also { GeoCrewNative.makeTestRaster(it.path) }, JsonObject(emptyMap()))

    private fun again() {
        project.close()
        project = projects.open("一棵树")
    }

    private fun sql(vararg statements: String) {
        project.close()
        VectorDataset.open(File(root, "${ProjectFormat.PROJECTS}/一棵树/一棵树.gpkg").takeIf { it.exists() }?.path ?: project.file.path, true).use { ds -> statements.forEach(ds::sql) }
        project = projects.open("一棵树")
    }

    private fun name(e: Project.Entry) = when (e) {
        is Project.Entry.OfLayer -> e.layer.name
        is Project.Entry.OfRaster -> e.raster.name
        is Project.Entry.OfBasemap -> e.basemap.id
    }

    private fun list() = project.list.map { (group, inside) -> if (group == null) name(inside.single()) else inside.joinToString("+", "${group.name}[", "]", transform = ::name) }

    private fun key(name: String) = project.layers.firstOrNull { it.name == name }?.id ?: project.rasters.firstOrNull { it.name == name }?.id ?: Basemaps.key(name)

    /** A project of the version before: each kind numbered from 0 on its own, and nothing said of one list. */
    @Test
    fun aProjectOfBeforeKeepsItsOrder() {
        val group = project.createGroup("组", inside = listOf("乙")).id
        val display = ProjectFormat.DISPLAY_TABLE
        fun sort(name: String, at: Int) = "INSERT INTO $display (layer_id, sort, visible, opacity) VALUES (${quote(key(name))}, $at, 1, 0.5)"
        sql(
            "DELETE FROM $display", "DELETE FROM ${ProjectFormat.PROJECT_TABLE} WHERE key = '${ProjectFormat.TREE_KEY}'",
            sort("丙", 0), sort("甲", 2), "INSERT INTO $display (layer_id, sort) VALUES (${quote(Project.groupKey(group))}, 1)",
            "INSERT INTO $display (layer_id, sort, parent) VALUES (${quote(key("乙"))}, 0, ${quote(Project.groupKey(group))})",
            sort("影像", 0), sort("晕渲", 1), sort("img", 0), sort("cia", 1),
        )
        val before = listOf("丙", "组[乙]", "甲", "影像", "晕渲", "img", "cia")
        assertEquals(before, list())
        assertEquals(listOf("丙", "乙", "甲") to listOf("影像", "晕渲"), project.layers.map { it.name } to project.rasters.map { it.name })

        // Opened, looked at and shown otherwise, it is as it was: only a move writes places.
        project.setDisplay(raster = "影像", visible = false)
        raster("新的")
        again()
        assertEquals(listOf("丙", "组[乙]", "甲", "新的", "影像", "晕渲", "img", "cia"), list(), "a new raster is on top of the rasters, as before")
        project.move(layer = "甲", index = 0)
        assertEquals(listOf("甲", "丙", "组[乙]", "新的", "影像", "晕渲", "img", "cia"), list(), "the first move changes nothing else")
        again()
        assertEquals(listOf("甲", "丙", "组[乙]", "新的", "影像", "晕渲", "img", "cia"), list())
        assertEquals(listOf(false, 0.5), project.rasters.single { it.name == "影像" }.display.let { listOf(it.visible, it.opacity) })
        assertEquals(listOf(0.5, 0.5), project.basemaps.list.map { it.opacity })
    }

    @Test
    fun layersRastersAndBasemapsGoOverAndUnderOneAnother() {
        assertEquals(listOf("甲", "乙", "丙", "晕渲", "影像", "cia", "img"), list())
        project.move(raster = "影像", index = 0)
        project.move(layer = "丙", index = 9)
        project.move(basemap = "cia", index = 1)
        assertEquals(listOf("影像", "cia", "甲", "乙", "晕渲", "img", "丙"), list())
        assertEquals(listOf("影像", "晕渲"), project.rasters.map { it.name })
        assertEquals(listOf("cia", "img"), project.basemaps.list.map { it.id })
        assertEquals(listOf("甲", "乙", "丙"), project.layers.map { it.name })

        // New ones: a layer on top of all, a raster over the other rasters under the layers... wherever the topmost raster is.
        project.createLayer("丁", org.geocrew.core.project.Templates.FIELD_POINT, "zh")
        raster("新的")
        val geology = project.basemaps.add("own:7", "地质图")
        assertEquals(listOf("丁", "新的", "影像", "cia", "甲", "乙", "晕渲", geology.id, "img", "丙"), list())

        // Moved among their own kind: the one meant goes, not those it passes.
        project.moveRaster("晕渲", 0)
        assertEquals(listOf("丁", "晕渲", "新的", "影像", "cia", "甲", "乙", geology.id, "img", "丙"), list())
        project.moveRaster("晕渲", 2)
        project.basemaps.move("img", 0)
        assertEquals(listOf("丁", "新的", "影像", "晕渲", "img", "cia", "甲", "乙", geology.id, "丙"), list())
        project.basemaps.remove("cia")
        project.removeRaster("影像")
        project.deleteLayer("甲")
        again()
        assertEquals(listOf("丁", "新的", "晕渲", "img", "乙", geology.id, "丙"), list())
        // The team's order of the layers: no raster and no basemap comes to cover a layer that was over it.
        project.setOrder(listOf("丙", "丁", "乙"))
        assertEquals(listOf("丙", "丁", "新的", "晕渲", "img", "乙", geology.id), list())
        // Other basemaps in place of these.
        project.basemaps.replace(listOf("tianditu:cva" to "", "tianditu:vec" to ""))
        assertEquals(2, project.basemaps.list.size)
        assertEquals(listOf("丙", "丁", "新的", "晕渲", "乙"), list().filter { n -> project.basemaps.list.none { it.id == n } })
        assertEquals(listOf("tianditu:cva", "tianditu:vec"), project.basemaps.list.map { it.source })
    }

    /** A layer a teammate made comes with no place: it is the last of the layers, not under the imagery. */
    @Test
    fun aTeammatesNewLayerIsNotUnderTheBasemap() {
        project.move(layer = "丙", index = 0)
        fun theirs(name: String) = project.createSharedLayer(java.util.UUID.randomUUID().toString(), name, "POINT", "EPSG:4490", emptyList())
        theirs("队友的")
        assertEquals(listOf("丙", "甲", "乙", "队友的", "晕渲", "影像", "cia", "img"), list())
        theirs("又一个")
        project.setOrder(listOf("队友的", "丙", "甲", "乙", "又一个"))
        again()
        assertEquals(listOf("队友的", "丙", "甲", "乙", "又一个", "晕渲", "影像", "cia", "img"), list())
    }

    @Test
    fun aRasterGoesInAGroupAndHidesWithIt() {
        val group = project.createGroup("水文", inside = listOf("乙")).id
        project.move(raster = "影像", into = group, index = 0)
        project.move(raster = "晕渲", into = group, index = 5)
        assertEquals(listOf("甲", "水文[影像+乙+晕渲]", "丙", "cia", "img"), list())
        assertEquals(listOf("影像", "晕渲"), project.rasters.map { it.name })
        project.setGroupDisplay(group, visible = false)
        assertEquals(listOf(false, false), project.rasters.map(project::shows))
        assertEquals(listOf(true, true), project.rasters.map { it.display.visible })
        project.setOrder(listOf("乙", "丙", "甲"))
        assertEquals(listOf("水文[影像+乙+晕渲]", "丙", "甲", "cia", "img"), list())
        project.removeGroup(group)
        assertEquals(listOf("影像", "乙", "晕渲", "丙", "甲", "cia", "img"), list())

        val parts = project.createGroup("断层", vector = true, inside = listOf("甲")).id
        assertFailsWith<IllegalArgumentException> { project.move(raster = "影像", into = parts, index = 0) }
        assertFailsWith<IllegalArgumentException> { project.move(basemap = "img", into = parts, index = 0) }
        assertFailsWith<IllegalArgumentException> { project.move(raster = "没有", index = 0) }
        assertFailsWith<IllegalArgumentException> { project.move(raster = "影像", layer = "乙", index = 0) }
    }
}
