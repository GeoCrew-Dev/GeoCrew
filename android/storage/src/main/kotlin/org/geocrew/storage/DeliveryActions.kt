package org.geocrew.storage

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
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
import org.geocrew.core.geology.Values
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Shapes
import org.geocrew.core.report.Block
import org.geocrew.core.report.Docx
import org.geocrew.core.report.PdfReport

/**
 * The check before a project is handed over ([DeliveryCheck]), and all of it
 * packed in one zip: the GeoPackage, a map as PDF made by the app, the field
 * notebook, the photos named after their points, and a list of what is in it
 * and of what was still wrong. Saved data only, and of an online project what may
 * leave the app (ADR 0018, 0019).
 */
class DeliveryActions(private val workspace: Workspace, private val root: File, private val hands: ReportHands, private val aside: Aside = Aside.DIRECT, private val zone: () -> ZoneId = ZoneId::systemDefault) {
    private val exports = File(root, Projects.EXPORTS)

    val actions: List<Action> = listOf(
        object : Action {
            override val spec = CHECK_SPEC
            override suspend fun run(caller: Caller, params: JsonObject): ActionResult = checked(params).let { (found, why) -> why ?: ActionResult.Done(told(found!!, (params["limit"] as? JsonPrimitive)?.intOrNull ?: 100)) }
        },
        object : Action {
            override val spec = PACK_SPEC
            override suspend fun run(caller: Caller, params: JsonObject): ActionResult = pack(caller, params)
        },
    )

