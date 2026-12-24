package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.geocrew.core.project.places.PlaceFiles
import org.geocrew.core.project.places.PlaceName
import org.geocrew.nativelib.VectorDataset
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaceTablesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val file = File(context.filesDir, "places.gpkg")

    @Before
    fun setUp() {
        NativeData.setup(context)
        file.delete()
    }

    @Test
    fun namesComeFromTheLayersThatHaveThemInWhateverCrs() {
        VectorDataset.create(file.path).use { ds ->
            ds.createLayer("村", "POINT", "EPSG:4490", """[{"name": "标准名称", "type": "string"}, {"name": "类别", "type": "string"}, {"name": "别名", "type": "string"}]""")
            ds.add("村", """{"type": "Feature", "properties": {"标准名称": "小河村", "类别": "自然村", "别名": "河湾"}, "geometry": {"type": "Point", "coordinates": [110.08, 34.48]}}""")
            ds.add("村", """{"type": "Feature", "properties": {"标准名称": null}, "geometry": {"type": "Point", "coordinates": [110, 34]}}""")
            ds.createLayer("乡", "POLYGON", "EPSG:4546", """[{"name": "name", "type": "string"}]""")
            // Round 111° E, 34° N in the 3-degree zone of 111°.
            ds.add("乡", """{"type": "Feature", "properties": {"name": "华山镇"}, "geometry": {"type": "Polygon", "coordinates": [[[499000, 3763000], [501000, 3763000], [501000, 3765000], [499000, 3765000], [499000, 3763000]]]}}""")
            ds.createLayer("样品", "POINT", "EPSG:4490", """[{"name": "样号", "type": "string"}]""")
            ds.add("样品", """{"type": "Feature", "properties": {"样号": "S1"}, "geometry": {"type": "Point", "coordinates": [110, 34]}}""")
        }
        val found = ArrayList<PlaceName>()
        assertEquals(2, PlaceTables.read(file, found::add))
        assertEquals(PlaceName("小河村", 110.08, 34.48, "自然村", listOf("河湾")), found.single { it.name == "小河村" })
        val town = found.single { it.name == "华山镇" }
        assertEquals(111.0, town.longitude, 1e-6)
        assertEquals(34.0, town.latitude, 0.02)
    }

    @Test
    fun aFileWithoutNamesSaysSo() {
        VectorDataset.create(file.path).use { ds -> ds.createLayer("样品", "POINT", "EPSG:4490", """[{"name": "样号", "type": "string"}]""") }
        assertEquals(PlaceFiles.Wrong.NO_NAME, assertFailsWith<PlaceFiles.Unusable> { PlaceTables.read(file) {} }.wrong)
    }
}
