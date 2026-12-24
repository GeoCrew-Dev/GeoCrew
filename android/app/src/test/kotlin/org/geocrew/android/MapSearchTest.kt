package org.geocrew.android

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.places.Pinyin
import org.geocrew.core.project.places.PlaceFiles
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class MapSearchTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val said = mapOf('华' to "huá", '山' to "shān", '小' to "xiǎo", '灰' to "huī", '岩' to "yán")

    private fun collection(vararg features: Pair<Int, String>): JsonObject = Json.parseToJsonElement(
        """{"fields": [{"name": "点名", "type": "string"}, {"name": "描述", "type": "string"}, {"name": "深度", "type": "real"}], "features": [${features.joinToString { (fid, p) -> """{"type": "Feature", "id": $fid, "properties": $p, "geometry": null}""" }}],
            "hidden": [{"type": "Feature", "id": 90, "properties": {"点名": "华山东"}, "geometry": null}]}""",
    ).jsonObject

    @Test
    fun aFeatureIsFoundByItsNameThenByWhatElseIsWrittenOfIt() = runBlocking {
        val collections = mapOf(
            "野外点" to collection(1 to """{"点名": "小华山"}""", 2 to """{"点名": "D002", "描述": "华山灰岩", "_label": "华山"}""", 3 to """{"点名": "华山"}""", 4 to """{"点名": null, "深度": 12.5, "_color": "华山"}"""),
        )
        fun find(text: String, most: Int = 10) = featuresCalled(text, listOf("野外点" to null, "没读进来" to null), collections, Pinyin(said::get), most)
        val (hits, count) = find("华山")
        assertEquals(listOf(3L, 90L, 1L, 2L), hits.map { it.fid })
        assertEquals(FeatureHit("野外点", 2, "D002", "描述", "华山灰岩"), hits.last())
        assertEquals(4, count)
        assertEquals(listOf(3L) to 4, find("华山", most = 1).let { (h, n) -> h.map { it.fid } to n })
        assertEquals(listOf(3L, 90L), find("hs").first.map { it.fid })
        assertEquals(listOf(2L), find(" d002 ").first.map { it.fid })
        assertEquals(0, find("12.5").second)
        assertEquals(0, find("  ").second)
    }

    @Test
    fun theFilesInTheFolderAreGoneThroughOnceAndAgainWhenTheyChange() = runBlocking {
        val root = temp.newFolder("GeoCrew")
        val keep = File(temp.root, "keep")
        val names = PlaceNames({ root }, keep, said::get)
        val registry = ActionRegistry().apply { PlaceActions(names).actions.forEach(::register) }
        suspend fun found(text: String): List<String> {
            val outcome = registry.invoke(Caller.AI, PlaceActions.FIND, Json.parseToJsonElement("""{"text": "$text", "near": [110, 34]}""").jsonObject) as Outcome.Done
            return listedPlaces(outcome.output.jsonObject, "p").map { it.name }
        }
        assertEquals(emptyList(), names.sources())
        assertEquals(emptyList(), found("华山"))
        val file = File(names.folder.apply { mkdirs() }, "陕西.csv").apply { writeText("名称,经度,纬度\n华山,110.08,34.48\n小华山,109,34") }
        File(names.folder, "表.csv").writeText("a,b\n1,2")
        File(names.folder, "说明.doc").writeText("名称")
        val looked = ArrayList<String>()
        assertEquals(listOf(PlaceSource(File(names.folder, "表.csv"), null, PlaceFiles.Wrong.NO_NAME), PlaceSource(file, 2, null)).toSet(), names.sources { f, _ -> looked += f.name }.toSet())
        assertEquals(listOf("华山", "小华山"), found("华山"))
        assertEquals(listOf("小华山"), found("xhs"))
        assertEquals(setOf("陕西.csv", "表.csv"), looked.toSet())
        looked.clear()
        assertEquals(2, names.sources { f, _ -> looked += f.name }.size)
        assertEquals(emptyList(), looked)
        // Another version of it, and one that has gone.
        file.writeText("名称,经度,纬度\n灰岩,110.08,34.48")
        names.sources { f, _ -> looked += f.name }
        assertEquals(listOf("陕西.csv"), looked)
        assertEquals(emptyList(), found("华山"))
        assertEquals(listOf("灰岩"), found("灰"))
        file.delete()
        File(names.folder, "表.csv").delete()
        names.sources()
        assertTrue(keep.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun aZipOfNamesIsUnpackedAndWhatIsOfNoUseGoesAgain() = runBlocking {
        val root = temp.newFolder("GeoCrew")
        val names = PlaceNames({ root }, File(temp.root, "keep"), said::get)
        names.folder.mkdirs()
        fun file(name: String) = File(names.folder, name)
        file("CN.txt").writeText("名称,经度,纬度\n旧的,110,34")
        ZipOutputStream(file("CN.zip").outputStream()).use { z ->
            for ((name, text) in listOf("readme.txt" to "about", "geo/CN.txt" to "名称,经度,纬度\n华山,110.08,34.48", "__MACOSX/._CN.txt" to "x")) {
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray())
            }
        }
        ZipOutputStream(file("照片.zip").outputStream()).use { it.putNextEntry(ZipEntry("a.jpg")) }
        file("坏.zip").writeText("no zip")
        file("钻孔.xlsx").writeText("x")
        val came = listOf("CN.txt", "CN.zip", "照片.zip", "坏.zip", "钻孔.xlsx").map(::file)
        assertEquals(listOf("照片.zip", "坏.zip", "钻孔.xlsx"), names.sort(came))
        assertEquals(setOf("CN.txt", "CN (2).txt"), names.folder.list().orEmpty().toSet())
        assertEquals(2, names.sources().sumOf { it.count ?: 0 })
    }

    @Test
    fun aGeoNamesCodeIsPutInWordsAndAnyOtherKindAsItIs() {
        assertEquals(R.string.place_kind_settlement to null, kindText("PPLA3"))
        assertEquals(null to null, kindText("XYZ"))
        assertEquals(null to "山峰", kindText("山峰"))
        assertEquals(null to null, kindText(""))
    }
}
