package org.geocrew.storage

import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Aside
import org.geocrew.core.action.Caller
import org.geocrew.core.action.GdalArguments
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Feature
import org.geocrew.core.project.Beijing54
import org.geocrew.core.project.Datums
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.OwnShifts
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.RasterFormula
import org.geocrew.core.project.Shapes
import org.geocrew.nativelib.VectorDataset

/**
 * The raster tools (ADR 0003, 0017): GDAL's algorithms as actions, their
 * parameters described by GDAL itself ([GDAL_USAGE], [GdalArguments]) and
 * named for people, each with a form drawn from them as the analysis tools
 * have. Each makes a new raster of the open project from its rasters, or a
 * layer of areas from one, saved at once and not undone; what it is given is
 * only read. The raster is a GeoTIFF in the project's folder, made in a hidden
 * folder there and moved out once whole: stopped, refused or cut short, a tool
 * leaves nothing, and what a killed app left goes at the next run. How big it
 * will be is worked out first ([SIZE]), and refused when the phone has no room.
 *
 * GDAL runs through [runner], in a process of its own that can be ended, with
 * the registry's lock let go ([aside]): the work may take minutes.
 */
class RasterTools(
    private val workspace: Workspace,
    private val runner: GdalRunner = GdalRunner.HERE,
    private val aside: Aside = Aside.DIRECT,
    private val freeSpace: (File) -> Long = { it.usableSpace },
    private val probe: suspend (File) -> JsonObject,
) {
    val actions: List<Action> = SPECS.map { spec -> Run(spec) { p -> run(spec.id, p) } } + Run(SIZE_SPEC) { p -> size(p) }

    // Everything a run is to know of the project, read before the lock is let go.
    private class Given(val project: Project, val id: String, val p: JsonObject, val folder: File, val rasters: Map<String, Project.Raster>) {
        var features: File? = null
        var bounds: List<Double> = emptyList()
        var places: List<Shapes.Xy> = emptyList()
        var srs = ""
        var whole = false
        var areas = false
        var leftOut = 0
        var why: String? = null
        var teammates = 0

        fun file(key: String): File = rasters.getValue(p.text(key)!!).file
    }

    private suspend fun run(id: String, p: JsonObject): ActionResult = within(id, p) { given ->
        val project = given.project
        var estimate = false
        val areas = aside.aside {
            runner.session { gdal ->
                val jobs = RasterJobs(given.folder, gdal, { freeSpace(project.folder) })
                make(jobs, given) { from -> estimate = roughly(from, p.text("srs")!!) }.also { LongWork.check() }
            }
        }
        // Meanwhile the project may have been closed: what was made is no one's.
        if (workspace.current !== project) return@within ActionResult.Failed(CLOSED, "the project was closed meanwhile")
        val name = p.text("name") ?: "${p.text("raster") ?: given.rasters.keys.firstOrNull() ?: p.text("layer")}_${if (chinese()) CHINESE.getValue(id) else id.substringAfter('.')}".take(ProjectFormat.MAX_NAME - 4)
        val said = LinkedHashMap<String, JsonElement>()
        if (areas != null) {
            val layer = VectorDataset.open(areas.path).use { ds -> takeMade(project, ds, MADE, name) }
            said[ToolResult.LAYER] = JsonPrimitive(layer.name)
        } else {
            val made = File(given.folder, "made.tif")
            val info = probe(made)
            val free = freeRaster(project, name)
            LongWork.last()
            val file = freeFile(project.folder, free)
            if (!made.renameTo(file)) return@within ActionResult.Failed(FAILED, "${file.path} could not be made")
            try {
                said[ToolResult.LAYER] = JsonPrimitive(project.addRaster(file, JsonObject(info + (RasterActions.FILE_VERSION to JsonPrimitive(fileVersion(file)))), free).name)
            } catch (e: Exception) {
                file.delete()
                throw e
            }
            said[RASTER] = said.getValue(ToolResult.LAYER)
        }
        if (estimate) said[ToolResult.ESTIMATE] = JsonPrimitive(true)
        said[ToolResult.LEFT_OUT] = JsonPrimitive(given.leftOut)
        given.why?.takeIf { given.leftOut > 0 }?.let { said[ToolResult.WHY] = JsonPrimitive(it) }
        if (given.teammates > 0) said[ToolResult.TEAMMATES] = JsonPrimitive(given.teammates)
        ActionResult.Done(JsonObject(workspace.about() + said))
    }

    /** How big tool [p]'s "tool" run with "params" would make its raster, and how much room there is; what would refuse it does so here too. */
    private suspend fun size(p: JsonObject): ActionResult {
        val id = p.text("tool").orEmpty()
        val params = p["params"] as? JsonObject ?: JsonObject(emptyMap())
        if (SPECS.none { it.id == id }) return ActionResult.Failed(AnalysisActions.NO_TOOL, "no raster tool $id")
        return within(id, params) { given ->
            val size = try {
                aside.aside { make(RasterJobs(given.folder, ::gdal, { Long.MAX_VALUE }, only = true), given) {} }
                error("$id asked for no room")
            } catch (e: RasterJobs.Sized) {
                e.size
            }
            ActionResult.Done(
                JsonObject(
                    mapOf(
                        "width" to JsonPrimitive(size.width), "height" to JsonPrimitive(size.height), "bytes" to JsonPrimitive(size.bytes),
                        "free" to JsonPrimitive((freeSpace(given.project.folder) - RasterJobs.SPARE).coerceAtLeast(0)), "makes_areas" to JsonPrimitive(id == POLYGONIZE),
                    ),
                ),
            )
        }
    }

    // Has [work] done on what tool [id] is given by [p], in a folder of its own that goes afterwards whatever happens.
    private suspend fun within(id: String, p: JsonObject, work: suspend (Given) -> ActionResult): ActionResult {
        val project = workspace.current ?: return ActionResult.Failed(AnalysisActions.NO_PROJECT, "no project is open")
        val folder = File(project.folder, WORK + UUID.randomUUID())
        working += folder.path
        try {
            project.folder.listFiles { f -> f.name.startsWith(WORK) && f.path !in working }?.forEach { it.deleteRecursively() }
            val named = listOfNotNull(p.text("raster"), p.text("b"), p.text("c")) + (p["rasters"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            // In the order they lie in on the map, whatever the order they were picked in.
            val rasters = project.rasters.filter { it.name in named }.associateBy { it.name }
            named.firstOrNull { it !in rasters }?.let { return ActionResult.Failed(AnalysisActions.NO_LAYER, "there is no raster $it") }
            rasters.values.firstOrNull { !it.file.exists() }?.let { return ActionResult.Failed(GONE, "${it.file.path} is not there") }
            for (key in listOf("layer", "area")) {
                val layer = p.text(key) ?: continue
                if (project.layers.none { it.name == layer }) return ActionResult.Failed(AnalysisActions.NO_LAYER, "there is no layer $layer")
                if (workspace.editing.isModified(layer)) return ActionResult.Failed(AnalysisActions.UNSAVED, "save or discard the edits of $layer first")
            }
            limits(id, p)?.let { return ActionResult.Failed(AnalysisActions.OUT_OF_RANGE, it) }
            if (!folder.mkdirs()) return ActionResult.Failed(RasterActions.NO_WRITING, "${project.folder} cannot be written to")
            val given = Given(project, id, p, folder, rasters)
            given.teammates = Kept.within(project, workspace.isOnline(project.name)) { read(given) }.second
            return work(given)
        } catch (e: RasterRefused) {
            return ActionResult.Failed(e.code, e.message.orEmpty())
        } catch (e: RasterFormula.Bad) {
            return ActionResult.Failed(FORMULA.getValue(e.why), e.message.orEmpty())
        } catch (e: NothingToMeasure) {
            return ActionResult.Failed(e.code, e.message.orEmpty())
        } catch (e: BadFilter) {
            return ActionResult.Failed(AnalysisActions.BAD_FILTER, e.message.orEmpty())
        } catch (e: TooManyVertices) {
            return ActionResult.Failed(TOO_MANY_KINDS, e.message.orEmpty())
        } catch (e: NotHeights) {
            return ActionResult.Failed(AnalysisActions.NOT_HEIGHTS, e.message.orEmpty())
        } catch (e: NotAreas) {
            return ActionResult.Failed(AnalysisActions.NOT_AREAS, e.message.orEmpty())
        } catch (e: NotPoints) {
            return ActionResult.Failed(AnalysisActions.NOT_POINTS, e.message.orEmpty())
        } catch (e: SameCrs) {
            return ActionResult.Failed(SAME_CRS, e.message.orEmpty())
        } catch (e: UnknownCrs) {
            return ActionResult.Failed(AnalysisActions.UNKNOWN_CRS, e.message.orEmpty())
        } catch (e: NoCrs) {
            return ActionResult.Failed(AnalysisActions.NO_CRS, e.message.orEmpty())
        } catch (e: GdalGone) {
            return ActionResult.Failed(OUT_OF_MEMORY, e.message.orEmpty())
        } catch (e: LongWork.Stopped) {
            throw e
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: ProbeFailed) {
            return ActionResult.Failed(FAILED, e.message.orEmpty())
        } catch (e: Exception) {
            // GDAL's own words for a cut along an area that crosses itself.
            val said = e.message.orEmpty()
            if (id == CLIP && ("invalid" in said || "self-intersection" in said.lowercase())) return ActionResult.Failed(AnalysisActions.INVALID_SHAPES, said)
            return ActionResult.Failed(if (freeSpace(project.folder) < RasterJobs.SPARE / 2) RasterActions.NO_SPACE else FAILED, said)
        } finally {
            folder.deleteRecursively()
            working -= folder.path
        }
    }

    // The first number of [p] outside what tool [id]'s parameter allows, in words; the form keeps to them, an AI may not.
    private fun limits(id: String, p: JsonObject): String? {
        val properties = SPECS.first { it.id == id }.params["properties"] as JsonObject
        for ((key, value) in p) {
            val n = (value as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull ?: continue
            val s = properties[key] as? JsonObject ?: continue
            fun limit(k: String) = (s[k] as? JsonPrimitive)?.doubleOrNull
            if (limit("minimum")?.let { n < it } == true || limit("exclusiveMinimum")?.let { n <= it } == true || limit("maximum")?.let { n > it } == true || !n.isFinite()) return "$key is out of range"
        }
        if (id == MOSAIC && (p["rasters"] as? JsonArray).orEmpty().distinct().size < 2) return "rasters names two or more"
        return null
    }

    // Reads the features the tool works with, those its layer's filter lets through, and copies them out for GDAL.
    private fun read(given: Given) {
        val p = given.p
        val key = if (given.id == CLIP) "area" else if (given.id == RASTERIZE || given.id == VIEWSHED) "layer" else return
        val own = given.project.layers.first { it.name == p.text(key) }
        val srs = own.srs ?: throw NoCrs("${own.name} does not say its CRS")
        val all = savedFeatures(given.project, own.name)
        fun leave(kept: List<Feature>, why: String) {
            given.leftOut += all.size - kept.size
            given.why = why
        }
        when (given.id) {
            CLIP -> {
                val kept = all.filter { Shapes.kind(it.geometry) == Shapes.AREA && Shapes.box(it.geometry) != null }
                if (kept.isEmpty()) throw NotAreas("${own.name} holds no areas").orNoShapes(own, all, "POLYGON")
                leave(kept, ToolResult.NOT_AREA)
                val raster = facts(given.file("raster"))
                val moved = Crs.transform(kept.map { it.geometry }, srs, raster.wkt)
                val boxes = moved.mapNotNull { Shapes.box(it) }.ifEmpty { throw RasterRefused(APART, "the areas and the raster do not meet") }
                given.bounds = listOf(boxes.minOf { it.minX }, boxes.minOf { it.minY }, boxes.maxOf { it.maxX }, boxes.maxOf { it.maxY })
                given.features = copy(given, own, kept)
            }
            VIEWSHED -> {
                val points = all.filter { Shapes.kind(it.geometry) == Shapes.POINT && Shapes.box(it.geometry) != null }
                if (points.isEmpty()) throw NotPoints("${own.name} holds no points").orNoShapes(own, all, "POINT")
                if (points.size > MOST_EYES) throw RasterRefused(TOO_MANY_EYES, "${points.size} points to look from")
                leave(points, ToolResult.NOT_POINT)
                val raster = facts(given.file("raster"))
                given.places = Crs.transform(points.map { it.geometry }, srs, raster.wkt).flatMap { Shapes.points(it).take(1) }
            }
            else -> {
                val field = p.text("field")
                if (field != null && given.project.target(own.name).store.fields.none { it.name == field }) throw RasterRefused(AnalysisActions.NO_FIELD, "no field $field")
                val shaped = all.filter { Shapes.box(it.geometry) != null }
                if (shaped.isEmpty()) throw NothingToMeasure("${own.name} has no feature with a position")
                fun number(f: Feature) = (f.properties[field] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
                val kept = if (field == null) shaped else shaped.filter { number(it) != null }
                if (kept.isEmpty()) throw NothingToMeasure("$field holds no number", AnalysisActions.NO_VALUES)
                leave(kept, if (field != null && kept.size < shaped.size) ToolResult.NO_VALUE else ToolResult.EMPTY)
                given.areas = kept.all { Shapes.kind(it.geometry) == Shapes.AREA }
                given.whole = field != null && kept.all { f -> number(f)!!.let { it % 1.0 == 0.0 && kotlin.math.abs(it) < Int.MAX_VALUE } }
                val boxes = kept.mapNotNull { Shapes.box(it.geometry) }
                given.bounds = listOf(boxes.minOf { it.minX }, boxes.minOf { it.minY }, boxes.maxOf { it.maxX }, boxes.maxOf { it.maxY })
                given.srs = srs
                given.features = copy(given, own, kept)
            }
        }
    }

    private fun facts(file: File) = RasterFacts(Json.parseToJsonElement(gdal(arrayOf("raster", "info", "--format", "json", file.path))).jsonObject, file.path)

    private fun copy(given: Given, own: Project.Layer, kept: List<Feature>): File =
        File(given.folder, "features.gpkg").also { copyOut(given.project, own, kept.map { it.geometry to it.properties }, it, geometry = "GEOMETRY") }

    // Whether taking a raster from a CRS named [from] to [srs] is only an estimate, as reprojectLayer has it.
    private fun roughly(from: String?, srs: String): Boolean = Datums.estimate(from, Crs.nameOf(srs)) && !OwnShifts.has(srs) && !Beijing54.on(from)

    /** Does the tool's work with [jobs]; a GeoPackage with layer [MADE] when it makes areas, null when it made its raster. [from] hears the name of the CRS a raster was taken from. */
    private fun make(jobs: RasterJobs, given: Given, from: (String?) -> Unit): File? {
        val p = given.p
        val args = passed(given.id, p)
        when (given.id) {
            CLIP -> jobs.clip(given.file("raster"), given.features!!, given.bounds, p.flag("only_box"))
            MOSAIC -> jobs.mosaic(given.rasters.values.map { it.file }, p.text("method"))
            REPROJECT -> {
                val srs = p.text("srs")!!
                if (Crs.same(facts(given.file("raster")).wkt, srs) || given.sameCrs(srs)) throw SameCrs("the raster is in $srs already")
                from(jobs.reproject(given.file("raster"), srs, p.text("method")))
            }
            RESIZE -> jobs.resize(given.file("raster"), p.number("metres")!!, p.text("method"))
            CALC -> jobs.calculate(RasterFormula(p.text("formula").orEmpty()), listOf(given.file("raster"), p.text("b")?.let { given.file("b") }, p.text("c")?.let { given.file("c") }))
            POLYGONIZE -> return jobs.polygonize(given.file("raster"), p.number("every"), args, if (chinese()) "值" else "value", MADE)
            RASTERIZE -> jobs.rasterize(given.features!!, given.srs, given.bounds, p.number("metres")!!, p.text("field"), given.whole, given.areas, args)
            FILL -> jobs.fill(given.file("raster"), args)
            VIEWSHED -> jobs.viewshed(given.file("raster"), given.places, p.number("far") ?: 5000.0, args)
            SIEVE -> jobs.sieve(given.file("raster"), args)
            HILLSHADE -> jobs.terrain("hillshade", given.file("raster"), args, bytes = 1)
            else -> jobs.terrain(ALGORITHMS.getValue(given.id).substringAfter(' '), given.file("raster"), args, bytes = 4)
        }
        return null
    }

    private fun Given.sameCrs(srs: String): Boolean {
        val id = ((rasters.values.first().info["crs"] as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull
        return id != null && Crs.same(id, srs)
    }

    // The arguments GDAL is given as they are: each parameter of [p] that is one of its own.
    private fun passed(id: String, p: JsonObject): List<String> = GDAL_ARGS[id].orEmpty().mapNotNull { (key, arg) ->
        val value = p[key] as? JsonPrimitive ?: return@mapNotNull null
        when (value.booleanOrNull.takeIf { !value.isString }) {
            true -> "--$arg"
            false -> null
            null -> "--$arg=" + if (value.isString) value.content else plainArg(value.content.toDouble())
        }
    }

    private fun freeRaster(project: Project, wanted: String): String {
        val base = wanted.trim().take(ProjectFormat.MAX_NAME - 4)
        val taken = project.rasters.map { it.name }
        return generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { n -> taken.none { it.equals(n, ignoreCase = true) } }
    }

    // A file in [folder] for raster [name] that is not there yet, nor anything GDAL would read as its companion.
    private fun freeFile(folder: File, name: String): File {
        val base = name.map { if (it in "/\\:*?\"<>|" || it < ' ') '_' else it }.joinToString("").trim('.', ' ').ifEmpty { "raster" }
        val taken = folder.list().orEmpty().map { it.lowercase() }
        return generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { n -> taken.none { it.startsWith("${n.lowercase()}.tif") } }.let { File(folder, "$it.tif") }
    }

    private class Run(override val spec: ActionSpec, private val body: suspend (JsonObject) -> ActionResult) : Action {
        override suspend fun run(caller: Caller, params: JsonObject): ActionResult = body(params)
    }

    companion object {
        const val CLIP = "raster.clip"
        const val MOSAIC = "raster.mosaic"
        const val REPROJECT = "raster.reproject"
        const val RESIZE = "raster.resize"
        const val CALC = "raster.calc"
        const val POLYGONIZE = "raster.polygonize"
        const val RASTERIZE = "raster.rasterize"
        const val FILL = "raster.fill"
        const val SIEVE = "raster.sieve"
        const val VIEWSHED = "raster.viewshed"
        const val SLOPE = "raster.slope"
        const val ASPECT = "raster.aspect"
        const val ROUGHNESS = "raster.roughness"
        const val TPI = "raster.tpi"
        const val TRI = "raster.tri"
        const val HILLSHADE = "raster.hillshade"

        /** How big a tool's raster would be (the action behind the size its form says). */
        const val SIZE = "raster.tool_size"

        /** In a tool's result, the name of the raster it made ([ToolResult.LAYER] has it too, for the words after); a layer made has only that. */
        const val RASTER = "raster"

        /** The way of working out pixels that goes by what the raster holds. */
        const val AUTO = "auto"

        /** The menu's group for them all. */
        const val GROUP = "raster"

        /** What each is called in Chinese, as in the menu: what it makes is named by it. */
        val CHINESE: Map<String, String> = mapOf(
            CLIP to "裁剪栅格", MOSAIC to "拼接栅格", REPROJECT to "栅格换坐标系", RESIZE to "改栅格大小", CALC to "栅格计算", POLYGONIZE to "栅格转面", RASTERIZE to "转成栅格",
            FILL to "填栅格空洞", SIEVE to "去掉碎块", VIEWSHED to "能看到哪里", SLOPE to "坡度图", ASPECT to "坡向图", ROUGHNESS to "起伏图", TPI to "高低位置图", TRI to "崎岖程度图", HILLSHADE to "山体阴影图",
        )

        /** Failure codes of their own, beside [AnalysisActions]' and [RasterActions]'. */
        const val GONE = "raster_gone"
        const val CLOSED = "raster_project_closed"
        const val FAILED = "raster_failed"
        const val OUT_OF_MEMORY = "raster_out_of_memory"
        const val APART = "raster_apart"
        const val NOT_ALIKE = "raster_not_alike"
        const val NO_GAPS = "raster_no_gaps"
        const val NOT_CLASSES = "raster_not_classes"
        const val TOO_MANY_KINDS = "raster_too_many_kinds"
        const val TOO_MANY_EYES = "raster_too_many_eyes"
        const val SAME_CRS = "raster_same_crs"
        const val ALL_EMPTY = "raster_all_empty"
        const val NO_RASTER_IN_IT = "formula_no_raster"
        const val RASTER_NOT_GIVEN = "formula_raster_not_given"
        private val FORMULA = mapOf(
            RasterFormula.Why.EMPTY to "formula_empty", RasterFormula.Why.UNKNOWN_NAME to "formula_unknown_name",
            RasterFormula.Why.UNEXPECTED to "formula_unexpected", RasterFormula.Why.ARGUMENTS to "formula_arguments",
        )
        val FAILURES: List<String> = listOf(
            GONE, CLOSED, FAILED, OUT_OF_MEMORY, APART, NOT_ALIKE, NO_GAPS, NOT_CLASSES, TOO_MANY_KINDS, TOO_MANY_EYES, SAME_CRS, ALL_EMPTY, NO_RASTER_IN_IT, RASTER_NOT_GIVEN,
            RasterActions.NO_SPACE, RasterActions.NO_WRITING,
        ) + FORMULA.values

        /** The most points [VIEWSHED] looks from at once. */
        const val MOST_EYES = 20

        private const val WORK = ".geocrew-raster-"
        private const val MADE = "made"
        private val working: MutableSet<String> = ConcurrentHashMap.newKeySet()

        /** Which of GDAL's algorithms each runs; the raster calculator is the app's own, as the app's GDAL has none. */
        internal val ALGORITHMS: Map<String, String> = mapOf(
            CLIP to "raster clip", MOSAIC to "raster mosaic", REPROJECT to "raster reproject", RESIZE to "raster resize", POLYGONIZE to "raster polygonize", RASTERIZE to "vector rasterize",
            FILL to "raster fill-nodata", SIEVE to "raster sieve", VIEWSHED to "raster viewshed", SLOPE to "raster slope", ASPECT to "raster aspect", ROUGHNESS to "raster roughness",
            TPI to "raster tpi", TRI to "raster tri", HILLSHADE to "raster hillshade",
        )

        /** Each tool's parameters that are GDAL's own arguments, by the names they go by here. */
        internal val GDAL_ARGS: Map<String, Map<String, String>> = mapOf(
            POLYGONIZE to mapOf("diagonal" to "connect-diagonal-pixels"),
            RASTERIZE to mapOf("all_touched" to "all-touched"),
            FILL to mapOf("cells" to "max-distance", "smooth" to "smoothing-iterations"),
            SIEVE to mapOf("size" to "size-threshold", "diagonal" to "connect-diagonal-pixels"),
            VIEWSHED to mapOf("eye" to "height", "target" to "target-height"),
            SLOPE to mapOf("unit" to "unit"),
            TRI to mapOf("algorithm" to "algorithm"),
            HILLSHADE to mapOf("azimuth" to "azimuth", "altitude" to "altitude", "exaggeration" to "zfactor"),
        )

        internal val USAGE: Map<String, GdalArguments> by lazy { GDAL_USAGE.map { GdalArguments(Json.parseToJsonElement(it).jsonObject) }.associateBy { it.name } }

        private const val RASTER_ANY = """{"type": "string", "x-layer": "raster"}"""
        private const val RASTER_HEIGHTS = """{"type": "string", "x-layer": "dem"}"""
        private const val NAME = """{"type": "string"}"""
        private const val WAYS = """["auto", "nearest", "bilinear", "cubic", "average", "mode"]"""

        private fun json(s: String) = Json.parseToJsonElement(s).jsonObject

        // Tool [id]'s property [key] as GDAL describes its argument, [more] laid over it.
        private fun own(id: String, key: String, more: String = "{}", choices: List<String>? = null, arg: String = GDAL_ARGS.getValue(id).getValue(key)): String =
            USAGE.getValue(ALGORITHMS.getValue(id)).property(arg, json(more), choices).toString()

        // How to work out pixels, the choices being GDAL's and one of the app's.
        private fun method(id: String): String = own(id, "method", """{"enum": $WAYS, "default": "auto"}""", listOf("nearest", "bilinear", "cubic", "average", "mode"), arg = "resampling")

        private fun spec(id: String, name: String, description: String, required: List<String>, properties: List<Pair<String, String>>, example: String) = ActionSpec(
            id, name, "$description. The raster is a GeoTIFF in the project's folder, named [name] (else after the first and the tool); nothing it is given is changed. May take minutes, and can be stopped",
            json("""{"type": "object", "additionalProperties": false, "required": [${required.joinToString { "\"$it\"" }}], "properties": {${(properties + ("name" to NAME)).joinToString { (k, v) -> "\"$k\": $v" }}}}"""),
            Risk.EDIT, Stability.PREVIEW, examples = listOf(json(example)),
        )

        private fun terrain(id: String, name: String, description: String, properties: List<Pair<String, String>> = emptyList(), example: String = "") =
            spec(id, name, "$description, for each pixel of raster [raster] (heights in metres, its scale applied; in longitude and latitude the pixels' size is reckoned with)", listOf("raster"), listOf("raster" to RASTER_HEIGHTS) + properties, """{"raster": "DEM"$example}""")

        val SPECS: List<ActionSpec> = listOf(
            spec(
                CLIP, "Clip raster", "Adds the part of raster [raster] (heights or a picture) that lies within the areas of layer [area], the pixels their edges touch too; with [only_box] all within the rectangle round them. Outside the areas it has no data. Refused (raster_apart) when they do not meet",
                listOf("raster", "area"), listOf("raster" to RASTER_ANY, "area" to """{"type": "string", "x-layer": "area"}""", "only_box" to own(CLIP, "only_box", arg = "only-bbox")), """{"raster": "DEM", "area": "矿区"}""",
            ),
            spec(
                MOSAIC, "Join rasters", "Adds rasters [rasters] (two or more, all heights or all pictures of as many bands) as one, in the CRS of the topmost and as fine as the finest; where they overlap, the topmost on the map that has data shows. [method] is how one in another CRS is worked out",
                listOf("rasters"), listOf("rasters" to """{"type": "array", "items": {"type": "string"}, "x-layers": "raster", "minItems": 2}""", "method" to method(REPROJECT)), """{"rasters": ["DEM 北", "DEM 南"]}""",
            ),
            spec(
                REPROJECT, "Raster to another CRS", "Adds raster [raster] in CRS [srs], its pixels as big on the ground as before. [method]: nearest keeps numbers as they are (kinds), bilinear and cubic weigh those round about (heights, pictures), average and mode take all a new pixel covers; auto goes by what the raster holds",
                listOf("raster", "srs"), listOf("raster" to RASTER_ANY, "srs" to own(REPROJECT, "srs", """{"x-crs": true}""", arg = "dst-crs"), "method" to method(REPROJECT)), """{"raster": "DEM", "srs": "EPSG:4547"}""",
            ),
            spec(
                RESIZE, "Raster in other pixels", "Adds raster [raster] with pixels [metres] wide and high on the ground: bigger ones make it smaller and quicker, smaller ones add no detail. [method] as in raster.reproject",
                listOf("raster", "metres"), listOf("raster" to RASTER_ANY, "metres" to """{"type": "number", "x-unit": "m", "exclusiveMinimum": 0}""", "method" to method(RESIZE)), """{"raster": "DEM", "metres": 90}""",
            ),
            spec(
                CALC, "Raster calculator", "Adds what [formula] gives for each pixel, where A is raster [raster], B is [b] and C is [c], such as (A - B) * 0.3048 or if(A > 30, 1, 0): + - * / ^ %, comparisons, and, or, not, and ${RasterFormula.FUNCTIONS.keys.joinToString()} (angles in degrees). " +
                    "Its pixels are A's; B and C are laid onto them. A pixel without data in any gives none, but for nodata(A) and fill(A, 0)",
                listOf("raster", "formula"), listOf("raster" to RASTER_HEIGHTS, "b" to RASTER_HEIGHTS, "c" to RASTER_HEIGHTS, "formula" to """{"type": "string"}"""), """{"raster": "2026 年 DEM", "b": "2020 年 DEM", "formula": "A - B"}""",
            ),
            spec(
                POLYGONIZE, "Raster to areas", "Adds a layer of areas, one for each patch of pixels of raster [raster] with the same number, the number in field 值 (value). [every] rounds the numbers down to multiples of it first (heights in bands of 100). With [diagonal] pixels that touch at a corner are one patch. Refused (raster_too_many_kinds) past 20000 areas",
                listOf("raster"), listOf("raster" to RASTER_ANY, "every" to """{"type": "number", "exclusiveMinimum": 0}""", "diagonal" to own(POLYGONIZE, "diagonal")), """{"raster": "DEM", "every": 100}""",
            ),
            spec(
                RASTERIZE, "Layer to raster", "Adds a raster with pixels of [metres], in the layer's CRS, of the features of layer [layer]: each its number in [field], or 1 without one; no data where there is none. Of features on top of each other the last shows. With [all_touched] every pixel an area or line touches counts, not only those whose middle it covers",
                listOf("layer", "metres"),
                listOf("layer" to """{"type": "string", "x-layer": "vector"}""", "field" to """{"type": "string", "x-field-of": "layer", "x-field-type": "number"}""", "metres" to """{"type": "number", "x-unit": "m", "exclusiveMinimum": 0}""", "all_touched" to own(RASTERIZE, "all_touched")),
                """{"layer": "地层", "field": "厚度", "metres": 30}""",
            ),
            spec(
                FILL, "Fill gaps in a raster", "Adds raster [raster] with its pixels without data filled from those round the gap, weighed by distance, looking up to [cells] pixels away: a wider gap keeps a hole. [smooth] evens the filled part out that many times",
                listOf("raster"), listOf("raster" to RASTER_HEIGHTS, "cells" to own(FILL, "cells", """{"minimum": 1, "maximum": 10000}"""), "smooth" to own(FILL, "smooth", """{"minimum": 0, "maximum": 100}""")), """{"raster": "DEM", "cells": 50}""",
            ),
            spec(
                SIEVE, "Drop small patches", "Adds raster [raster] (kinds: whole numbers) where each patch of fewer than [size] pixels takes the number of the biggest patch beside it. Refused (raster_not_classes) for numbers with decimals",
                listOf("raster"), listOf("raster" to RASTER_ANY, "size" to own(SIEVE, "size", """{"minimum": 2, "maximum": 1000000, "default": 10}"""), "diagonal" to own(SIEVE, "diagonal")), """{"raster": "分类", "size": 20}""",
            ),
            spec(
                VIEWSHED, "What can be seen", "Adds a raster with 1 where the ground of raster [raster] (heights) can be seen from any point of layer [layer] ($MOST_EYES at most), [eye] metres above the ground there, up to [far] metres away, and no data elsewhere; [target] is how high above the ground what is looked for stands. The earth's curve is reckoned with, trees and houses are not",
                listOf("raster", "layer"),
                listOf(
                    "raster" to RASTER_HEIGHTS, "layer" to """{"type": "string", "x-layer": "point"}""", "eye" to own(VIEWSHED, "eye", """{"x-unit": "m", "default": 1.7, "minimum": 0, "maximum": 10000}"""),
                    "far" to own(VIEWSHED, "far", """{"x-unit": "m", "default": 5000, "minimum": 1, "maximum": 200000}""", arg = "max-distance"), "target" to own(VIEWSHED, "target", """{"x-unit": "m", "default": 0, "minimum": 0, "maximum": 10000}"""),
                ),
                """{"raster": "DEM", "layer": "基站", "far": 3000}""",
            ),
            terrain(SLOPE, "Slope raster", "Adds how steep the ground is, in degrees or percent ([unit])", listOf("unit" to own(SLOPE, "unit")), """, "unit": "degree""""),
            terrain(ASPECT, "Aspect raster", "Adds which way the ground faces, in degrees clockwise from north; flat ground has no data"),
            terrain(ROUGHNESS, "Relief raster", "Adds how much the heights differ among each pixel and the eight round it, in metres"),
            terrain(TPI, "Position raster", "Adds how much higher than the mean of the eight round it: ridges above nothing, gullies below"),
            terrain(TRI, "Ruggedness raster", "Adds the terrain ruggedness index: the root of the sum of the squares of the differences from the eight round it (Riley) or their mean (Wilson)", listOf("algorithm" to own(TRI, "algorithm"))),
            terrain(
                HILLSHADE, "Hillshade raster", "Adds the ground as it looks lit from [azimuth] (degrees from north), the light [altitude] degrees high, the heights [exaggeration] times as high; to hand on as a picture: to see it on the map, raster.display draws any DEM so",
                listOf(
                    "azimuth" to own(HILLSHADE, "azimuth", """{"x-unit": "deg", "minimum": 0, "maximum": 360}"""), "altitude" to own(HILLSHADE, "altitude", """{"x-unit": "deg"}"""),
                    "exaggeration" to own(HILLSHADE, "exaggeration", """{"default": 1, "maximum": 100}"""),
                ),
            ),
        )

        private val SIZE_SPEC = ActionSpec(
            SIZE, "How big a raster tool's result is", "For raster tool [tool] with [params], before it runs: the pixels across and down, the most bytes they take while it is made and those free on the phone",
            json("""{"type": "object", "additionalProperties": false, "required": ["tool", "params"], "properties": {"tool": {"type": "string"}, "params": {"type": "object"}}}"""),
            Risk.VIEW, Stability.PREVIEW, examples = listOf(json("""{"tool": "raster.resize", "params": {"raster": "DEM", "metres": 1}}""")),
        )

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
        private fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull == true
    }
}
