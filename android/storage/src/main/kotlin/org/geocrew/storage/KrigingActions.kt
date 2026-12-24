package org.geocrew.storage

import java.io.BufferedOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.ceil
import kotlin.math.max
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Aside
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.project.Kriging
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Variogram

/**
 * Kriging as actions (ADR 0010): [LOOK] tells how a field of a point layer
 * varies with distance, the variogram that fits it and how well each sample
 * is told by the others; [MAKE] fills a raster with what lies between the
 * samples, and another with how far off that may be, and adds them to the
 * project. The work is done with the registry's lock let go ([aside]), and
 * can be stopped. [probe] reads a raster's file, as [RasterActions] has it.
 */
class KrigingActions(private val workspace: Workspace, private val aside: Aside = Aside.DIRECT, private val probe: suspend (File) -> JsonObject) {
    val actions: List<Action> = listOf(
        action(
            LOOK, "Look at kriging",
            "How the numbers in field of the points of layer vary with distance: the samples' own variogram in steps (distance in metres, half the mean square difference, pairs), the variogram fitted to it " +
                "(model spherical, exponential or gaussian, or the best of them; nugget, rise, range), and check: each sample worked out from the others, how far off on the mean and by the root mean square, " +
                "the same over its own standard error (near 1 is right), and how far the two go together. Given nugget, rise and range (with model) are used in place of a fit",
            Risk.VIEW, """{"type": "object", "additionalProperties": false, "required": ["layer", "field"], "properties": {$SHARED}}""", """{"layer": "采样点", "field": "品位"}""", ::look,
        ),
        action(
            MAKE, "Krige a raster",
            "Fills a raster with the value of field between the points of layer by ordinary kriging, and with errors a second one of its standard errors, both added to the open project; cell is the size of a pixel in metres " +
                "(a 200th of the samples' reach when left out), beyond how many metres past the outermost samples it goes on (a 20th of their reach). The variogram is as in $LOOK. Its files are GeoTIFFs in the project's folder",
            Risk.EDIT, """{"type": "object", "additionalProperties": false, "required": ["layer", "field"], "properties": {$SHARED, "cell": {"type": "number"}, "beyond": {"type": "number"}, "errors": {"type": "boolean"}, "name": {"type": "string", "maxLength": 100}}}""",
            """{"layer": "采样点", "field": "品位", "cell": 10, "errors": true}""", ::make,
        ),
    )

    // The samples as they are used, in metres of [srs]; how many had no number, or no place.
    private class Taken(val samples: Kriging.Samples, val srs: String, val blank: Int, val stays: Int)

    private fun taken(p: JsonObject): Any {
        val project = workspace.current ?: return ActionResult.Failed("no_project", "no project is open")
        val layer = p.text("layer")!!
        if (project.layers.none { it.name == layer }) return ActionResult.Failed(AnalysisActions.NO_LAYER, "the project has no layer $layer")
        val field = p.text("field")!!
        if (project.target(layer).store.fields.none { it.name == field }) return ActionResult.Failed(AnalysisActions.NO_FIELD, "$layer has no field $field")
        val frame = try {
            frameOf(project, layer)
        } catch (e: NoCrs) {
            return ActionResult.Failed(AnalysisActions.NO_CRS, e.message.orEmpty())
        } catch (e: TooWide) {
            return ActionResult.Failed(AnalysisActions.TOO_WIDE, e.message.orEmpty())
        } catch (e: NothingToMeasure) {
            return ActionResult.Failed(AnalysisActions.NO_VALUES, e.message.orEmpty())
        }
        // Teammates' own that may not be kept do not go into a raster that is (ADR 0018), nor what the layer's filter hides.
        val not = if (!workspace.isOnline(project.name)) emptySet() else project.notKept(layer) ?: return ActionResult.Failed(AnalysisActions.NOT_KEPT, "nothing of $layer may be kept")
        val shown = LayerFilters.shown(project, layer, null).features.map { it.fid }.toSet()
        val points = frame.features.filter { it.fid in shown && it.fid !in not && Shapes.kind(it.geometry) == Shapes.POINT }
        val numbered = points.filter { numberOf(it.properties[field]) != null }
        // The layer's own metres when it has some, so that the raster lies square to its grid.
        val described = runCatching { Crs.describe(frame.srs) }.getOrNull()
        val own = (described?.get("projected") as? JsonPrimitive)?.booleanOrNull == true && METRE.matches((described["unit"] as? JsonPrimitive)?.contentOrNull.orEmpty())
        val srs = if (own) frame.srs else frame.metric
        val moved = Crs.transform(numbered.map { it.geometry }, frame.srs, srs)
        val samples = Kriging.Samples.of(numbered.indices.mapNotNull { i -> Shapes.points(moved[i]).firstOrNull()?.let { at -> Triple(at.x, at.y, numberOf(numbered[i].properties[field])!!) } })
        if (samples.size < FEWEST) return ActionResult.Failed(TOO_FEW, "$layer has ${samples.size} places with a number in $field: $FEWEST are the fewest")
        return Taken(samples, srs, points.size - numbered.size, frame.features.count { it.fid in not })
    }

