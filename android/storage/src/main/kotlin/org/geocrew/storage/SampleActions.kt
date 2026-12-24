package org.geocrew.storage

import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Aside
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.geology.NumberOrder
import org.geocrew.core.geology.Values
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Templates
import org.geocrew.core.report.Docx
import org.geocrew.core.report.LabelSheet
import org.geocrew.core.report.PdfReport
import org.geocrew.core.report.SampleForm
import org.geocrew.core.report.SampleLabel
import org.geocrew.core.report.SampleLabels
import org.geocrew.core.report.Xlsx

/**
 * Samples (ADR 0027): labels for them with QR codes, the form that goes with
 * them to the laboratory, and the one a label is of. A label's code holds
 * the sample's number and nothing else: anyone's scanner reads it, a
 * laboratory's too. Files hold saved data only, and of an online project what may leave the app.
 */
class SampleActions(private val workspace: Workspace, private val folder: File, private val hands: ReportHands, private val aside: Aside = Aside.DIRECT, private val zone: () -> ZoneId = ZoneId::systemDefault) {
    val actions: List<Action> = listOf(LABELS_SPEC to ::labels, FORM_SPEC to ::form, FIND_SPEC to ::find).map { (about, does) ->
        object : Action {
            override val spec = about

            override suspend fun run(caller: Caller, params: JsonObject): ActionResult = does(params)
        }
    }

    private class Taken(val layer: String, val fields: List<Field>, val number: String, val samples: List<Pair<String?, Feature>>, val notKept: Int, val filtered: Long)

