package org.geocrew.storage

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Aside
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.edit.Feature
import org.geocrew.core.geology.CutAttitude
import org.geocrew.core.geology.CutBoundary
import org.geocrew.core.geology.CutFigure
import org.geocrew.core.geology.CutLine
import org.geocrew.core.geology.CutSection
import org.geocrew.core.geology.CutUnit
import org.geocrew.core.geology.SvgPaper
import org.geocrew.core.geology.TextWidth
import org.geocrew.core.geology.Values
import org.geocrew.core.project.Along
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Planes
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.project.Vertices
import org.geocrew.core.report.Block
import org.geocrew.core.report.Docx
import org.geocrew.core.report.PdfReport

/** A failure: which line is meant is not said, and [layer] has [count]; or the one named is in as many [parts]. */
class ManyLines(val layer: String, val count: Int, val parts: Boolean = false) :
    Exception(if (parts) "this line of $layer is in $count parts: a section goes along one that is whole" else "$layer has $count lines: say which by its fid")

/**
 * What a section is cut from: a line of [line] ([fid], or its only one), the heights of [raster], and of layers of the map what
 * is named. Fields are named, not guessed; a field of directions holds dip directions, or strikes with the dip to their right
 * where [faultStrike] or [strike] says so.
 */
class CutFrom(
    val line: String, val fid: Long?, val raster: String,
    /** A layer of areas; [unitField] holds their names and [rockField] their rocks (the names again without it). */
    val units: String? = null, val unitField: String? = null, val rockField: String? = null,
    /** A layer of lines such as faults, with the fields of their names and, where they have them, their dips. */
    val faults: String? = null, val faultField: String? = null, val faultDirection: String? = null, val faultDip: String? = null,
    /** A layer of points with attitudes, taken to the section along their strikes from no farther than [reach] metres. */
    val attitudes: String? = null, val direction: String? = null, val dip: String? = null, val reach: Double? = null,
    val faultStrike: Boolean = false, val strike: Boolean = false,
)

/** A section cut from the map: how many attitudes lay too far off ([far]) or had no plane to read ([none]), and [reach], how far they may lie. */
class CutMade(val section: CutSection, val far: Int, val none: Int, val reach: Double)

private fun positionOf(p: JsonArray): DoubleArray = DoubleArray(p.size) { (p[it] as JsonPrimitive).content.toDouble() }

/** How many places of the ground are read along a section. */
private const val GROUND = 600

