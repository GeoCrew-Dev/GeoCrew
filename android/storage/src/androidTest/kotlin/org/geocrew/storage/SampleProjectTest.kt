package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.sample.SampleData
import org.geocrew.nativelib.GeoCrewNative
import org.junit.Test
import org.junit.runner.RunWith

// The data made up for the sample project goes into one through the same actions as anyone's: its heights as a raster GDAL
// makes a file of, its layers as GeoJSON, in either language.
@RunWith(AndroidJUnit4::class)
class SampleProjectTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-sample")
    private val journals = File(context.noBackupFilesDir, "journals-sample")

    @Test
    fun theSampleIsMadeInEitherLanguage() = listOf(false, true).forEach { chinese ->
        NativeData.setup(context)
        root.deleteRecursively()
        journals.deleteRecursively()
        val workspace = Workspace(Projects(root, journals))
        val registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            RasterActions(workspace, root) { Probe.inspect(context, it.path) }.actions.forEach(::register)
            ImportActions(workspace, root) { Probe.inspect(context, it.path) }.actions.forEach(::register)
        }
        fun act(action: String, params: JsonObject = JsonObject(emptyMap())): JsonObject =
            runBlocking { registry.invoke(Caller.USER, action, params) }.let { assertIs<Outcome.Done>(it, "$action: $it").output as? JsonObject ?: JsonObject(emptyMap()) }
        val data = SampleData(chinese)
        val scratch = File(context.cacheDir, "sample").apply { deleteRecursively(); mkdirs() }
        act(Workspace.CREATE, buildJsonObject { put("name", data.project); put("language", if (chinese) "zh" else "en") })
        val heights = File(File(File(root, ProjectFormat.PROJECTS), data.project), "DEM.tif")
        File(scratch, "heights.raw").writeBytes(SampleData.heights())
        val vrt = File(scratch, "heights.vrt").apply { writeText(SampleData.heightsVrt("heights.raw")) }
        GeoCrewNative.run(arrayOf("raster", "convert", "--of", "GTiff", "--co", "COMPRESS=DEFLATE", vrt.path, heights.path))
        act(RasterActions.ADD, buildJsonObject { put("path", heights.path); put("name", "DEM") })
        act(RasterActions.DISPLAY, buildJsonObject { put("name", "DEM"); put("render", "hillshade") })
        for (layer in listOf(data.units, data.lines, data.springs, data.outcrops)) {
            val file = File(scratch, "${layer.name}.geojson").apply { writeText(layer.geoJson.toString()) }
            act(ImportActions.IMPORT, buildJsonObject { put("path", file.path) })
        }
        for ((layer, style) in data.styles()) act(Workspace.LAYER_STYLE, buildJsonObject { put("layer", layer.name); put("style", style) })
        val rows = act(Workspace.FEATURES, buildJsonObject { put("layer", data.outcrops.name) }).getValue("features").jsonArray
        assertEquals(12, rows.size)
        assertEquals(data.rocks.toSet(), rows.map { (it.jsonObject.getValue("properties").jsonObject[data.rock] as JsonPrimitive).content }.toSet())
        act(Workspace.CLOSE)
    }
}