    // The samples asked for, in the order of their numbers, those without one last.
    private fun taken(project: Project, p: JsonObject): Any {
        workspace.keptIn(project)?.let { return it }
        val name = p.getValue("layer").jsonPrimitive.content
        val layer = project.layers.firstOrNull { it.name == name } ?: return ActionResult.Failed(ReportActions.NO_LAYER, "the project has no layer $name")
        val fields = project.target(name).store.fields.filter { it.type != FieldType.OTHER }
        val number = p.text("number") ?: numberField(fields.map { it.name }) ?: return ActionResult.Failed(AnalysisActions.NOT_PICKED, "number names the field the samples' numbers are in")
        val chosen = fields(p)
        (chosen.orEmpty() + number).firstOrNull { f -> fields.none { it.name == f } }?.let { return ActionResult.Failed(AnalysisActions.NO_FIELD, "$name has no field $it") }
        val only = (p["fids"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.longOrNull }?.toSet()
        val features = try {
            LayerFilters.saved(project, name).filter { only == null || it.fid in only }
        } catch (e: BadFilter) {
            return ActionResult.Failed(Workspace.BAD_FILTER, e.message ?: "bad filter")
        }
        // Of an online project's rows only those that may stay after the team (protocol v1 4.9).
        val stays = if (workspace.isOnline(project.name)) project.notKept(layer.name) else emptySet()
        val mine = if (stays == null) emptyList() else features.filter { it.fid !in stays }
        val numbered = mine.map { Values.text(it.properties[number]) to it }.sortedWith(compareBy(nullsLast(NumberOrder)) { it.first })
        return Taken(name, fields, number, numbered, features.size - mine.size, if (only == null) project.count(name) - features.size else 0)
    }

    private fun fields(p: JsonObject): List<String>? = (p["fields"] as? JsonArray)?.map { it.jsonPrimitive.content }?.distinct()

    // Numbers more than one sample has: their labels cannot be told apart.
    private fun repeated(taken: Taken): List<String> = taken.samples.mapNotNull { it.first }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.toList()

    private fun done(taken: Taken, path: String, count: Int): ActionResult = ActionResult.Done(
        buildJsonObject {
            put("path", path)
            put("samples", count)
            put("no_number", taken.samples.count { it.first == null })
            putJsonArray("repeated") { repeated(taken).forEach { add(it) } }
            if (taken.notKept > 0) put("not_kept", taken.notKept)
            if (taken.filtered > 0) put("filtered_out", taken.filtered)
        },
    )

    private fun labels(p: JsonObject): ActionResult {
        val project = workspace.current ?: return ActionResult.Failed("no_project", "no project is open")
        val sheet = LabelSheet.of((p["per_page"] as? JsonPrimitive)?.intOrNull ?: 24) ?: return ActionResult.Failed(AnalysisActions.OUT_OF_RANGE, "per_page is 10, 24 or 40")
        val skip = (p["skip"] as? JsonPrimitive)?.intOrNull ?: 0
        if (skip !in 0 until sheet.count) return ActionResult.Failed(AnalysisActions.OUT_OF_RANGE, "skip is 0 to ${sheet.count - 1}")
        val taken = taken(project, p).let { it as? Taken ?: return it as ActionResult }
        val numbered = taken.samples.filter { it.first != null }
        if (numbered.isEmpty()) return ActionResult.Failed(if (taken.samples.isEmpty()) Workspace.NOTHING_TO_EXPORT else NO_NUMBERS, "no sample has a number for its label")
        val zh = p.text("language") != "en"
        val shown = (fields(p) ?: listOf(Templates.SAMPLE_KIND, Templates.SAMPLED, Templates.DEPTH).mapNotNull { k -> Templates.SAMPLE.column(k, taken.fields.map { it.name }) }).filter { it != taken.number }
        val types = taken.fields.associate { it.name to it.type }
        return aside.aside {
            val labels = numbered.map { (n, f) ->
                LongWork.check()
                // A bare number means nothing on a label: what it is stands before it.
                val lines = shown.mapNotNull { s -> valueText(f.properties[s], types.getValue(s), zone(), zh)?.let { if (types.getValue(s) in NUMBERS) "$s $it" else it } }
                SampleLabel(n!!, lines, hands.code(n), project.name)
            }
            val title = if (zh) "样品标签" else "Sample labels"
            val file = writtenReport(folder, project.name, title, "pdf") { out -> SampleLabels.write(labels, sheet, skip, out, hands.glyphs(), title) { LongWork.check() } }
            done(taken, file.path, labels.size)
        }
    }

    private fun form(p: JsonObject): ActionResult {
        val project = workspace.current ?: return ActionResult.Failed("no_project", "no project is open")
        val taken = taken(project, p).let { it as? Taken ?: return it as ActionResult }
        if (taken.samples.isEmpty()) return ActionResult.Failed(Workspace.NOTHING_TO_EXPORT, "${taken.layer} has no samples to send")
        val zh = p.text("language") != "en"
        val shown = (fields(p) ?: taken.fields.map { it.name }).filter { it != taken.number }
        val types = taken.fields.associate { it.name to it.type }
        val title = p.text("title")?.trim()?.takeIf { it.isNotEmpty() } ?: if (zh) "送样单" else "Samples sent"
        val about = listOf(
            (if (zh) "工程" else "Project") to project.name, (if (zh) "样品数" else "Samples") to taken.samples.size.toString(),
            (if (zh) "送样单位" else "Sent by") to p.text("sender").orEmpty(), (if (zh) "送样人" else "Name") to p.text("person").orEmpty(),
            (if (zh) "联系电话" else "Phone") to p.text("phone").orEmpty(), (if (zh) "送样日期" else "Date") to (p.text("date") ?: LocalDate.now(zone()).toString()),
            (if (zh) "收样单位" else "Laboratory") to p.text("laboratory").orEmpty(),
        )
        return aside.aside {
            val rows = taken.samples.map { (n, f) ->
                LongWork.check()
                listOf<Any?>(n) + shown.map { s -> f.properties[s].let { v -> if (types.getValue(s) in NUMBERS) Values.number(v) ?: Values.text(v) else valueText(v, types.getValue(s), zone(), zh) } }
            }
            val form = SampleForm(title, about, listOf(taken.number) + shown, rows.map { r -> r.map { if (it is Double && it % 1 == 0.0 && Math.abs(it) < 1e15) it.toLong() else it } }, zh)
            val format = p.text("format") ?: "xlsx"
            val file = writtenReport(folder, project.name, title, format) { out ->
                when (format) {
                    "xlsx" -> Xlsx.write(form.sheet(), out, LongWork::check)
                    "docx" -> Docx.write(form.blocks(), out, title, look = LongWork::check)
                    else -> PdfReport.write(form.blocks(), out, hands.glyphs(), title, look = LongWork::check)
                }
            }
            done(taken, file.path, taken.samples.size)
        }
    }

    // Reads what is there now, edits not saved included: a sample just taken is found too.
    private fun find(p: JsonObject): ActionResult {
        val project = workspace.current ?: return ActionResult.Failed("no_project", "no project is open")
        val wanted = p.getValue("number").jsonPrimitive.content.trim()
        if (wanted.isEmpty()) return ActionResult.Failed(AnalysisActions.NOT_PICKED, "number is the sample's number")
        return ActionResult.Done(
            buildJsonObject {
                put("number", wanted)
                putJsonArray("found") {
                    for (layer in project.layers) {
                        val store = project.target(layer.name).store
                        val number = numberField(store.fields.map { it.name }) ?: continue
                        val features = workspace.editing.features(layer.name) ?: store.features()
                        for (f in features) if (Values.text(f.properties[number]).equals(wanted, ignoreCase = true)) addJsonObject { put("layer", layer.name); put("fid", f.fid) }
                    }
                }
            },
        )
    }

    companion object {
        const val LABELS = "sample.labels"
        const val FORM = "sample.form"
        const val FIND = "sample.find"

        /** Failure code: none of the samples has a number, and a label is nothing without one. */
        const val NO_NUMBERS = "no_numbers"

        private val NUMBERS = setOf(FieldType.REAL, FieldType.INTEGER)

        /** The field a layer's samples have their numbers in: the sample template's, else what names its features; null for none. */
        fun numberField(names: List<String>): String? = Templates.SAMPLE.column(Templates.NAME, names) ?: Templates.all.firstNotNullOfOrNull { it.column(Templates.NAME, names) }

        private val WHICH = """"layer": {"type": "string"}, "number": {"type": "string"}, "fids": {"type": "array", "items": {"type": "integer"}}, "fields": {"type": "array", "items": {"type": "string"}}, "language": {"type": "string", "enum": ["zh", "en"]}"""

        val LABELS_SPEC = ActionSpec(
            LABELS, "Sample labels",
            "Writes labels for the saved features of [layer] its filter shows (only fids when given), a new PDF in the export folder: each the sample's number, taken from the field number (the layer's naming field by default), " +
                "large, with a QR code of it, and the values of fields under it. per_page is 10, 24 or 40 to an A4 page, skip how many places at the start of the first page are used already. " +
                "Those without a number get none (no_number); numbers several have are listed (repeated)",
            Json.parseToJsonElement("""{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {$WHICH, "per_page": {"type": "integer", "default": 24}, "skip": {"type": "integer", "default": 0}}}""").jsonObject,
            Risk.SEND, Stability.PREVIEW, inputs = listOf("vector"),
            examples = listOf(Json.parseToJsonElement("""{"layer": "样品", "per_page": 24, "language": "zh"}""").jsonObject),
        )

        val FORM_SPEC = ActionSpec(
            FORM, "Form for the laboratory",
            "Writes the form that goes with samples to a laboratory, a new file in the export folder: Excel, or Word or PDF by format. A row for each saved feature of [layer] its filter shows (only fids when given), " +
                "with its number and fields (all by default). sender, person, phone, laboratory and date fill in its head, left blank to write by hand unless given (date: today)",
            Json.parseToJsonElement(
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {$WHICH, "format": {"type": "string", "enum": ["xlsx", "docx", "pdf"], "default": "xlsx"}, "title": {"type": "string"},
                    "sender": {"type": "string"}, "person": {"type": "string"}, "phone": {"type": "string"}, "laboratory": {"type": "string"}, "date": {"type": "string"}}}""",
            ).jsonObject,
            Risk.SEND, Stability.PREVIEW, inputs = listOf("vector"),
            examples = listOf(Json.parseToJsonElement("""{"layer": "样品", "fields": ["样品类型", "测试项目"], "format": "docx", "language": "zh"}""").jsonObject),
        )

        val FIND_SPEC = ActionSpec(
            FIND, "Find a sample",
            "The features of the open project whose number, the field that names their layer's features, is number, upper and lower case the same: their layers and fids, edits not saved included",
            Json.parseToJsonElement("""{"type": "object", "additionalProperties": false, "required": ["number"], "properties": {"number": {"type": "string"}}}""").jsonObject,
            Risk.VIEW, Stability.PREVIEW,
            examples = listOf(Json.parseToJsonElement("""{"number": "YP001"}""").jsonObject),
        )

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull?.takeIf { it.isNotEmpty() }
    }
}
