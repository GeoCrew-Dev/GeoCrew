package org.geocrew.storage

import java.io.File
import java.io.OutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Aside
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.geology.ColumnBed
import org.geocrew.core.geology.ColumnFigure
import org.geocrew.core.geology.Figure
import org.geocrew.core.geology.IntervalFields
import org.geocrew.core.geology.IntervalProblem
import org.geocrew.core.geology.Intervals
import org.geocrew.core.geology.SvgPaper
import org.geocrew.core.geology.TextWidth
import org.geocrew.core.geology.Values
import org.geocrew.core.project.LongWork
import org.geocrew.core.report.Block
import org.geocrew.core.report.Docx
import org.geocrew.core.report.PdfReport

/**
 * Columns of boreholes, wells, pits and logged profiles (ADR 0027), drawn
 * from a layer whose rows go from one depth to another, saying what each
 * holds: of one hole or of all of them.
 */
class ColumnActions(private val workspace: Workspace, private val folder: File, private val hands: ReportHands, private val width: TextWidth, private val aside: Aside = Aside.DIRECT) {
    private val features = workspace.actions.single { it.spec.id == Workspace.FEATURES }

    val actions: List<Action> = listOf(
        object : Action {
            override val spec = READ_SPEC
            override suspend fun run(caller: Caller, params: JsonObject): ActionResult = read(caller, params)
        },
        object : Action {
            override val spec = DRAW_SPEC
            override suspend fun run(caller: Caller, params: JsonObject): ActionResult = draw(caller, params)
        },
    )

    private class Holes(val rows: Map<String, List<JsonObject>>, val fields: IntervalFields)