/** Cuts a section of [project] as [from] says, of saved features the layers' filters let through. */
fun cutSection(project: Project, from: CutFrom): CutMade {
    val frame = frameOf(project, from.line)
    val lines = lineParts(frame).filter { (i, _, _) -> from.fid == null || frame.kept[i].fid == from.fid }
    if (lines.isEmpty()) throw NoLines(if (from.fid == null) "${from.line} holds no lines" else "${from.line} has no line ${from.fid}")
    if (lines.size > 1) throw ManyLines(from.line, lines.size, parts = lines.map { (i, _, _) -> i }.distinct().size == 1)
    val (_, own, _) = lines.single()
    // In metres about this line, not about all of its layer.
    val places = Crs.transform(own.map(::pointAt), frame.srs, Crs.LONGITUDE_LATITUDE)
    val middle = positionOf(Vertices.parts(places[places.size / 2]).firstOrNull()?.positions?.firstOrNull() ?: throw NoLines("${from.line} cannot be taken to longitude and latitude"))
    val metric = localMetres(middle[0], middle[1])
    val inMetres = Crs.transform(own.map(::pointAt), frame.srs, metric).map { p -> positionOf(Vertices.parts(p).firstOrNull()?.positions?.firstOrNull() ?: throw NoLines("${from.line} cannot be taken to metres")) }
    val points = inMetres.map { Xy(it[0], it[1]) }
    if (points.distinct().size < 2) throw NoLines("${from.line} holds no line with two places")
    val line = CutLine(points)

    val raster = project.rasters.firstOrNull { it.name == from.raster } ?: throw IllegalArgumentException("there is no raster ${from.raster}")
    if (!heights(raster.info)) throw NotHeights("${from.raster} is not a single band of heights")
    val marks = ((0..GROUND).map { line.length * it / GROUND } + line.marks).distinct().sorted()
    val grid = rasterGrid(raster)
    val ground = marks.map { s -> Along.at(own, inMetres, s)?.let { Xy(it[0], it[1]) } }
    val read = bilinearReads(raster, grid, pixelsOf(grid, frame.srs, ground))

    // The saved features of a layer, each with its shape in the same metres.
    fun shapes(layer: String, vararg fields: String?): List<Pair<Feature, JsonObject?>> {
        LongWork.check()
        val srs = (project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")).srs ?: throw NoCrs("$layer does not say its CRS")
        needFields(project.target(layer).store, layer, *fields)
        val features = savedFeatures(project, layer)
        return features.zip(Crs.transform(features.map { it.geometry }, srs, metric))
    }
    fun name(f: Feature, field: String?): String = field?.let { Values.text(f.properties[it]) }.orEmpty()

    val units = from.units?.let { layer ->
        shapes(layer, from.unitField, from.rockField).flatMap { (f, shape) ->
            LongWork.check()
            val unit = name(f, from.unitField)
            Shapes.areas(shape).flatMap { rings -> line.inside(rings) }.map { CutUnit(unit, name(f, from.rockField).ifEmpty { unit }, it.start, it.endInclusive, f.fid) }
        }
    }.orEmpty()
    val faults = from.faults?.let { layer ->
        val rows = shapes(layer, from.faultField, from.faultDirection, from.faultDip)
        val planes = if (from.faultDirection != null && from.faultDip != null) planesOf(rows.map { it.first }, from.faultDirection, from.faultDip, from.faultStrike) else rows.map { null }
        rows.flatMapIndexed { i, (f, shape) ->
            LongWork.check()
            Vertices.parts(shape).flatMap { part -> line.crossings(part.positions.map(::positionOf).map { Xy(it[0], it[1]) }) }.sorted().map { CutBoundary(name(f, from.faultField), it, planes[i], f.fid) }
        }
    }.orEmpty()
    val reach = from.reach ?: (line.length / 10)
    var far = 0
    var none = 0
    val attitudes = from.attitudes?.let { layer ->
        val rows = shapes(layer, from.direction, from.dip)
        val planes = planesOf(rows.map { it.first }, from.direction.orEmpty(), from.dip.orEmpty(), from.strike)
        rows.mapIndexedNotNull { i, (f, shape) ->
            val plane = planes[i]
            val p = shape?.let { Vertices.parts(it).firstOrNull()?.positions?.firstOrNull() }?.let(::positionOf)
            if (plane == null || p == null) return@mapIndexedNotNull null.also { none++ }
            val strike = plane.dipDirection?.takeIf { plane.dip > 0 }?.let { it + 90 }
            line.taken(Xy(p[0], p[1]), strike, reach)?.let { (at, away) -> CutAttitude(at, away, plane, f.fid) } ?: null.also { far++ }
        }
    }.orEmpty()
    return CutMade(CutSection.of(line, marks.zip(read), units, faults, attitudes), far, none, reach)
}

/** Sections cut from the map along a line (ADR 0027): as numbers, and drawn into files. */
class CutActions(private val workspace: Workspace, private val folder: File, private val hands: ReportHands, private val width: TextWidth, private val aside: Aside = Aside.DIRECT) {
    val actions: List<Action> = listOf(
        object : Action {
            override val spec = CUT_SPEC
            override suspend fun run(caller: Caller, params: JsonObject): ActionResult = made(params).let { if (it is CutMade) ActionResult.Done(CutNumbers.of(it, params.yes("whole"))) else it as ActionResult }
        },
        object : Action {
            override val spec = DRAW_SPEC
            override suspend fun run(caller: Caller, params: JsonObject): ActionResult = draw(params)
        },
    )

    // The section as asked for, or an ActionResult that says what stands in the way.
    private fun made(p: JsonObject): Any {
        val project = workspace.current ?: return ActionResult.Failed("no_project", "no project is open")
        val used = listOf("line", "units", "faults", "attitudes").mapNotNull { p.text(it) }
        for (name in used) if (project.layers.none { it.name == name }) return ActionResult.Failed(ReportActions.NO_LAYER, "the project has no layer $name")
        if (project.rasters.none { it.name == p.text("raster") }) return ActionResult.Failed(ReportActions.NO_LAYER, "the project has no raster ${p.text("raster")}")
        // Read from what is saved: a line just drawn, or an area just moved, would be left out without a word.
        used.filter(workspace.editing::isModified).distinct().let { if (it.isNotEmpty()) return ActionResult.Failed("unsaved", "save or discard the edits of ${it.joinToString()} first") }
        if (p.text("units") != null && p.text("unit_field") == null) return ActionResult.Failed(AnalysisActions.NOT_PICKED, "unit_field names the field of the units' names")
        if (p.text("attitudes") != null && (p.text("direction") == null || p.text("dip") == null)) return ActionResult.Failed(AnalysisActions.NOT_PICKED, "direction and dip name the fields the attitudes are in")
        if ((p.text("fault_direction") == null) != (p.text("fault_dip") == null)) return ActionResult.Failed(AnalysisActions.NOT_PICKED, "fault_direction and fault_dip go together")
        val reach = (p["reach"] as? JsonPrimitive)?.doubleOrNull
        if (reach != null && !(reach >= 0 && reach.isFinite())) return ActionResult.Failed(AnalysisActions.OUT_OF_RANGE, "reach is 0 or more metres")
        val from = CutFrom(
            p.text("line")!!, (p["fid"] as? JsonPrimitive)?.longOrNull, p.text("raster")!!, p.text("units"), p.text("unit_field"), p.text("rock_field"),
            p.text("faults"), p.text("fault_field"), p.text("fault_direction"), p.text("fault_dip"), p.text("attitudes"), p.text("direction"), p.text("dip"), reach,
            p.yes("fault_strike"), p.yes("strike"),
        )
        return try {
            cutSection(project, from)
        } catch (e: ManyLines) {
            ActionResult.Failed(if (e.parts) IN_PARTS else MANY_LINES, e.message!!)
        } catch (e: NoLines) {
            ActionResult.Failed(AnalysisActions.NO_LINES, e.message ?: "no lines")
        } catch (e: NotHeights) {
            ActionResult.Failed(AnalysisActions.NOT_HEIGHTS, e.message ?: "no heights")
        } catch (e: NoCrs) {
            ActionResult.Failed(AnalysisActions.NO_CRS, e.message ?: "no CRS")
        } catch (e: MissingField) {
            ActionResult.Failed(AnalysisActions.NO_FIELD, e.message ?: "no such field")
        } catch (e: TooWide) {
            ActionResult.Failed(AnalysisActions.TOO_WIDE, e.message ?: "too wide")
        } catch (e: NothingToMeasure) {
            ActionResult.Failed(e.code, e.message ?: "nothing to measure")
        } catch (e: BadFilter) {
            ActionResult.Failed(AnalysisActions.BAD_FILTER, e.message ?: "bad filter")
        }
    }

    private suspend fun draw(p: JsonObject): ActionResult {
        val project = workspace.current ?: return ActionResult.Failed("no_project", "no project is open")
        workspace.keptIn(project)?.let { return it }
        val made = made(p).let { it as? CutMade ?: return it as ActionResult }
        // One that lacks a teammate's fault would show a hill without it: all may leave the team, or none does.
        if (workspace.isOnline(project.name)) {
            val fid = (p["fid"] as? JsonPrimitive)?.longOrNull
            for ((key, fids) in listOf("line" to listOfNotNull(fid), "units" to made.section.units.map { it.id }, "faults" to made.section.boundaries.map { it.id }, "attitudes" to made.section.attitudes.map { it.id })) {
                val not = project.notKept(p.text(key) ?: continue)
                // Which line it is, when it is the only one, is not said.
                if (not == null || fids.any { it in not } || (key == "line" && fid == null && not.isNotEmpty())) return ActionResult.Failed(AnalysisActions.NOT_KEPT, "some of what the section shows may not leave the team")
            }
        }
        val zh = p.text("language") != "en"
        val high = (p["high"] as? JsonPrimitive)?.intOrNull ?: 1
        val scale = (p["scale"] as? JsonPrimitive)?.intOrNull ?: CutFigure.scaleFor(made.section.line.length)
        val format = p.text("format") ?: "pdf"
        val title = CutTexts.title(p.text("name") ?: p.text("line")!!, zh)
        return aside.aside {
            LongWork.check()
            val figure = CutFigure.of(made.section, scale, high, CutTexts.words(zh), width, title = title, notes = CutTexts.notes(made, high, zh).map { it.text })
                ?: return@aside ActionResult.Failed(AnalysisActions.NO_VALUES, "the raster has no height along this line")
            if (maxOf(figure.width, figure.height) > WIDEST) return@aside ActionResult.Failed(TOO_LARGE, "at 1:$scale it is ${figure.width.toInt()} by ${figure.height.toInt()} mm: take a smaller scale")
            val file = writtenReport(folder, project.name, title, format) { out ->
                val blocks = sequenceOf(Block.Drawing(figure, hands.picture(figure)))
                when (format) {
                    "svg" -> out.write(SvgPaper.of(figure, width).toByteArray())
                    "png" -> out.write(hands.picture(figure).bytes())
                    "docx" -> Docx.write(blocks, out, title, look = LongWork::check)
                    else -> PdfReport.write(blocks, out, hands.glyphs(), title, look = LongWork::check)
                }
            }
            ActionResult.Done(buildJsonObject { put("path", file.path); put("scale", scale); put("problems", made.section.problems.size) })
        }
    }

    companion object {
        const val CUT = "section.cut"
        const val DRAW = "section.cut_draw"

        /** Failure code: the layer has more than one line, and none was named. */
        const val MANY_LINES = "many_lines"

        /** Failure code: the line named is in several parts. */
        const val IN_PARTS = "line_in_parts"

        /** Failure code: at that scale the drawing is wider than [WIDEST] millimetres. */
        const val TOO_LARGE = "too_large_a_drawing"

        /** The widest and highest drawing written, in millimetres. */
        const val WIDEST = 1000.0

        private const val WHAT = """"line": {"type": "string"}, "fid": {"type": "integer"}, "raster": {"type": "string"},
                    "units": {"type": "string"}, "unit_field": {"type": "string"}, "rock_field": {"type": "string"},
                    "faults": {"type": "string"}, "fault_field": {"type": "string"}, "fault_direction": {"type": "string"}, "fault_dip": {"type": "string"}, "fault_strike": {"type": "boolean"},
                    "attitudes": {"type": "string"}, "direction": {"type": "string"}, "dip": {"type": "string"}, "strike": {"type": "boolean"}, "reach": {"type": "number", "minimum": 0}"""
        private const val HOW = "line is a layer of lines, fid which of its lines (needed when there are more); raster a DEM; units a layer of areas, unit_field and rock_field the fields of their names and rocks; " +
            "faults a layer of lines, fault_field, fault_direction and fault_dip the fields of their names and how they dip; attitudes a layer of points, direction and dip the fields of their dip direction and dip. " +
            "strike and fault_strike say that the field of directions holds strikes, the dip to their right. " +
            "An attitude is taken to the line along its strike, from no farther than reach metres (a tenth of the line's length by default). Saved features only, those the layers' filters let through"

        val CUT_SPEC = ActionSpec(
            CUT, "Cut a section across the map",
            "Works out a section along a line drawn on the map, with nothing written: the ground's heights from a DEM, where geological units and faults come across it, and attitudes near it with their apparent dips. $HOW. " +
                "Distances are metres along the line; too_far counts the attitudes beyond reach, no_plane those that say none; problems lists where there is no height, no unit, or two units at once. " +
                "whole gives the ground's heights too, for a drawing: leave it out",
            Json.parseToJsonElement("""{"type": "object", "additionalProperties": false, "required": ["line", "raster"], "properties": {$WHAT, "whole": {"type": "boolean"}}}""").jsonObject,
            Risk.VIEW, Stability.PREVIEW, inputs = listOf("vector", "raster"),
            examples = listOf(Json.parseToJsonElement("""{"line": "剖面线", "raster": "高程", "units": "地层", "unit_field": "名称", "attitudes": "产状点", "direction": "倾向", "dip": "倾角"}""").jsonObject),
        )

        val DRAW_SPEC = ActionSpec(
            DRAW, "Draw a section cut across the map",
            "Draws a section along a line of the map into a new file in the export folder: the ground from a DEM, the units under it with their rocks' patterns, faults, and attitudes at their apparent dips. $HOW. " +
                "name is what the section is called; scale is 1 to so many, by default the largest that fits a page; high draws heights so many times larger than distances, dips steeper with them",
            Json.parseToJsonElement(
                """{"type": "object", "additionalProperties": false, "required": ["line", "raster"], "properties": {$WHAT, "name": {"type": "string"}, "format": {"type": "string", "enum": ["pdf", "docx", "png", "svg"], "default": "pdf"},
                    "scale": {"type": "integer", "minimum": 1}, "high": {"type": "integer", "minimum": 1, "maximum": 20}, "language": {"type": "string", "enum": ["zh", "en"]}}}""",
            ).jsonObject,
            Risk.SEND, Stability.PREVIEW, inputs = listOf("vector", "raster"),
            examples = listOf(Json.parseToJsonElement("""{"line": "剖面线", "raster": "高程", "units": "地层", "unit_field": "名称", "high": 2, "language": "zh"}""").jsonObject),
        )

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull?.takeIf { it.isNotEmpty() }
        private fun JsonObject.yes(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull == true
    }
}
