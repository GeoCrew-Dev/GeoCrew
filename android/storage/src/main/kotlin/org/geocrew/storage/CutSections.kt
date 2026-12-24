package org.geocrew.storage

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.edit.Feature
import org.geocrew.core.geology.CutAttitude
import org.geocrew.core.geology.CutBoundary
import org.geocrew.core.geology.CutLine
import org.geocrew.core.geology.CutSection
import org.geocrew.core.geology.CutUnit
import org.geocrew.core.geology.Values
import org.geocrew.core.project.Along
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Planes
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.project.Vertices

/** A failure: which line is meant is not said, and [layer] has [count]. */
class ManyLines(val layer: String, val count: Int) : Exception("$layer has $count lines: say which by its fid")

/** What a section is cut from: a line of [line] ([fid], or its only one), the heights of [raster], and of layers of the map what is named. Fields are named, not guessed. */
class CutFrom(
    val line: String, val fid: Long?, val raster: String,
    /** A layer of areas; [unitField] holds their names and [rockField] their rocks (the names again without it). */
    val units: String? = null, val unitField: String? = null, val rockField: String? = null,
    /** A layer of lines such as faults, with the fields of their names and, where they have them, their dips. */
    val faults: String? = null, val faultField: String? = null, val faultDirection: String? = null, val faultDip: String? = null,
    /** A layer of points with attitudes, taken to the section along their strikes from no farther than [reach] metres. */
    val attitudes: String? = null, val direction: String? = null, val dip: String? = null, val reach: Double? = null,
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
    if (lines.size > 1) throw ManyLines(from.line, lines.size)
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
        val planes = if (from.faultDirection != null && from.faultDip != null) planesOf(rows.map { it.first }, from.faultDirection, from.faultDip) else rows.map { null }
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
        val planes = planesOf(rows.map { it.first }, from.direction.orEmpty(), from.dip.orEmpty())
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

/** Sections cut from the map along a line (ADR 0027), as numbers. */
class CutActions(private val workspace: Workspace) {
    val actions: List<Action> = listOf(
        object : Action {
            override val spec = CUT_SPEC
            override suspend fun run(caller: Caller, params: JsonObject): ActionResult = cut(params)
        },
    )

    private fun cut(p: JsonObject): ActionResult {
        val project = workspace.current ?: return ActionResult.Failed("no_project", "no project is open")
        fun text(key: String) = (p[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull?.takeIf { it.isNotEmpty() }
        for (key in listOf("line", "units", "faults", "attitudes")) text(key)?.let { name -> if (project.layers.none { it.name == name }) return ActionResult.Failed(ReportActions.NO_LAYER, "the project has no layer $name") }
        if (project.rasters.none { it.name == text("raster") }) return ActionResult.Failed(ReportActions.NO_LAYER, "the project has no raster ${text("raster")}")
        if (text("units") != null && text("unit_field") == null) return ActionResult.Failed(AnalysisActions.NOT_PICKED, "unit_field names the field of the units' names")
        if (text("attitudes") != null && (text("direction") == null || text("dip") == null)) return ActionResult.Failed(AnalysisActions.NOT_PICKED, "direction and dip name the fields the attitudes are in")
        val reach = (p["reach"] as? JsonPrimitive)?.doubleOrNull
        if (reach != null && !(reach >= 0 && reach.isFinite())) return ActionResult.Failed(AnalysisActions.OUT_OF_RANGE, "reach is 0 or more metres")
        val from = CutFrom(
            text("line")!!, (p["fid"] as? JsonPrimitive)?.longOrNull, text("raster")!!, text("units"), text("unit_field"), text("rock_field"),
            text("faults"), text("fault_field"), text("fault_direction"), text("fault_dip"), text("attitudes"), text("direction"), text("dip"), reach,
        )
        val made = try {
            cutSection(project, from)
        } catch (e: ManyLines) {
            return ActionResult.Failed(MANY_LINES, e.message!!)
        } catch (e: NoLines) {
            return ActionResult.Failed(AnalysisActions.NO_LINES, e.message ?: "no lines")
        } catch (e: NotHeights) {
            return ActionResult.Failed(AnalysisActions.NOT_HEIGHTS, e.message ?: "no heights")
        } catch (e: NoCrs) {
            return ActionResult.Failed(AnalysisActions.NO_CRS, e.message ?: "no CRS")
        } catch (e: MissingField) {
            return ActionResult.Failed(AnalysisActions.NO_FIELD, e.message ?: "no such field")
        } catch (e: TooWide) {
            return ActionResult.Failed(AnalysisActions.TOO_WIDE, e.message ?: "too wide")
        } catch (e: NothingToMeasure) {
            return ActionResult.Failed(e.code, e.message ?: "nothing to measure")
        } catch (e: BadFilter) {
            return ActionResult.Failed(AnalysisActions.BAD_FILTER, e.message ?: "bad filter")
        }
        return ActionResult.Done(about(made))
    }

    private fun about(made: CutMade): JsonObject = buildJsonObject {
        fun n(v: Double) = Math.round(v * 100) / 100.0
        val s = made.section
        put("length", n(s.line.length))
        put("azimuth", n(s.line.azimuth(0.0)))
        val known = s.ground.filter { it.second != null }
        put("lowest", known.minOfOrNull { it.second!! }?.let { JsonPrimitive(n(it)) } ?: JsonNull)
        put("highest", known.maxOfOrNull { it.second!! }?.let { JsonPrimitive(n(it)) } ?: JsonNull)
        putJsonArray("units") { for (u in s.units) addJsonObject { put("fid", u.id); put("name", u.name); put("from", n(u.from)); put("to", n(u.to)) } }
        putJsonArray("faults") {
            for (b in s.boundaries) addJsonObject {
                put("fid", b.id)
                put("name", b.name)
                put("at", n(b.at))
                s.height(b.at)?.let { put("height", n(it)) }
                b.plane?.let { put("apparent_dip", n(Planes.apparentDip(it, s.line.azimuth(b.at)).first)) }
            }
        }
        putJsonArray("attitudes") {
            for (a in s.attitudes) addJsonObject {
                put("fid", a.id)
                put("at", n(a.at))
                put("away", n(a.away))
                val (dip, way) = Planes.apparentDip(a.plane, s.line.azimuth(a.at))
                put("apparent_dip", n(dip))
                way?.let { put("towards", n(it)) }
            }
        }
        put("reach", n(made.reach))
        put("too_far", made.far)
        put("no_plane", made.none)
        putJsonArray("problems") { for (q in s.problems) addJsonObject { put("what", q.kind.name.lowercase()); put("from", n(q.from)); put("to", n(q.to)) } }
    }

    companion object {
        const val CUT = "section.cut"

        /** Failure code: the layer has more than one line, and none was named. */
        const val MANY_LINES = "many_lines"

        val CUT_SPEC = ActionSpec(
            CUT, "Cut a section across the map",
            "Works out a section along a line drawn on the map, with nothing written: the ground's heights from a DEM, where geological units and faults come across it, and attitudes near it with their apparent dips. " +
                "line is a layer of lines, fid which of its lines (needed when there are more); raster a DEM; units a layer of areas, unit_field and rock_field the fields of their names and rocks; " +
                "faults a layer of lines, fault_field, fault_direction and fault_dip the fields of their names and how they dip; attitudes a layer of points, direction and dip the fields of their dip direction and dip. " +
                "An attitude is taken to the line along its strike, from no farther than reach metres (a tenth of the line's length by default); the others are counted in too_far. Distances are metres along the line; " +
                "problems lists where there is no height, no unit, or two units at once. Saved features only, those the layers' filters let through",
            Json.parseToJsonElement(
                """{"type": "object", "additionalProperties": false, "required": ["line", "raster"], "properties": {"line": {"type": "string"}, "fid": {"type": "integer"}, "raster": {"type": "string"},
                    "units": {"type": "string"}, "unit_field": {"type": "string"}, "rock_field": {"type": "string"},
                    "faults": {"type": "string"}, "fault_field": {"type": "string"}, "fault_direction": {"type": "string"}, "fault_dip": {"type": "string"},
                    "attitudes": {"type": "string"}, "direction": {"type": "string"}, "dip": {"type": "string"}, "reach": {"type": "number", "minimum": 0}}}""",
            ).jsonObject,
            Risk.VIEW, Stability.PREVIEW, inputs = listOf("vector", "raster"),
            examples = listOf(Json.parseToJsonElement("""{"line": "剖面线", "raster": "高程", "units": "地层", "unit_field": "名称", "attitudes": "产状点", "direction": "倾向", "dip": "倾角"}""").jsonObject),
        )
    }
}
