package org.geocrew.storage

import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Aside
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.edit.Attachment
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.geology.Figure
import org.geocrew.core.geology.Values
import org.geocrew.core.project.Attitudes
import org.geocrew.core.project.Degrees
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Numbers
import org.geocrew.core.project.Planes
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.project.Templates
import org.geocrew.core.report.Docx
import org.geocrew.core.report.Glyphs
import org.geocrew.core.report.Notebook
import org.geocrew.core.report.NotebookOptions
import org.geocrew.core.report.NotebookPhoto
import org.geocrew.core.report.NotebookRecord
import org.geocrew.core.report.PdfReport
import org.geocrew.core.report.Picture

/** What a report needs of Android: the shapes of its characters, figures as pictures, and photos made small. */
interface ReportHands {
    /** The phone's own characters. */
    fun glyphs(): Glyphs

    /** [figure] as a picture, for Word, which takes no drawing. */
    fun picture(figure: Figure): Picture

    /** The photo in [file], upright and at most [pixels] along its longer side; null when it cannot be read. */
    fun photo(file: File, pixels: Int): Picture?

    /** The QR code of [text], rows of dark and light squares without a margin; null for a text too long for one. */
    fun code(text: String): List<BooleanArray>?
}

/** Why nothing of [project] may be written to a file now: edits not saved, or a team whose data stays in the app; null for nothing against it. */
internal fun Workspace.keptIn(project: Project): ActionResult.Failed? {
    val modified = editing.layersBeingEdited.filter(editing::isModified)
    if (modified.isNotEmpty()) return ActionResult.Failed("unsaved", "save or discard the edits of ${modified.joinToString()} first")
    if (isOnline(project.name) && !exportable(project.name)) return ActionResult.Failed(Workspace.ONLINE_PROJECT, "this team's data does not leave the app")
    return null
}

/** A value of a field of [type] as it is written down: dates in [zone], yes and no in words; null for none. */
internal fun valueText(v: JsonElement?, type: FieldType, zone: ZoneId, zh: Boolean): String? {
    val text = Values.text(v) ?: return null
    return when (type) {
        FieldType.BOOLEAN -> if (text == "true" || text == "1") (if (zh) "是" else "yes") else if (zh) "否" else "no"
        FieldType.DATETIME -> momentOf(v, FieldType.DATETIME, zone)?.let { (d, t) -> "$d " + "%02d:%02d".format(Locale.ROOT, t!!.hour, t.minute) } ?: text
        FieldType.REAL -> text.toDoubleOrNull()?.let { Numbers.significant(it, 12) } ?: text
        else -> text
    }
}

/** The day a date says, and the time, in [zone], one with a time does. */
internal fun momentOf(v: JsonElement?, type: FieldType, zone: ZoneId): Pair<LocalDate, java.time.LocalTime?>? {
    val text = Values.text(v) ?: return null
    if (type == FieldType.DATE) return runCatching { LocalDate.parse(text.take(10).replace('/', '-')) }.getOrNull()?.let { it to null }
    val at = runCatching { OffsetDateTime.parse(text).atZoneSameInstant(zone).toLocalDateTime() }.getOrNull() ?: runCatching { LocalDateTime.parse(text) }.getOrNull() ?: return null
    return at.toLocalDate() to at.toLocalTime()
}

/** A new file in [folder] named after [project] and [title]. Written under another name first: one cut short, or stopped, never looks finished and is not left behind. */
internal fun writtenReport(folder: File, project: String, title: String, extension: String, write: (OutputStream) -> Unit): File {
    folder.mkdirs()
    val base = "$project-$title".replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").take(60)
    val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
    var out = File(folder, "$base-$stamp.$extension")
    var n = 2
    while (out.exists()) out = File(folder, "$base-$stamp-${n++}.$extension")
    val part = File(folder, ".${out.name}.part")
    try {
        part.outputStream().buffered().use(write)
        LongWork.last()
        check(part.renameTo(out)) { "cannot name the report $out" }
    } finally {
        part.delete()
    }
    return out
}