    private fun layersOf(project: Project, p: JsonObject): List<Project.Layer> {
        val asked = (p["layers"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet()
        return project.layers.filter { if (asked == null) it.name != p.text("area") else it.name in asked }
    }

    // What the check finds, or why it cannot be made.
    private fun checked(p: JsonObject): Pair<Findings?, ActionResult.Failed?> {
        fun no(code: String, message: String) = null to ActionResult.Failed(code, message)
        val project = workspace.current ?: return no("no_project", "no project is open")
        for (name in listOfNotNull(p.text("area")) + (p["layers"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }) {
            if (project.layers.none { it.name == name }) return no(ReportActions.NO_LAYER, "the project has no layer $name")
        }
        // What was just put right would still be found wrong.
        val edited = workspace.editing.layersBeingEdited.filter(workspace.editing::isModified)
        if (edited.isNotEmpty()) return no("unsaved", "save or discard the edits of ${edited.joinToString()} first")
        val kinds = (p["kinds"] as? JsonArray)?.mapNotNull { Wrong.of((it as? JsonPrimitive)?.contentOrNull.orEmpty()) }?.toSet() ?: Wrong.entries.toSet()
        val least = (p["least"] as? JsonPrimitive)?.doubleOrNull ?: 1.0
        if (!(least >= 0 && least.isFinite())) return no(AnalysisActions.OUT_OF_RANGE, "least is 0 or more square metres")
        val area = p.text("area")?.let { a -> project.layers.first { it.name == a } }
        return try {
            DeliveryCheck(project, layersOf(project, p), area, kinds, p.text("name_field"), p.text("description_field"), least).run() to null
        } catch (e: NotAreas) {
            no(AnalysisActions.NOT_AREAS, e.message ?: "no areas")
        } catch (e: NoCrs) {
            no(AnalysisActions.NO_CRS, e.message ?: "no CRS")
        }
    }

    // The first [limit] of each kind; how many there are in all is said by kind.
    private fun told(f: Findings, limit: Int): JsonObject = buildJsonObject {
        putJsonObject("counts") { for ((what, all) in f.found.groupBy { it.what }) put(what.id, all.size) }
        putJsonObject("features") { for ((layer, n) in f.features) put(layer, n) }
        putJsonArray("problems") {
            for (of in f.found.groupBy { it.what }.values) for (x in of.take(limit)) addJsonObject {
                put("what", x.what.id)
                put("layer", x.layer)
                x.fid?.let { put("fid", it) }
                x.name?.let { put("name", it) }
                x.other?.let { put("other", it) }
                x.otherName?.let { put("other_name", it) }
                x.size?.let { put("size", if (it < 100) Math.round(it * 10) / 10.0 else Math.round(it).toDouble()) }
                x.box?.let { b -> putJsonArray("bounds") { b.forEach { add(it) } } }
            }
        }
        if (f.notLooked.isNotEmpty()) putJsonArray("not_looked") { for (n in f.notLooked) addJsonObject { put("what", n.what.id); put("layer", n.layer); put("why", n.why) } }
    }

    // Of an online project, only what is found of features that may leave the team: the list goes with the package.
    private fun kept(project: Project, f: Findings): Findings {
        val not = f.features.keys.associateWith { project.notKept(it) }
        return Findings(
            f.found.filter { x -> not[x.layer]?.let { n -> if (x.fid == null) n.isEmpty() else x.fid !in n && x.other !in n } ?: false },
            f.notLooked, f.features.mapValues { (layer, n) -> not[layer]?.let { maxOf(0, n - it.size) } ?: 0 },
        )
    }

    // A photo of a point, or a sound or film: where it is, and what it is called in the package.
    private class Named(val file: File, val path: String, val layer: String, val point: String, val taken: Instant?, val azimuth: Double?, val at: Shapes.Xy?)

    private suspend fun pack(caller: Caller, p: JsonObject): ActionResult {
        val project = workspace.current ?: return ActionResult.Failed("no_project", "no project is open")
        workspace.keptIn(project)?.let { return it }
        val map = p.text("map")?.let(::File)
        if (map != null && (!map.isFile || (caller != Caller.USER && !map.canonicalPath.startsWith(root.canonicalPath + File.separator)))) return ActionResult.Failed("not_found", "there is no file $map in the GeoCrew folder")
        val zh = p.text("language") != "en"
        val word = p.text("format") == "docx"
        val (all, why) = checked(p)
        val found = (all ?: return why!!).let { if (workspace.isOnline(project.name)) kept(project, it) else it }
        // The work area goes along with what was looked at against it; a layer nobody asked for does not.
        val layers = layersOf(project, p).let { l -> l + project.layers.filter { it.name == p.text("area") && it !in l } }
        if (layers.isEmpty()) return ActionResult.Failed(Workspace.NOTHING_TO_EXPORT, "the project has no layers to hand over")

        var gone = 0
        val photos = if ((p["photos"] as? JsonPrimitive)?.booleanOrNull == false) emptyList() else named(project, layers, p.text("name_field"), zh) { gone++ }
        val need = photos.sumOf { it.file.length() } + project.file.length() * 3 + (map?.length() ?: 0)
        exports.mkdirs()
        if (exports.usableSpace in 1 until need) return ActionResult.Failed(NO_SPACE, "the package needs some ${need / 1_000_000} MB")

        val work = workspace.workplace(project)
        work.mkdirs()
        try {
            // A project online goes without what may not leave the team, as an export of it does.
            val data = workspace.handedOut(project, layers.mapTo(HashSet()) { it.name }) { Exports(work).export(it, ExportFormat.GPKG) }
            var noBook: String? = null
            var hidden = 0
            val book = if ((p["notebook"] as? JsonPrimitive)?.booleanOrNull == false) null else {
                val points = layers.filter { "POINT" in it.geometry?.uppercase().orEmpty() }.ifEmpty { layers }
                val params = buildJsonObject {
                    putJsonArray("layers") { points.forEach { add(it.name) } }
                    put("format", if (word) "docx" else "pdf")
                    p.text("date_field")?.let { put("date_field", it) }
                    put("language", if (zh) "zh" else "en")
                }
                when (val made = ReportActions(workspace, work, hands, aside, zone).actions.first().run(caller, params)) {
                    is ActionResult.Done -> made.output.jsonObject.let { o -> hidden = (o["filtered_out"] as? JsonPrimitive)?.intOrNull ?: 0; File(o.getValue("path").let { (it as JsonPrimitive).content }) }
                    is ActionResult.Failed -> null.also { noBook = made.code }
                }
            }
            val total = layers.associate { it.name to Triple(it.geometry, it.srs, found.features[it.name] ?: 0) }
            return aside.aside {
                val title = if (zh) "交付" else "Delivery"
                val file = writtenReport(exports, project.name, title, "zip") { out ->
                    ZipOutputStream(out).use { zip ->
                        val inside = ArrayList<Pair<String, String>>()
                        fun put(name: String, from: File, about: String?) {
                            zip.entry(name) { o -> from.inputStream().use { it.copyTo(o) } }
                            if (about != null) inside += name to about
                        }
                        val plain = project.name.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_")
                        put("$plain.gpkg", data, if (zh) "下面列的图层，QGIS、ArcGIS 直接打开" else "the layers listed below, for QGIS and ArcGIS")
                        map?.let { put(if (zh) "地图.pdf" else "Map.pdf", it, if (zh) "地图" else "the map") }
                        book?.let { put((if (zh) "野外记录簿." else "Field notebook.") + it.extension, it, if (zh) "每个点的记录和照片" else "each point's record and photos") }
                        photos.forEachIndexed { i, n ->
                            LongWork.at(i, photos.size)
                            zip.asItIs(n.path, n.file)
                        }
                        if (photos.isNotEmpty()) {
                            val folder = photos.first().path.substringBefore('/')
                            inside += "$folder/" to if (zh) "${photos.size} 个，按点名命名" else "${photos.size}, named after their points"
                            zip.entry("$folder/${if (zh) "照片清单" else "Photos"}.csv") { o -> o.write(listed(photos, zh).toByteArray()) }
                        }
                        val blocks = list(project.name, zh, inside, total, found, gone, noBook != null)
                        zip.entry((if (zh) "清单." else "Contents.") + if (word) "docx" else "pdf") { o ->
                            // Written whole first: a report closes what it writes to, and the zip goes on.
                            val whole = ByteArrayOutputStream()
                            val head = if (zh) "清单" else "Contents"
                            if (word) Docx.write(blocks, whole, head, look = LongWork::check) else PdfReport.write(blocks, whole, hands.glyphs(), head, look = LongWork::check)
                            whole.writeTo(o)
                        }
                    }
                }
                ActionResult.Done(
                    buildJsonObject {
                        put("path", file.path)
                        put("size", file.length())
                        put("photos", photos.size)
                        put("photos_missing", gone)
                        put("problems", found.found.size)
                        put("map", map != null)
                        put("notebook", book != null)
                        noBook?.let { put("no_notebook", it) }
                        if (hidden > 0) put("filtered_out", hidden)
                    },
                )
            }
        } finally {
            work.deleteRecursively()
        }
    }

    private fun ZipOutputStream.entry(name: String, write: (OutputStream) -> Unit) {
        LongWork.check()
        putNextEntry(ZipEntry(name))
        write(this)
        closeEntry()
    }

    // Pictures are packed as they are: they would hardly get smaller. Not by a level of its own for them (setLevel), which breaks the zip on Android 12.
    private fun ZipOutputStream.asItIs(name: String, file: File) {
        LongWork.check()
        val sum = CRC32()
        val part = ByteArray(1 shl 16)
        file.inputStream().use { from -> while (true) { val n = from.read(part); if (n < 0) break; sum.update(part, 0, n) } }
        putNextEntry(ZipEntry(name).apply { method = ZipEntry.STORED; size = file.length(); compressedSize = size; crc = sum.value })
        file.inputStream().use { it.copyTo(this) }
        closeEntry()
    }

    // The photos, sounds and films of [layers], each called after its feature ("D001-1.jpg"); [missing] is told of each that is not here.
    private fun named(project: Project, layers: List<Project.Layer>, nameField: String?, zh: Boolean, missing: () -> Unit): List<Named> {
        val online = workspace.isOnline(project.name)
        val taken = HashMap<String, Int>()
        val folder = if (zh) "照片" else "Photos"
        val all = ArrayList<Named>()
        val with = layers.associateWith { l -> project.data { ds -> AttachmentTables.holders(ds, l.id).associateWith { AttachmentTables.of(ds, l.id, it) } } }.filterValues { it.isNotEmpty() }
        for ((layer, held) in with) {
            val stays = if (online) project.notKept(layer.name) else emptySet()
            if (stays == null) continue
            val store = project.target(layer.name).store
            val called = DeliveryCheck.nameOf(store.fields.map { it.name }, nameField)
            val features = store.packed().filter { it.fid in held && it.fid !in stays }
            val placed = if (layer.srs == null) features.map { null } else Crs.transform(features.map { it.geometry }, layer.srs, Crs.LONGITUDE_LATITUDE)
            features.forEachIndexed { i, f ->
                LongWork.check()
                val name = called?.let { Values.text(f.properties[it]) } ?: "${layer.name} ${f.fid}"
                // A name is a file's here: no signs a computer refuses, nor a dot or a blank at its ends.
                val base = (if (with.size > 1) "$folder/${plain(layer.name)}/" else "$folder/") + plain(name)
                for (a in held.getValue(f.fid)) {
                    if (listOf("image/", "video/", "audio/").none { a.type.startsWith(it) }) continue
                    val file = AttachmentFiles.fileOf(project.attachments, a.file, a.type)
                    if (!file.isFile) {
                        missing()
                        continue
                    }
                    val n = taken.merge(base.lowercase(), 1, Int::plus)
                    val meta = a.meta
                    val end = file.extension.ifEmpty { a.name.substringAfterLast('.', "").take(5) }
                    all += Named(
                        file, "$base-$n" + if (end.isEmpty()) "" else ".$end", layer.name, name,
                        (meta?.get("taken") as? JsonPrimitive)?.contentOrNull?.let { runCatching { Instant.parse(it) }.getOrNull() },
                        (meta?.get("azimuth") as? JsonPrimitive)?.doubleOrNull, placed[i]?.takeIf { Shapes.kind(it) == Shapes.POINT }?.let { Shapes.points(it).firstOrNull() },
                    )
                }
            }
        }
        return all
    }

    private fun plain(name: String) = name.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").trim(' ', '.').take(60).ifEmpty { "_" }

    // Which photo is of which point, for a spreadsheet: with the mark by which Excel reads UTF-8.
    private fun listed(photos: List<Named>, zh: Boolean): String {
        val clock = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        fun row(cells: List<String>) = cells.joinToString(",") { c -> if (c.any { it in ",\"\r\n" }) "\"${c.replace("\"", "\"\"")}\"" else c } + "\r\n"
        val head = if (zh) listOf("文件", "图层", "点名", "拍摄时间", "朝向", "经度", "纬度") else listOf("file", "layer", "point", "taken", "azimuth", "longitude", "latitude")
        return "\uFEFF" + row(head) + photos.joinToString("") { n ->
            row(listOf(n.path.substringAfter('/'), n.layer, n.point, n.taken?.atZone(zone())?.format(clock).orEmpty(), n.azimuth?.let { "%.0f".format(Locale.ROOT, it) }.orEmpty()) + listOf(n.at?.x, n.at?.y).map { c -> c?.let { "%.7f".format(Locale.ROOT, it) }.orEmpty() })
        }
    }

    private fun list(project: String, zh: Boolean, inside: List<Pair<String, String>>, layers: Map<String, Triple<String?, String?, Int>>, f: Findings, gone: Int, noBook: Boolean): Sequence<Block> = sequence {
        fun say(chinese: String, english: String) = if (zh) chinese else english
        yield(Block.Heading(1, say("交付清单", "Contents of the delivery")))
        yield(Block.Paragraph(project, say("工程：", "Project: ")))
        yield(Block.Paragraph(LocalDate.now(zone()).toString(), say("日期：", "Date: ")))
        yield(Block.Heading(2, say("包里有什么", "What is in it")))
        yield(Block.Table(listOf(0.5, 0.5), listOf(say("文件", "File"), say("内容", "What it is")), inside.map { (a, b) -> listOf(a, b) }))
        if (gone > 0) yield(Block.Paragraph(say("有 $gone 个照片或录音不在做这份包的手机上，没有放进来。", "$gone photos or recordings were not on the phone that made this, and are not in it."), small = true))
        if (noBook) yield(Block.Paragraph(say("野外记录簿没有做成，没有放进来。", "The field notebook could not be made, and is not in it."), small = true))
        yield(Block.Heading(2, say("图层", "Layers")))
        yield(Block.Table(listOf(0.4, 0.2, 0.15, 0.25), listOf(say("图层", "Layer"), say("类型", "Kind"), say("要素数", "Features"), say("坐标系", "CRS")), layers.map { (n, l) -> listOf(n, kind(l.first, zh), l.third.toString(), l.second.orEmpty()) }))
        yield(Block.Heading(2, say("交付前检查", "Check before handing over")))
        if (f.found.isEmpty()) yield(Block.Paragraph(say("检查过的项目没有发现问题。", "Nothing wrong was found in what was looked at.")))
        for ((what, all) in f.found.groupBy { it.what }) {
            yield(Block.Heading(3, "${DeliveryTexts.title(what, zh)} (${all.size})"))
            yield(Block.Table(listOf(0.3, 0.7), emptyList(), all.take(MOST_LISTED).map { listOf(it.layer, DeliveryTexts.line(it, zh)) }))
            if (all.size > MOST_LISTED) yield(Block.Paragraph(say("还有 ${all.size - MOST_LISTED} 处没有列出。", "${all.size - MOST_LISTED} more are not listed."), small = true))
        }
        for (n in f.notLooked) yield(Block.Paragraph(DeliveryTexts.notLooked(n, zh), small = true))
    }

    private fun kind(geometry: String?, zh: Boolean): String = geometry?.uppercase().orEmpty().let {
        when { "POINT" in it -> if (zh) "点" else "points"; "LINE" in it -> if (zh) "线" else "lines"; "POLYGON" in it -> if (zh) "面" else "areas"; else -> if (zh) "混合" else "mixed" }
    }

    companion object {
        const val CHECK = "delivery.check"
        const val PACK = "delivery.pack"

        /** Failure code: the phone has no room for the package. */
        const val NO_SPACE = "no_space"

        private const val MOST_LISTED = 300

        private const val WHAT = """"layers": {"type": "array", "items": {"type": "string"}}, "area": {"type": "string"},
                    "kinds": {"type": "array", "items": {"type": "string", "enum": ["no_shape", "no_name", "same_name", "no_description", "no_photo", "photo_elsewhere", "outside", "overlap", "gap"]}},
                    "name_field": {"type": "string"}, "description_field": {"type": "string"}, "least": {"type": "number", "minimum": 0, "default": 1}"""
        private const val HOW = "layers are those looked at, all by default; area is a layer of areas everything should lie in; name_field and description_field are the fields of names and descriptions where a layer calls them otherwise than " +
            "the app does; least is the smallest overlap or gap told, in square metres"

        val CHECK_SPEC = ActionSpec(
            CHECK, "Check a project before handing it over",
            "Looks through the project's saved features, those a filter hides too, for what is missing or wrong, and changes nothing: features with no shape, points with no name, the name of another or no photo, " +
                "features with no description, photos that are not on this phone, features reaching out of the work area, areas that lie over each other and gaps between them. $HOW. " +
                "Problems are listed up to limit of each kind (counts has them all), with the feature, and with size: metres outside, square metres of an overlap or a gap, or photos not here. " +
                "A gap may be meant: ground left out on purpose looks the same. not_looked says what could not be looked at, and why",
            Json.parseToJsonElement("""{"type": "object", "additionalProperties": false, "properties": {$WHAT, "limit": {"type": "integer", "minimum": 1, "maximum": 500, "default": 100}}}""").jsonObject,
            Risk.VIEW, Stability.PREVIEW, inputs = listOf("vector"),
            examples = listOf(Json.parseToJsonElement("""{"area": "工作区"}""").jsonObject),
        )

        val PACK_SPEC = ActionSpec(
            PACK, "Pack a project to hand over",
            "Makes one zip in the export folder: a GeoPackage of layers and area (all layers by default, and nothing of the others), the field notebook, photos and recordings named after their points (D001-1.jpg) with a list of them, a map when the path of a PDF of it is given, " +
                "and a list of contents with what the check still finds. $HOW. A layer with several fields of dates needs date_field, or the notebook is left out (no_notebook says why). " +
                "Of a team's online project only what may leave the app",
            Json.parseToJsonElement(
                """{"type": "object", "additionalProperties": false, "properties": {$WHAT, "map": {"type": "string"}, "notebook": {"type": "boolean", "default": true}, "photos": {"type": "boolean", "default": true},
                    "date_field": {"type": "string"}, "format": {"type": "string", "enum": ["pdf", "docx"], "default": "pdf"}, "language": {"type": "string", "enum": ["zh", "en"]}}}""",
            ).jsonObject,
            Risk.SEND, Stability.PREVIEW, inputs = listOf("vector"),
            examples = listOf(Json.parseToJsonElement("""{"area": "工作区", "format": "docx", "language": "zh"}""").jsonObject),
        )

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull?.takeIf { it.isNotEmpty() }
    }
}

/** What a check found, in words: for the page and for the list in the package. */
object DeliveryTexts {
    fun title(what: Wrong, zh: Boolean): String = when (what) {
        Wrong.NO_SHAPE -> if (zh) "没有位置" else "No position"
        Wrong.NO_NAME -> if (zh) "没有点名" else "No name"
        Wrong.SAME_NAME -> if (zh) "点名重复" else "Name used twice"
        Wrong.NO_DESCRIPTION -> if (zh) "没有描述" else "No description"
        Wrong.NO_PHOTO -> if (zh) "没有照片" else "No photo"
        Wrong.PHOTO_ELSEWHERE -> if (zh) "照片不在这台手机上" else "Photos not on this phone"
        Wrong.OUTSIDE -> if (zh) "跑出工作范围" else "Outside the work area"
        Wrong.OVERLAP -> if (zh) "面有重叠" else "Areas over each other"
        Wrong.GAP -> if (zh) "面之间有缝" else "Gaps between areas"
    }