    // The holes meant with their rows; an ActionResult when there is none, or no telling which fields hold the depths.
    private suspend fun holes(caller: Caller, p: JsonObject): Any {
        val project = workspace.current ?: return ActionResult.Failed("no_project", "no project is open")
        val layer = p.text("layer")!!
        if (project.layers.none { it.name == layer }) return ActionResult.Failed(ReportActions.NO_LAYER, "the project has no layer $layer")
        val names = project.target(layer).store.fields.map { it.name }
        for (key in FIELDS) p.text(key)?.let { if (it !in names) return ActionResult.Failed(AnalysisActions.NO_FIELD, "$layer has no field $it") }
        val known = IntervalFields.of(names)
        // Named by nobody, a depth is not guessed; one named alone stands alone: the other may be of something else.
        val asked = p.text("from") != null || p.text("to") != null
        val from = if (asked) p.text("from") else known?.from
        val to = if (asked) p.text("to") else known?.to
        if (from == null && to == null) return ActionResult.Failed(AnalysisActions.NOT_PICKED, "from and to name the fields the depths are in: $layer has ${names.joinToString()}")
        val plain = IntervalFields.of(names, from, to)
        fun field(key: String, plain: String?) = if (key in p) p.text(key) else plain
        val fields = IntervalFields(from, to, field("hole_field", plain.hole), field("name_field", plain.name), field("rock", plain.rock), field("unit", plain.unit), field("text", plain.text))
        // Whatever the layer's filter: with a bed hidden a column would show a gap that is none.
        val read = features.run(caller, buildJsonObject { put("layer", layer) })
        if (read !is ActionResult.Done) return read
        val all = Intervals.byHole(Values.features(read.output.jsonObject), fields)
        val hole = (p["hole"] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull ?: return Holes(all, fields)
        return Holes(mapOf(hole to (all[hole] ?: return ActionResult.Failed(NO_HOLE, "there is no hole $hole, but ${all.keys.take(50).joinToString()}"))), fields)
    }

    private suspend fun read(caller: Caller, p: JsonObject): ActionResult {
        val read = holes(caller, p).let { it as? Holes ?: return it as ActionResult }
        val shown = read.rows.entries.take(MOST_READ)
        return ActionResult.Done(
            buildJsonObject {
                putJsonArray("fields") { with(read.fields) { listOfNotNull(hole, name, from, to, rock, unit, text) }.forEach { add(it) } }
                put("holes", read.rows.size)
                putJsonArray("columns") {
                    for ((hole, rows) in shown) addJsonObject {
                        val (beds, problems) = Intervals.of(hole, rows, read.fields)
                        put("hole", hole)
                        put("depth", beds.maxOfOrNull { it.bottom } ?: 0.0)
                        putJsonArray("beds") { for (b in beds) addJsonObject { put("fid", b.id); put("name", b.name); put("from", b.top); put("to", b.bottom); b.rock?.let { put("rock", it) }; b.unit?.let { put("unit", it) } } }
                        putJsonArray("problems") { for (q in problems) addJsonObject { put("what", q.kind.name.lowercase()); put("fid", q.id); if (q.value > 0) put("metres", Math.round(q.value * 100) / 100.0) } }
                    }
                }
            },
        )
    }

    private suspend fun draw(caller: Caller, p: JsonObject): ActionResult {
        val project = workspace.current ?: return ActionResult.Failed("no_project", "no project is open")
        workspace.keptIn(project)?.let { return it }
        val read = holes(caller, p).let { it as? Holes ?: return it as ActionResult }
        val layer = p.text("layer")!!
        if (workspace.isOnline(project.name)) {
            val not = project.notKept(layer)
            if (not == null || read.rows.values.any { rows -> rows.any { Values.id(it) in not } }) return ActionResult.Failed(AnalysisActions.NOT_KEPT, "some rows of these holes may not leave the team")
        }
        val zh = p.text("language") != "en"
        val format = p.text("format") ?: "pdf"
        val worked = read.rows.map { (hole, rows) -> hole to Intervals.of(hole, rows, read.fields) }
        val drawable = worked.map { (hole, w) -> hole to w.first }.filter { it.second.isNotEmpty() }
        // Those of which the file does not show all there is, for whoever hands it on to know.
        val odd = worked.filter { (_, w) -> w.first.isNotEmpty() && w.second.any { it.kind != IntervalProblem.Kind.NO_PATTERN } }.map { it.first }
        if (drawable.isEmpty()) return ActionResult.Failed(AnalysisActions.NO_VALUES, "no row has a depth it begins at and a deeper one it ends at")
        val picture = format == "png" || format == "svg"
        if (picture && drawable.size > 1) return ActionResult.Failed(MORE_PAGES, "a $format holds one column: say which hole, or write a pdf")
        val scale = (p["scale"] as? JsonPrimitive)?.intOrNull
        fun pages(hole: String, beds: List<ColumnBed>) = ColumnFigure.of(beds, scale ?: ColumnFigure.scaleFor(beds), title(hole, layer, zh), SectionTexts.column(zh), width, look = LongWork::check)
        return aside.aside {
            LongWork.check()
            val single = if (drawable.size == 1) pages(drawable[0].first, drawable[0].second) else emptyList()
            if (picture && single.size > 1) return@aside ActionResult.Failed(MORE_PAGES, "at 1:$scale it takes ${single.size} pages: write a pdf, or take a smaller scale")
            var count = 0
            val figures = if (single.isNotEmpty()) single.asSequence() else drawable.asSequence().flatMap { pages(it.first, it.second) }
            val title = title(drawable.singleOrNull()?.first.orEmpty(), layer, zh)
            val file = writtenReport(folder, project.name, title, format) { out -> write(figures.onEach { count++ }, format, title, out) }
            ActionResult.Done(
                buildJsonObject {
                    put("path", file.path)
                    put("holes", drawable.size)
                    put("pages", count)
                    put("empty", read.rows.size - drawable.size)
                    putJsonArray("left_out") { for ((hole, w) in worked) if (w.first.isEmpty()) add(hole) }
                    putJsonArray("odd") { odd.forEach { add(it) } }
                },
            )
        }
    }

    private fun write(figures: Sequence<Figure>, format: String, title: String, out: OutputStream) {
        fun blocks() = figures.flatMapIndexed { i, f -> listOfNotNull(Block.NewPage.takeIf { i > 0 }, Block.Drawing(f, hands.picture(f))) }
        when (format) {
            "svg" -> out.write(SvgPaper.of(figures.first(), width).toByteArray())
            "png" -> out.write(hands.picture(figures.first()).bytes())
            "docx" -> Docx.write(blocks(), out, title, look = LongWork::check)
            else -> PdfReport.write(blocks(), out, hands.glyphs(), title, look = LongWork::check)
        }
    }

    companion object {
        const val READ = "column.read"
        const val DRAW = "column.draw"

        /** Failure code: the layer has no hole of that number. */
        const val NO_HOLE = "no_hole"

        /** Failure code: a picture holds one page, and it takes several. */
        const val MORE_PAGES = "more_pages"

        private const val MOST_READ = 200
        private val FIELDS = listOf("from", "to", "hole_field", "name_field", "rock", "unit", "text")

        /** What a column is called: by its hole, or by its [layer] when that has no number. */
        fun title(hole: String, layer: String, zh: Boolean): String = "${hole.ifEmpty { layer }} ${if (zh) "柱状图" else "column"}"

        private const val WHICH = """"layer": {"type": "string"}, "hole": {"type": "string"}, "from": {"type": "string"}, "to": {"type": "string"}, "hole_field": {"type": "string"}, "name_field": {"type": "string"},
            "rock": {"type": "string"}, "unit": {"type": "string"}, "text": {"type": "string"}"""
        private const val HOW = "layer has a row for each bed; hole is the number of one hole, all of them without it. from and to name the fields of the depths in metres (one is enough: beds then follow on one another), " +
            "hole_field, name_field, rock, unit and text those of the hole's number, the bed's, its rock or soil, its formation and its description: all known by themselves when their names are plain, and an empty one says there is none"

        val READ_SPEC = ActionSpec(
            READ, "Read the beds of boreholes",
            "Gives the beds of boreholes, wells, pits or logged profiles from a table of depths, from the top down, with nothing written, edits not saved included. $HOW. " +
                "problems lists beds without a depth or that end above where they begin (left out), that overlap, that leave a gap, or whose rock has no pattern",
            Json.parseToJsonElement("""{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {$WHICH}}""").jsonObject,
            Risk.VIEW, Stability.PREVIEW, inputs = listOf("vector"),
            examples = listOf(Json.parseToJsonElement("""{"layer": "钻孔分层", "hole": "ZK1"}""").jsonObject),
        )

        val DRAW_SPEC = ActionSpec(
            DRAW, "Draw columns of boreholes",
            "Draws the columns of boreholes, wells, pits or logged profiles, each bed with the pattern of its rock, its depth, thickness and description, true to scale, into a new file in the export folder. $HOW. " +
                "scale is 1 to so many, by default the largest at which a hole fits a page; a longer one goes on on more pages. pdf and docx hold any number of holes and pages, png and svg one page",
            Json.parseToJsonElement(
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {$WHICH, "format": {"type": "string", "enum": ["pdf", "docx", "png", "svg"], "default": "pdf"},
                    "scale": {"type": "integer", "minimum": 1}, "language": {"type": "string", "enum": ["zh", "en"]}}}""",
            ).jsonObject,
            Risk.SEND, Stability.PREVIEW, inputs = listOf("vector"),
            examples = listOf(Json.parseToJsonElement("""{"layer": "钻孔分层", "hole": "ZK1", "scale": 100, "language": "zh"}""").jsonObject),
        )

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull?.takeIf { it.isNotEmpty() }
    }
}