    private fun variogram(p: JsonObject, steps: List<Variogram.Step>): Any {
        val model = p.text("model")?.let { key -> Variogram.Model.entries.first { it.key == key } }
        val given = listOf("nugget", "rise", "range").map { (p[it] as? JsonPrimitive)?.doubleOrNull }
        if (given.any { it != null }) {
            val (nugget, rise, range) = given
            if (model == null || nugget == null || rise == null || range == null || !(nugget >= 0 && rise >= 0 && range > 0) || !(nugget + rise + range).isFinite()) return ActionResult.Failed(AnalysisActions.OUT_OF_RANGE, "model, nugget, rise and range go together, none below 0, the range above it")
            return Variogram(model, nugget, rise, range)
        }
        return Variogram.told(steps, model) ?: ActionResult.Failed(TOO_FEW, "the samples are too few, or too near each other, to tell how they vary")
    }

    @Suppress("RedundantSuspendModifier")
    private suspend fun look(@Suppress("UNUSED_PARAMETER") caller: Caller, p: JsonObject): ActionResult {
        val t = taken(p).let { it as? Taken ?: return it as ActionResult }
        return aside.aside {
            val steps = Variogram.measured(t.samples)
            val v = variogram(p, steps).let { it as? Variogram ?: return@aside it as ActionResult }
            val check = Kriging(t.samples, v, near(p)).check()
            ActionResult.Done(
                buildJsonObject {
                    put("samples", t.samples.size)
                    put("joined", t.samples.joined)
                    put("blank", t.blank)
                    put("stays", t.stays)
                    put("least", t.samples.value.min())
                    put("most", t.samples.value.max())
                    putJsonArray("steps") { for (s in steps) addJsonObject { put("distance", s.distance); put("half", s.half); put("pairs", s.pairs) } }
                    putJsonObject("variogram") { put("model", v.model.key); put("nugget", v.nugget); put("rise", v.rise); put("range", v.range) }
                    check?.let { c -> putJsonObject("check") { put("mean", c.mean); put("root", c.root); put("scaled", c.scaled); put("together", c.together); put("count", c.count) } }
                    put("cell", cellFor(t.samples))
                },
            )
        }
    }

    private suspend fun make(@Suppress("UNUSED_PARAMETER") caller: Caller, p: JsonObject): ActionResult {
        val t = taken(p).let { it as? Taken ?: return it as ActionResult }
        val project = workspace.current!!
        val s = t.samples
        val reach = max(s.x.max() - s.x.min(), s.y.max() - s.y.min())
        val cell = (p["cell"] as? JsonPrimitive)?.doubleOrNull ?: cellFor(s)
        val beyond = (p["beyond"] as? JsonPrimitive)?.doubleOrNull ?: (reach / 20)
        if (!(cell > 0) || !(beyond >= 0) || !cell.isFinite() || !beyond.isFinite()) return ActionResult.Failed(AnalysisActions.OUT_OF_RANGE, "cell is more than 0, beyond no less")
        // On round numbers of its size, so that two rasters of one place lie square on each other.
        val (west, north) = Math.floor((s.x.min() - beyond) / cell) * cell to ceil((s.y.max() + beyond) / cell) * cell
        val (wide, high) = ceil((s.x.max() + beyond - west) / cell).coerceAtLeast(1.0) to ceil((north - (s.y.min() - beyond)) / cell).coerceAtLeast(1.0)
        if (wide * high > MOST_PIXELS) return ActionResult.Failed(TOO_FINE, "${wide.toLong()} by ${high.toLong()} pixels: ${MOST_PIXELS.toLong()} are the most, take a bigger cell")
        val (columns, rows) = wide.toInt() to high.toInt()
        val errors = (p["errors"] as? JsonPrimitive)?.booleanOrNull == true
        val zh = p.text("language") != "en"
        val name = p.text("name")?.trim()?.ifEmpty { null } ?: "${p.text("layer")} ${p.text("field")} ${if (zh) "克里金" else "kriging"}"
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val base = name.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").take(60)
        val files = listOfNotNull(name to File(project.folder, "$base-$stamp.tif"), if (errors) "$name ${if (zh) "误差" else "error"}" to File(project.folder, "$base-$stamp-error.tif") else null)
        val v = aside.aside {
            val v = variogram(p, if ("range" in p) emptyList() else Variogram.measured(s)).let { it as? Variogram ?: return@aside it as ActionResult }
            val folder = Files.createTempDirectory("geocrew-krige").toFile()
            try {
                val raw = files.indices.map { File(folder, "$it.raw") }
                val outs = raw.map { BufferedOutputStream(it.outputStream()) }
                try {
                    val row = ByteBuffer.allocate(4 * columns).order(ByteOrder.LITTLE_ENDIAN)
                    Kriging(s, v, near(p)).grid(west, north, cell, columns, rows) { _, values, off ->
                        outs.forEachIndexed { i, out ->
                            row.clear()
                            for (x in if (i == 0) values else off) row.putFloat(x.toFloat())
                            out.write(row.array())
                        }
                    }
                } finally {
                    outs.forEach { it.close() }
                }
                raw.forEachIndexed { i, r ->
                    val vrt = File(folder, "$i.vrt").apply { writeText(rawVrt(r, columns, rows, t.srs, west, north, cell)) }
                    // Under another name first: a file cut short never looks finished.
                    val part = File(files[i].second.path + ".part.tif")
                    gdal(arrayOf("raster", "convert", "--of", "GTiff", "--co", "COMPRESS=DEFLATE", "--co", "PREDICTOR=3", "--co", "TILED=YES", vrt.path, part.path))
                    if (!part.renameTo(files[i].second)) return@aside ActionResult.Failed(NOT_WRITTEN, "${files[i].second.name} could not be written")
                }
                v
            } catch (e: Throwable) {
                files.forEach { (_, f) -> f.delete() }
                throw e
            } finally {
                files.forEach { (_, f) -> File(f.path + ".part.tif").delete() }
                folder.deleteRecursively()
            }
        }.let { it as? Variogram ?: return it as ActionResult }
        // Another project may be open by now: the files are no use to it.
        if (workspace.current !== project) {
            files.forEach { (_, f) -> f.delete() }
            return ActionResult.Failed("no_project", "the project was closed meanwhile")
        }
        val made = files.map { (called, file) ->
            val taken = project.rasters.map { it.name.lowercase() }.toSet()
            val free = generateSequence(1) { it + 1 }.map { if (it == 1) called.take(100) else "${called.take(95)} $it" }.first { it.lowercase() !in taken }
            project.addRaster(file, JsonObject(probe(file) + (RasterActions.FILE_VERSION to JsonPrimitive(fileVersion(file)))), free).name
        }
        return ActionResult.Done(
            JsonObject(
                workspace.about() + buildJsonObject {
                    putJsonArray("made") { made.forEach { add(JsonPrimitive(it)) } }
                    put("columns", columns)
                    put("rows", rows)
                    putJsonObject("variogram") { put("model", v.model.key); put("nugget", v.nugget); put("rise", v.rise); put("range", v.range) }
                    put("stays", t.stays)
                },
            ),
        )
    }

