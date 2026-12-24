package org.geocrew.storage

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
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
import org.geocrew.core.geology.ColumnFigure
import org.geocrew.core.geology.ColumnWords
import org.geocrew.core.geology.MeasuredSection
import org.geocrew.core.geology.SectionFields
import org.geocrew.core.geology.SectionFigure
import org.geocrew.core.geology.SectionProblem
import org.geocrew.core.geology.SectionWords
import org.geocrew.core.geology.Sections
import org.geocrew.core.geology.TextWidth
import org.geocrew.core.geology.Values
import org.geocrew.core.geology.sectionFields
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Planes
import org.geocrew.core.report.Docx
import org.geocrew.core.report.PdfReport
import org.geocrew.core.report.SectionReport
import org.geocrew.core.report.Xlsx

/** The words sections and columns are drawn with, Chinese or English. */
object SectionTexts {
    fun section(zh: Boolean): SectionWords =
        if (zh) SectionWords("高程（米）", "相对高差（米）", "比例尺", "剖面方向", ::attitude) else SectionWords("Height (m)", "Rise (m)", "Scale", "Going", ::attitude)

    fun column(zh: Boolean): ColumnWords =
        if (zh) ColumnWords("深度\n（米）", "厚度\n（米）", "地层", "层号", "层厚\n（米）", "柱状图", "岩性描述", "比例尺", "第 %1\$d 页，共 %2\$d 页", "（接上页）")
        else ColumnWords("Depth\n(m)", "Height\n(m)", "Unit", "Bed", "Thick\n(m)", "Column", "Description", "Scale", "Page %1\$d of %2\$d", "(from the page before)")

    internal fun attitude(p: Planes.Plane): String {
        fun n(v: Double) = (Math.round(v * 10) / 10.0).let { if (it % 1 == 0.0) it.toLong().toString() else it.toString() }
        return (p.dipDirection?.let { n(it % 360) } ?: "-") + "°∠" + n(p.dip) + "°"
    }
}

/**
 * Sections measured along a traverse (ADR 0027), worked out from two layers
 * of the open project: the legs and the beds on them (the templates
 * section-leg and section-bed), held together by the section's number.
 */
class SectionActions(private val workspace: Workspace, private val folder: File, private val hands: ReportHands, private val width: TextWidth, private val aside: Aside = Aside.DIRECT) {
    private val features = workspace.actions.single { it.spec.id == Workspace.FEATURES }

    val actions: List<Action> = listOf(
        object : Action {
            override val spec = MEASURE_SPEC
            override suspend fun run(caller: Caller, params: JsonObject): ActionResult = measure(caller, params)
        },
        object : Action {
            override val spec = REPORT_SPEC
            override suspend fun run(caller: Caller, params: JsonObject): ActionResult = report(caller, params)
        },
    )

    private class Read(val layers: List<String>, val legs: List<JsonObject>, val beds: List<JsonObject>, val fields: SectionFields, val number: String, val numbers: List<String>)

    // The two layers' features and the section meant; an ActionResult when there is none to work out.
    private suspend fun read(caller: Caller, p: JsonObject): Any {
        val project = workspace.current ?: return ActionResult.Failed("no_project", "no project is open")
        val names = project.layers.associate { it.name to project.target(it.name).store.fields.map { f -> f.name } }
        for (key in listOf("legs", "beds")) p.text(key)?.let { if (it !in names) return ActionResult.Failed(ReportActions.NO_LAYER, "the project has no layer $it") }
        val pairs = names.keys.filter { p.text("legs") == null || it == p.text("legs") }.flatMap { l -> names.keys.filter { p.text("beds") == null || it == p.text("beds") }.map { b -> l to b } }
            .filter { (l, b) -> l != b && sectionFields(names.getValue(l), names.getValue(b)) != null }
        val (legs, beds) = pairs.singleOrNull()
            ?: return ActionResult.Failed(if (pairs.isEmpty()) NO_SECTIONS else AnalysisActions.NOT_PICKED, if (pairs.isEmpty()) "there are no two layers with a section's legs and beds in their fields" else "legs and beds name the two layers: there are several")
        val fields = sectionFields(names.getValue(legs), names.getValue(beds))!!
        // Whatever the layers' filters: a section with a leg hidden would come out wrong, and its number says which rows are its own.
        val (l, b) = listOf(legs, beds).map { name ->
            val read = features.run(caller, buildJsonObject { put("layer", name) })
            if (read !is ActionResult.Done) return read
            Values.features(read.output.jsonObject)
        }
        val numbers = Sections.numbers(l, b, fields)
        if (numbers.isEmpty()) return ActionResult.Failed(NO_SECTIONS, "there is no leg yet")
        val number = (p["section"] as? JsonPrimitive)?.contentOrNull ?: numbers.singleOrNull() ?: return ActionResult.Failed(AnalysisActions.NOT_PICKED, "section is one of ${numbers.joinToString()}")
        if (number !in numbers) return ActionResult.Failed(NO_SECTIONS, "there is no section $number, but ${numbers.joinToString()}")
        return Read(listOf(legs, beds), l, b, fields, number, numbers)
    }