/**
 * Reports of the open project written to files (ADR 0027): the field
 * notebook. Saved data only, and of an online project what may leave the app
 * (ADR 0018, 0019), as an export. What goes in is read first; the file is then written with the
 * registry's lock let go ([aside]), and that can be stopped ([LongWork]).
 */
class ReportActions(private val workspace: Workspace, private val folder: File, private val hands: ReportHands, private val aside: Aside = Aside.DIRECT, private val zone: () -> ZoneId = ZoneId::systemDefault) {
    val actions: List<Action> = listOf(
        object : Action {
            override val spec = NOTEBOOK_SPEC

            override suspend fun run(caller: Caller, params: JsonObject): ActionResult = notebook(params)
        },
    )

    // What a photo is taken from, read only when its page is written.
    private class Source(val file: File, val taken: Instant?, val azimuth: Double?, val magnetic: Boolean)

    // A record without its photos: how to make it with them once those are to be read.
    private class Read(val day: LocalDate?, val photos: List<Source>, val record: (() -> List<NotebookPhoto>) -> NotebookRecord)

    private fun notebook(p: JsonObject): ActionResult {
        val project = workspace.current ?: return ActionResult.Failed("no_project", "no project is open")
        workspace.keptIn(project)?.let { return it }
        val online = workspace.isOnline(project.name)

        val names = (p.getValue("layers") as JsonArray).map { it.jsonPrimitive.content }.distinct()
        val layers = names.map { n -> project.layers.firstOrNull { it.name == n } ?: return ActionResult.Failed(NO_LAYER, "the project has no layer $n") }
        if (layers.isEmpty()) return ActionResult.Failed(AnalysisActions.NOT_PICKED, "layers names the layers to write down")
        val between = listOf("from", "to").map { key ->
            p.text(key)?.let { runCatching { LocalDate.parse(it) }.getOrNull() ?: return ActionResult.Failed(AnalysisActions.OUT_OF_RANGE, "$key is a date like 2026-12-24") }
        }
        val (from, to) = between
        val across = (p["across"] as? JsonPrimitive)?.intOrNull ?: 2
        if (across !in 0..3) return ActionResult.Failed(AnalysisActions.OUT_OF_RANGE, "across is 0 to 3")
        val zh = p.text("language") != "en"
        val chosen = (p["fields"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toSet()

        // Which of several dates a record is of cannot be told: taken by its photos instead, it would go to a wrong day, or to none.
        for (l in layers) if (p.text("date_field") == null && datesOf(project, l.name).let { (dates, own) -> dates.size > 1 && own == null }) return ActionResult.Failed(DATE_FIELDS, "${l.name} has several fields of dates: date_field says which")
        var filtered = 0L
        var notKept = 0
        val read = try {
            layers.flatMap { layer ->
                // Of an online project's rows only those that may stay after the team (protocol v1 4.9).
                val stays = if (online) project.notKept(layer.name) else emptySet()
                val features = savedOf(project, layer.name)
                filtered += project.count(layer.name) - features.size
                val mine = if (stays == null) emptyList() else features.filter { it.fid !in stays }
                notKept += features.size - mine.size
                records(project, layer, mine, p, chosen, zh)
            }
        } catch (e: BadFilter) {
            return ActionResult.Failed(Workspace.BAD_FILTER, e.message ?: "bad filter")
        }
        // With days asked for, what has no day is left out, and said.
        val undated = read.count { it.day == null }
        val wanted = read.filter { r -> r.day?.let { d -> (from == null || d >= from) && (to == null || d <= to) } ?: (from == null && to == null) }
        if (wanted.isEmpty()) return ActionResult.Failed(if (undated > 0 && (from != null || to != null)) NO_DATES else Workspace.NOTHING_TO_EXPORT, "there is nothing to write down")

        val title = p.text("title")?.trim()?.takeIf { it.isNotEmpty() } ?: if (zh) "野外记录簿" else "Field notebook"
        val pdf = p.text("format") != "docx"
        return aside.aside {
            var missing = 0
            var done = 0
            // The longer side, for some 200 dots to the inch in the place it gets.
            val pixels = when (across) { 1 -> 1340; 2 -> 760; else -> 520 }
            val records = wanted.map { r ->
                r.record {
                    LongWork.at(done++, wanted.size)
                    if (across == 0) emptyList() else r.photos.map { s ->
                        LongWork.check()
                        val picture = if (s.file.isFile) hands.photo(s.file, pixels) else null
                        if (picture == null) missing++
                        NotebookPhoto(picture, s.taken?.atZone(zone())?.toLocalTime(), s.azimuth, s.magnetic)
                    }
                }
            }
            val blocks = Notebook(records, NotebookOptions(across, (p["maps"] as? JsonPrimitive)?.booleanOrNull != false), zh, hands::picture).blocks(title, project.name)
            val file = writtenReport(folder, project.name, title, if (pdf) "pdf" else "docx") { out ->
                if (pdf) PdfReport.write(blocks, out, hands.glyphs(), title, look = LongWork::check) else Docx.write(blocks, out, title, look = LongWork::check)
            }
            ActionResult.Done(
                buildJsonObject {
                    put("path", file.path)
                    put("records", wanted.size)
                    put("photos", wanted.sumOf { it.photos.size })
                    put("photos_missing", missing)
                    if (from != null || to != null) put("undated", undated)
                    if (notKept > 0) put("not_kept", notKept)
                    if (filtered > 0) put("filtered_out", filtered)
                },
            )
        }
    }

    // The saved features its filter shows; a layer that has none is no failure here, where others may.
    private fun savedOf(project: Project, layer: String): List<Feature> {
        LongWork.check()
        return LayerFilters.saved(project, layer)
    }

    // The layer's fields of dates, and which of them it goes by when none is asked for: its only one, or a track's start.
    private fun datesOf(project: Project, layer: String): Pair<List<Field>, Field?> {
        val fields = project.target(layer).store.fields
        val dates = fields.filter { it.type == FieldType.DATE || it.type == FieldType.DATETIME }
        return dates to (dates.singleOrNull() ?: Templates.TRACK.column(Templates.STARTED, fields.map { it.name })?.let { s -> dates.firstOrNull { it.name == s } })
    }

    private fun records(project: Project, layer: Project.Layer, features: List<Feature>, p: JsonObject, chosen: Set<String>?, zh: Boolean): List<Read> {
        val fields = project.target(layer.name).store.fields.filter { it.type != FieldType.OTHER }
        val all = fields.map { it.name }
        val name = Templates.all.firstNotNullOfOrNull { it.column(Templates.NAME, all) }
        val about = Templates.all.firstNotNullOfOrNull { it.column(Templates.DESCRIPTION, all) }
        val (dates, own) = datesOf(project, layer.name)
        // The one asked for where the layer has it.
        val dated = p.text("date_field")?.let { d -> dates.firstOrNull { it.name == d } } ?: own
        val route = p.text("route_field")?.takeIf { it in all }
        val attitude = Attitudes.of(fields.map { it.name to it.type.name.lowercase() })
        val held = project.data { ds -> AttachmentTables.holders(ds, layer.id).associateWith { AttachmentTables.of(ds, layer.id, it) } }
        val degrees = if (layer.srs == null) features.map { it.geometry } else Crs.transform(features.map { it.geometry }, layer.srs, Crs.LONGITUDE_LATITUDE)
        val ats = degrees.map { g -> g?.takeIf(Crs::onEarth)?.takeIf { Shapes.kind(it) == Shapes.POINT }?.let { Shapes.points(it).firstOrNull() } }
        val wheres = wheres(ats, p.text("coordinates") ?: "degrees", zh)
        // The description first, then the rest as the layer has them; what the record says already is not said again.
        val said = setOfNotNull(name, route, dated?.name)
        val written = (listOfNotNull(about) + all.filter { it != about }).filter { it !in said && (chosen == null || it in chosen) }
        return features.mapIndexed { i, f ->
            LongWork.check()
            val photos = held[f.fid].orEmpty()
            val (pictures, others) = photos.partition { it.type.startsWith("image/") }
            val sources = pictures.map { source(project, it) }
            // The field's day and time; without one, when its first photo was taken.
            val (day, time) = dated?.let { momentOf(f.properties[it.name], it.type, zone()) } ?: sources.firstNotNullOfOrNull { it.taken }?.atZone(zone())?.let { it.toLocalDate() to it.toLocalTime() } ?: (null to null)
            val shape = degrees[i]
            Read(day, sources) { read ->
                NotebookRecord(
                    name = name?.let { Values.text(f.properties[it]) } ?: "${layer.name} ${f.fid}",
                    day = day, time = time, route = route?.let { Values.text(f.properties[it]) }, at = ats[i],
                    where = listOfNotNull(wheres[i], height(f.geometry)?.let { if (zh) "高程 $it m" else "height $it m" }).joinToString("  "),
                    lines = shape?.takeIf(Crs::onEarth)?.let { Shapes.lines(it) + Shapes.areas(it).flatten() }.orEmpty(),
                    values = values(f, fields, written, attitude, zh), others = others.size, photoCount = sources.size, read = read,
                )
            }
        }
    }

    // A record's values as they are written: its attitude as one, dates where the phone is, yes and no in words.
    private fun values(f: Feature, fields: List<Field>, written: List<String>, attitude: Pair<String, String>?, zh: Boolean): List<Pair<String, String>> {
        val whole = attitude?.takeIf { (d, a) -> d in written && a in written }
            ?.let { (d, a) -> Planes.of(Values.number(f.properties[d]), Values.number(f.properties[a])) }
        return written.mapNotNull { n ->
            if (whole != null && n == attitude.second) return@mapNotNull null
            if (whole != null && n == attitude.first) {
                val dip = Numbers.significant(whole.dip)
                val way = whole.dipDirection?.let(Numbers::significant)
                return@mapNotNull (if (zh) "产状" else "Attitude") to if (way == null) (if (zh) "水平" else "level") else if (zh) "$way°∠$dip°" else "$way°/$dip°"
            }
            valueText(f.properties[n], fields.first { it.name == n }.type, zone(), zh)?.let { n to it }
        }
    }

    private fun source(project: Project, a: Attachment): Source {
        val meta = a.meta
        fun number(key: String) = (meta?.get(key) as? JsonPrimitive)?.doubleOrNull
        val taken = (meta?.get("taken") as? JsonPrimitive)?.contentOrNull?.let { runCatching { Instant.parse(it) }.getOrNull() }
        return Source(AttachmentFiles.fileOf(project.attachments, a.file, a.type), taken, number("azimuth") ?: number("magneticAzimuth"), number("azimuth") == null)
    }

    // The third number of a point's place, its height; null for none.
    private fun height(g: JsonObject?): String? = (g?.get("coordinates") as? JsonArray)?.takeIf { (g["type"] as? JsonPrimitive)?.contentOrNull == "Point" }
        ?.getOrNull(2)?.let { it as? JsonPrimitive }?.doubleOrNull?.takeIf { it.isFinite() }?.let { Numbers.significant(Math.round(it * 10) / 10.0, 8) }

    // Each place in words: in degrees, in degrees, minutes and seconds, or in metres of its 3-degree zone of CGCS2000 (in degrees outside China's).
    private fun wheres(ats: List<Xy?>, kind: String, zh: Boolean): List<String?> {
        fun degrees(p: Xy) = "%.6f, %.6f".format(Locale.ROOT, p.x, p.y)
        if (kind == "dms") return ats.map { p -> p?.let { "${Degrees.dms(Math.abs(it.x))}${if (it.x < 0) "W" else "E"}  ${Degrees.dms(Math.abs(it.y))}${if (it.y < 0) "S" else "N"}" } }
        if (kind != "metres") return ats.map { p -> p?.let(::degrees) }
        val out = arrayOfNulls<String>(ats.size)
        for ((zone, those) in ats.indices.filter { ats[it] != null }.groupBy { Math.round(ats[it]!!.x / 3).toInt() }) {
            if (zone !in 25..45 || those.any { ats[it]!!.y !in 0.0..60.0 }) {
                for (i in those) out[i] = degrees(ats[i]!!)
                continue
            }
            val xy = Crs.transform(Crs.LONGITUDE_LATITUDE, "EPSG:${4534 + zone - 25}", DoubleArray(those.size * 2) { k -> ats[those[k / 2]]!!.let { if (k % 2 == 0) it.x else it.y } })
            those.forEachIndexed { k, i ->
                val east = "%.1f".format(Locale.ROOT, xy[2 * k])
                val north = "%.1f".format(Locale.ROOT, xy[2 * k + 1])
                out[i] = if (zh) "X（北）$north  Y（东）$east  中央经线 ${zone * 3}°" else "N $north  E $east  central meridian ${zone * 3}°"
            }
        }
        return out.toList()
    }

    companion object {
        const val NOTEBOOK = "report.notebook"

        /** Failure code: a layer has several fields of dates, and none was named. */
        const val DATE_FIELDS = "date_fields"

        /** Failure codes: a layer the project has not; nothing that says which day it is of, with days asked for. */
        const val NO_LAYER = "no_layer"
        const val NO_DATES = "no_dates"

        val NOTEBOOK_SPEC = ActionSpec(
            NOTEBOOK, "Field notebook",
            "Writes the saved features of [layers] down as a field notebook, a new file in the export folder: PDF, or Word with format docx. By day, in it by route and time, each record with its " +
                "name, time, place, values and photos (with the way the camera faced), and a small map for each day. The day and time come from date_field where a layer has it, else from its only date field " +
                "or a track's start, else from when its first photo was taken; a layer with several date fields needs date_field. from and to (dates) keep only the days between them; records with no day are then left out (undated). " +
                "route_field names the field routes are in, fields the fields to write (all by default); across is how many photos stand side by side, 1 the largest, 3 the smallest, 0 none; " +
                "coordinates are degrees, dms (degrees, minutes, seconds) or metres (the 3-degree zone of CGCS2000). Photos not on this phone are counted (photos_missing). " +
                "Only what each layer's filter shows goes (filtered_out counts the rest), and of a team's online project only what may leave the app",
            Json.parseToJsonElement(
                """{"type": "object", "additionalProperties": false, "required": ["layers"], "properties": {
                    "layers": {"type": "array", "items": {"type": "string"}}, "from": {"type": "string"}, "to": {"type": "string"}, "date_field": {"type": "string"}, "route_field": {"type": "string"},
                    "fields": {"type": "array", "items": {"type": "string"}}, "across": {"type": "integer", "default": 2}, "maps": {"type": "boolean", "default": true},
                    "coordinates": {"type": "string", "enum": ["degrees", "dms", "metres"], "default": "degrees"}, "format": {"type": "string", "enum": ["pdf", "docx"], "default": "pdf"},
                    "title": {"type": "string"}, "language": {"type": "string", "enum": ["zh", "en"]}}}""",
            ).jsonObject,
            // It hands data out of the project, as an export does.
            Risk.SEND, Stability.PREVIEW, inputs = listOf("vector"),
            examples = listOf(Json.parseToJsonElement("""{"layers": ["野外点"], "from": "2026-12-20", "to": "2026-12-24", "format": "docx", "language": "zh"}""").jsonObject),
        )

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull?.takeIf { it.isNotEmpty() }
    }
}
