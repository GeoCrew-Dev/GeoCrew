package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.edit.EditBuffer
import org.geocrew.core.edit.FieldType
import org.geocrew.core.edit.FileJournal
import org.geocrew.core.edit.JournalEntry
import org.geocrew.core.edit.Recovery
import org.geocrew.nativelib.VectorDataset
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

private fun json(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

private fun point(x: Double, y: Double) = json("""{"type": "Point", "coordinates": [$x, $y]}""")

// The edit buffer on a real GeoPackage, the way a project layer is edited (ADR 0004, 0005).
@RunWith(AndroidJUnit4::class)
class VectorLayerStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val gpkg = File(context.filesDir, "store-test.gpkg")
    private val journalFile = File(context.filesDir, "store-test.jsonl")
    private val layer = "地质点"
    private lateinit var ds: VectorDataset

    @Before
    fun setUp() {
        NativeData.setup(context)
        for (suffix in listOf("", "-wal", "-shm")) File(gpkg.path + suffix).delete()
        journalFile.delete()
        ds = VectorDataset.create(gpkg.path)
        ds.createLayer(layer, "POINT", "EPSG:4547", """[{"name": "岩性", "type": "string"}, {"name": "倾角", "type": "real"}]""")
    }

    @After
    fun tearDown() = ds.close()

    private fun stored(d: VectorDataset = ds) = Json.parseToJsonElement(d.features(layer)).jsonArray.map { it.jsonObject }

    private fun reopen(): VectorDataset {
        ds.close()
        return VectorDataset.open(gpkg.path, update = true, wal = true).also { ds = it }
    }

    @Test
    fun aBigLayerIsReadInPagesAsItIsWhole() {
        val table = "大\"图层"
        ds.createLayer(
            table, "GEOMETRY", "EPSG:4490",
            """[{"name": "名称", "type": "string"}, {"name": "倾角", "type": "real"}, {"name": "数", "type": "integer"}, {"name": "长数", "type": "integer64"},
                {"name": "日期", "type": "date"}, {"name": "时间", "type": "datetime"}, {"name": "在否", "type": "boolean"}, {"name": "fid_1", "type": "string"}]""",
        )
        fun ring(n: Int, r: Double) = (0..n).joinToString { i -> Math.toRadians(360.0 * (i % n) / n).let { "[${114 + r * Math.cos(it)}, ${30 + r * Math.sin(it)}]" } }
        fun add(geometry: String, properties: String) = ds.add(table, """{"geometry": $geometry, "properties": $properties}""")
        // Three that make it big, between small ones, ones with no geometry, and every type of value or none.
        ds.begin()
        for (i in 1..60) {
            val geometry = when {
                i % 20 == 0 -> """{"type": "Polygon", "coordinates": [[${ring(40_000, 0.5)}], [${ring(5, 0.1)}]]}"""
                i % 7 == 0 -> "null"
                i % 3 == 0 -> """{"type": "MultiLineString", "coordinates": [[[114, 30], [114.1, 30.123456789012]], [[1, 2], [3, 4], [5, 1e-7]]]}"""
                else -> """{"type": "Point", "coordinates": [${114 + i / 100.0}, 30]}"""
            }
            add(
                geometry,
                if (i % 5 == 0) "{}" else """{"名称": "第 $i 个 \"引号\" \\ 换行\n", "倾角": ${i / 7.0}, "数": ${-i}, "长数": ${9_007_199_254_740_993L + i}, "日期": "2026-12-${10 + i % 20}",
                    "时间": "2026-12-23T04:0${i % 10}:01Z", "在否": ${i % 2 == 0}, "fid_1": "$i"}""",
            )
        }
        ds.commit()
        for (fid in listOf(1L, 17L, 18L, 59L)) ds.delete(table, fid)

        val whole = Json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(org.geocrew.core.edit.Feature.serializer()), ds.features(table))
        val store = VectorLayerStore(ds, table, "an-id")
        assertEquals(56, whole.size)
        val paged = store.features()
        assertEquals(whole.map { it.fid }, paged.map { it.fid })
        for ((a, b) in whole.zip(paged)) {
            assertEquals(a.properties, b.properties)
            assertEquals(a.geometry.toString().hashCode(), b.geometry.toString().hashCode(), "the geometry of ${a.fid}")
        }
        kotlin.test.assertTrue(store.pages > 1, "${store.pages} pages")
        // Those that meet a condition, alone: the same as they are in the whole layer, however few.
        for ((where, few) in listOf("\"数\" < -40" to 15, "\"名称\" IS NULL" to 11, "fid = 23" to 1, "\"数\" > 0" to 0)) {
            val met = VectorLayerStore(ds, table, "an-id").meeting(where, packed = false)!!
            val all = whole.filter { f ->
                when (where) {
                    "fid = 23" -> f.fid == 23L
                    "\"名称\" IS NULL" -> f.properties["名称"] == kotlinx.serialization.json.JsonNull
                    else -> (f.properties["数"] as JsonPrimitive).content.toDoubleOrNull()?.let { if (few == 0) it > 0 else it < -40 } == true
                }
            }
            assertEquals(all.map { it.copy(geometry = null) }, met.map { it.copy(geometry = null) }, where)
            assertEquals(all.map { it.geometry.toString().hashCode() }, met.map { it.geometry.toString().hashCode() }, where)
            if (few == 0) assertEquals(0, met.size)
        }
        val packed = org.geocrew.core.edit.packedFeatures(ds.features(table))
        assertEquals(packed.map { Triple(it.fid, it.properties, it.geometry.toString().hashCode()) }, store.packed().map { Triple(it.fid, it.properties, it.geometry.toString().hashCode()) })

        // Many small ones, one page after the other; and few, all at once.
        ds.begin()
        for (i in 1..10_000) ds.add(layer, """{"geometry": {"type": "Point", "coordinates": [$i, 0]}, "properties": {"岩性": "$i"}}""")
        ds.commit()
        val many = VectorLayerStore(ds, layer, "another-id")
        assertEquals((1L..10_000L).toList(), many.features().map { it.fid })
        assertEquals(3, many.pages, "two full ones, and one to find the end")
        val some = VectorLayerStore(ds, layer, "another-id")
        assertEquals((3L..9_993L step 10).toList(), some.meeting("\"岩性\" LIKE '%3'", packed = true)!!.map { it.fid })
        assertEquals(1, some.pages, "a thousand read, and not the other nine")
        for (fid in 5_000L..10_000L) ds.delete(layer, fid)
        val few = VectorLayerStore(ds, layer, "another-id")
        assertEquals(4_999, few.packed().size)
        assertEquals(0, few.pages)
    }

    @Test
    fun editsReachTheFileOnlyWhenSaved() {
        val store = VectorLayerStore(ds, layer)
        assertEquals(listOf(FieldType.STRING, FieldType.REAL), store.fields.map { it.type })
        val buffer = EditBuffer(store, FileJournal(journalFile))
        buffer.add(point(500123.4567891234, 3320113.0123456789), json("""{"岩性": "花岗岩", "倾角": 35.5}"""))
        buffer.add(point(500200.0, 3320200.0), json("""{"岩性": "片麻岩"}"""))
        assertEquals(0, stored().size, "nothing is written before saving")
        assertEquals(listOf(1L, 2L), buffer.save().values.toList())
        assertEquals(2, store.lastFid(), "the table's highest fid")

        buffer.changeValues(1, json("""{"倾角": 40.25}"""))
        buffer.delete(2)
        buffer.save()
        val rows = stored(reopen())
        assertEquals(1, rows.size)
        val properties = rows.single().getValue("properties").jsonObject
        assertEquals(JsonPrimitive("花岗岩"), properties["岩性"])
        assertEquals(JsonPrimitive(40.25), properties["倾角"])
        val xy = rows.single().getValue("geometry").jsonObject.getValue("coordinates").jsonArray
        assertEquals(500123.4567891234, xy[0].jsonPrimitive.double, "coordinates come back exactly")
        assertFalse(journalFile.exists(), "a save leaves no journal")
    }

    @Test
    fun unsavedEditsOutliveACrash() {
        val buffer = EditBuffer(VectorLayerStore(ds, layer), FileJournal(journalFile))
        buffer.add(point(1.0, 2.0), json("""{"岩性": "灰岩"}"""))
        buffer.add(point(3.0, 4.0), json("""{"岩性": "砂岩"}"""))
        // The app is killed: the buffer is gone, and the file is opened again.
        val again = EditBuffer(VectorLayerStore(reopen(), layer), FileJournal(journalFile))
        assertEquals(Recovery.RESTORED, again.recover())
        assertEquals(2, again.features().size)
        again.save()
        assertEquals(listOf("灰岩", "砂岩"), stored().map { (it.getValue("properties").jsonObject["岩性"] as JsonPrimitive).content })
    }

    @Test
    fun aSaveThatWentThroughIsNotRepeated() {
        val store = VectorLayerStore(ds, layer)
        val journal = FileJournal(journalFile)
        val buffer = EditBuffer(store, journal)
        buffer.add(point(1.0, 2.0), json("""{"岩性": "灰岩"}"""))
        val unsaved = journal.entries()
        val mark = JournalEntry.Saving(store.lastFid())
        buffer.save()
        // The app is killed after the commit, before the journal is cleared.
        journal.rewrite(unsaved + mark)
        val again = EditBuffer(VectorLayerStore(reopen(), layer), FileJournal(journalFile))
        assertEquals(Recovery.SAVED, again.recover())
        assertEquals(1, stored().size, "the feature is not added twice")
    }

    @Test
    fun aReadOnlyLayerTakesNoEdits() {
        ds.close()
        ds = VectorDataset.open(gpkg.path)
        val store = VectorLayerStore(ds, layer)
        assertFalse(store.capabilities.add || store.capabilities.update || store.capabilities.delete)
        assertFailsWith<IllegalArgumentException> { EditBuffer(store, FileJournal(journalFile)).add(point(0.0, 0.0)) }
    }

    // Left to itself, GDAL indexes a new file's first layer after the commit: slowly, and not at all when the app is stopped before that.
    @Test
    fun manyFeaturesAreIndexedByTheCommitThatAddsThem() {
        ds.begin()
        repeat(500) { ds.add(layer, """{"geometry": {"type": "Point", "coordinates": [${500000 + it}, 3320000]}, "properties": {}}""") }
        ds.commit()
        // As the file stands, seen from outside.
        val counted = VectorDataset.open(gpkg.path).use { it.sql("SELECT COUNT(*) AS n FROM \"rtree_${layer}_geom\"") }
        assertEquals("500", Json.parseToJsonElement(counted).jsonArray.single().jsonObject.getValue("properties").jsonObject.getValue("n").jsonPrimitive.content)
    }
}