    private suspend fun measure(caller: Caller, p: JsonObject): ActionResult {
        val read = read(caller, p).let { it as? Read ?: return it as ActionResult }
        val (section, problems) = Sections.of(read.number, read.legs, read.beds, read.fields)
        val zh = p.text("language") != "en"
        return ActionResult.Done(
            buildJsonObject {
                put("section", read.number)
                putJsonArray("sections") { read.numbers.forEach { add(it) } }
                if (section != null) {
                    put("direction", Math.round(section.direction * 10) / 10.0)
                    put("thickness", Math.round(Math.abs(section.thickness) * 100) / 100.0)
                    section.upward?.let { put("up_through_the_beds", it) }
                    val report = SectionReport(section, read.number, zh)
                    for ((key, sheet) in listOf("legs" to report.legs(), "beds" to report.beds())) putJsonArray(key) {
                        for (row in sheet.rows) addJsonObject { sheet.head.zip(row).forEach { (name, v) -> put(name, if (v == null) JsonNull else if (v is Number) JsonPrimitive(v) else JsonPrimitive(v.toString())) } }
                    }
                }
                putJsonArray("problems") { problems.forEach { q -> addJsonObject { put("what", q.kind.name.lowercase()); put("name", q.name); q.id?.let { put("fid", it) }; q.next?.let { put("next", it) }; q.value?.let { put("metres", Math.round(it * 100) / 100.0) } } } }
            },
        )
    }

    private suspend fun report(caller: Caller, p: JsonObject): ActionResult {
        val project = workspace.current ?: return ActionResult.Failed("no_project", "no project is open")
        workspace.keptIn(project)?.let { return it }
        val read = read(caller, p).let { it as? Read ?: return it as ActionResult }
        // With some of its rows left out a section would come out wrong: all may leave the team, or none does.
        if (workspace.isOnline(project.name)) {
            val used = Sections.rows(read.number, read.legs, read.beds, read.fields).toList()
            for ((layer, rows) in read.layers.zip(used)) {
                val not = project.notKept(layer)
                if (not == null || rows.any { it in not }) return ActionResult.Failed(AnalysisActions.NOT_KEPT, "some rows of this section may not leave the team")
            }
        }
        val (section, problems) = Sections.of(read.number, read.legs, read.beds, read.fields)
        if (section == null) return ActionResult.Failed(NOT_WORKED_OUT, "the legs cannot be worked out: ${problems.filter(SectionProblem::stops).joinToString { it.name }}")
        val zh = p.text("language") != "en"
        val what = if (zh) "实测剖面" else "Measured section"
        val title = listOf(read.number, what).filter { it.isNotEmpty() }.joinToString(" ")
        val format = p.text("format") ?: "xlsx"
        val report = SectionReport(section, title, zh)
        val lastOnTop = (p["last_on_top"] as? JsonPrimitive)?.booleanOrNull ?: (section.upward != false)
        val (column, left) = section.column(lastOnTop)
        return aside.aside {
            LongWork.check()
            val file = writtenReport(folder, project.name, title, format) { out ->
                if (format == "xlsx") {
                    Xlsx.write(listOf(report.legs(), report.beds()), out, LongWork::check)
                } else {
                    val unfolded = (p["unfolded"] as? JsonPrimitive)?.booleanOrNull ?: section.doubles
                    val figure = SectionFigure.of(section, (p["scale"] as? JsonPrimitive)?.intOrNull ?: SectionFigure.scaleFor(section, unfolded), unfolded, SectionTexts.section(zh), width)
                    val pages = if (column.isEmpty()) emptyList() else {
                        val name = if (zh) "柱状图" else "column"
                        ColumnFigure.of(column, (p["column_scale"] as? JsonPrimitive)?.intOrNull ?: ColumnFigure.scaleFor(column), "$title $name", SectionTexts.column(zh), width, rising = true, look = LongWork::check)
                    }
                    val blocks = report.blocks(figure, pages, hands::picture)
                    if (format == "docx") Docx.write(blocks, out, title, look = LongWork::check) else PdfReport.write(blocks, out, hands.glyphs(), title, look = LongWork::check)
                }
            }
            ActionResult.Done(
                buildJsonObject {
                    put("path", file.path)
                    put("legs", section.legs.size)
                    put("beds", section.layers.size)
                    put("not_in_column", left)
                    put("problems", problems.size)
                },
            )
        }
    }