    private fun near(p: JsonObject) = ((p["near"] as? JsonPrimitive)?.intOrNull ?: Kriging.NEAR).coerceIn(3, 64)

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun action(id: String, name: String, about: String, risk: Risk, params: String, example: String, body: suspend (Caller, JsonObject) -> ActionResult): Action = object : Action {
        override val spec = ActionSpec(id, name, about, Json.parseToJsonElement(params).jsonObject, risk, Stability.PREVIEW, examples = listOf(Json.parseToJsonElement(example).jsonObject))
        override suspend fun run(caller: Caller, params: JsonObject): ActionResult = body(caller, params)
    }

    companion object {
        const val LOOK = "raster.krige.look"
        const val MAKE = "raster.krige"
        const val TOO_FEW = "too_few_samples"
        const val TOO_FINE = "too_fine"
        const val NOT_WRITTEN = "not_written"

        /** Fewer places than this say nothing of how a value varies. */
        const val FEWEST = 8
        const val MOST_PIXELS = 1_000_000.0

        private val METRE = Regex("(?i)met(re|er)s?|m")

        private const val SHARED = """"layer": {"type": "string"}, "field": {"type": "string"}, "model": {"enum": ["spherical", "exponential", "gaussian"]},
                "nugget": {"type": "number"}, "rise": {"type": "number"}, "range": {"type": "number"}, "near": {"type": "integer"}, "language": {"enum": ["zh", "en"]}"""

        /** The size of a pixel that suits [s]: a round number of metres, some two hundred to the longer side. */
        internal fun cellFor(s: Kriging.Samples): Double {
            val plain = max(max(s.x.max() - s.x.min(), s.y.max() - s.y.min()) / 200, 0.01)
            val ten = Math.pow(10.0, Math.floor(Math.log10(plain)))
            return listOf(1.0, 2.0, 5.0, 10.0).map { it * ten }.first { it >= plain * (1 - 1e-9) }
        }

        private fun rawVrt(raw: File, columns: Int, rows: Int, srs: String, west: Double, north: Double, cell: Double) =
            """<VRTDataset rasterXSize="$columns" rasterYSize="$rows"><SRS>${srs.replace("&", "&amp;").replace("<", "&lt;")}</SRS><GeoTransform>$west, $cell, 0, $north, 0, ${-cell}</GeoTransform>""" +
                """<VRTRasterBand dataType="Float32" band="1" subClass="VRTRawRasterBand"><SourceFilename relativeToVRT="1">${raw.name}</SourceFilename>""" +
                """<ImageOffset>0</ImageOffset><PixelOffset>4</PixelOffset><LineOffset>${4 * columns}</LineOffset><ByteOrder>LSB</ByteOrder></VRTRasterBand></VRTDataset>"""
    }
}