    private fun called(name: String?, fid: Long?, zh: Boolean) = name ?: if (zh) "第 $fid 号要素" else "feature $fid"

    /** One finding: which feature, and what of it. */
    fun line(f: Finding, zh: Boolean): String {
        val name = called(f.name, f.fid, zh)
        val other = called(f.otherName, f.other, zh)
        return when (f.what) {
            Wrong.SAME_NAME -> if (zh) "$name（第 ${f.fid} 号和第 ${f.other} 号）" else "$name (features ${f.other} and ${f.fid})"
            Wrong.PHOTO_ELSEWHERE -> if (zh) "$name：${f.size?.toInt()} 张" else "$name: ${f.size?.toInt()}"
            Wrong.OUTSIDE -> if (zh) "$name：在外面 ${metres(f.size, zh)}" else "$name: ${metres(f.size, zh)} outside"
            Wrong.OVERLAP -> if (zh) "$name 和 $other：重叠 ${ground(f.size, zh)}" else "$name and $other: ${ground(f.size, zh)}"
            Wrong.GAP -> if (zh) "空着 ${ground(f.size, zh)}" else ground(f.size, zh)
            else -> name
        }
    }

    fun notLooked(n: NotLooked, zh: Boolean): String {
        val what = title(n.what, zh)
        val why = when (n.why) {
            DeliveryCheck.NO_FIELD -> if (zh) "没有对应的字段" else "it has no field for that"
            DeliveryCheck.NO_CRS -> if (zh) "没有写坐标系" else "it does not say its CRS"
            DeliveryCheck.INVALID -> if (zh) "有的面形状有问题，先用「检查几何」找出来改好" else "some areas are not valid: find them with Check geometry first"
            DeliveryCheck.TOO_MANY -> if (zh) "面超过 ${DeliveryCheck.MOST_AREAS} 个，太多了" else "it has more than ${DeliveryCheck.MOST_AREAS} areas"
            else -> n.why
        }
        return if (zh) "「${n.layer}」没有查“$what”：$why。" else "“$what” was not looked at in ${n.layer}: $why."
    }

    private fun metres(m: Double?, zh: Boolean): String = when {
        m == null -> ""
        m < 1000 -> "${maxOf(1, Math.round(m))} " + if (zh) "米" else "m"
        else -> "%.1f ".format(Locale.ROOT, m / 1000) + if (zh) "公里" else "km"
    }

    private fun ground(a: Double?, zh: Boolean): String = when {
        a == null -> ""
        a < 10 -> "%.1f ".format(Locale.ROOT, a) + if (zh) "平方米" else "m²"
        a < 100_000 -> "${Math.round(a)} " + if (zh) "平方米" else "m²"
        else -> "%.2f ".format(Locale.ROOT, a / 1e6) + if (zh) "平方公里" else "km²"
    }
}