    companion object {
        const val MEASURE = "section.measure"
        const val REPORT = "section.report"

        /** Failure code: the project has no layers with a section's legs and beds, or no leg is in them. */
        const val NO_SECTIONS = "no_sections"

        /** Failure code: a leg lacks its direction, slope or length, or two have one name. */
        const val NOT_WORKED_OUT = "section_not_worked_out"

        private const val WHICH = """"legs": {"type": "string"}, "beds": {"type": "string"}, "section": {"type": "string"}, "language": {"type": "string", "enum": ["zh", "en"]}"""
        private const val LAYERS = "legs and beds name the two layers, needed only when the project has several; section is the section's number, needed when there are several"

        val MEASURE_SPEC = ActionSpec(
            MEASURE, "Work out a measured section",
            "What the section measured along a traverse comes to, with nothing written: each leg's level distance and rise, each bed's true thickness from its attitude, the leg's azimuth and slope, and their sum, edits not saved included. " +
                "$LAYERS. problems lists what is missing, impossible or odd, with the feature it is in: leg_gap is a leg missing between name and next, and next of a bed left out is the bed its ground is counted as, too thick by that; beds without an attitude go by the nearest bed's",
            Json.parseToJsonElement("""{"type": "object", "additionalProperties": false, "properties": {$WHICH}}""").jsonObject,
            Risk.VIEW, Stability.PREVIEW, inputs = listOf("vector"),
            examples = listOf(Json.parseToJsonElement("""{"section": "P1"}""").jsonObject),
        )

        val REPORT_SPEC = ActionSpec(
            REPORT, "Write a measured section to a file",
            "Writes a measured section to a new file in the export folder: xlsx has the tables of its legs and beds, docx and pdf also the section and its column drawn. $LAYERS. " +
                "scale and column_scale are 1 to so many (the largest that fit a page by default); unfolded draws the section along the traverse rather than on the straight line from start to end; " +
                "last_on_top says whether the last bed walked through is the youngest (by default as the dips say, taking the beds for not overturned)",
            Json.parseToJsonElement(
                """{"type": "object", "additionalProperties": false, "properties": {$WHICH, "format": {"type": "string", "enum": ["xlsx", "docx", "pdf"], "default": "xlsx"}, "scale": {"type": "integer", "minimum": 1},
                    "column_scale": {"type": "integer", "minimum": 1}, "unfolded": {"type": "boolean"}, "last_on_top": {"type": "boolean"}}}""",
            ).jsonObject,
            Risk.SEND, Stability.PREVIEW, inputs = listOf("vector"),
            examples = listOf(Json.parseToJsonElement("""{"section": "P1", "format": "pdf", "language": "zh"}""").jsonObject),
        )

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull?.takeIf { it.isNotEmpty() }
    }
}
