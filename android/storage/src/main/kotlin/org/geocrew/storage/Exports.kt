package org.geocrew.storage

import java.io.File
import java.io.RandomAccessFile
import java.math.BigDecimal
import java.math.MathContext
import java.nio.charset.Charset
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType
import org.geocrew.core.edit.packedFeatures
import org.geocrew.core.project.DbfNames
import org.geocrew.core.project.Dxf
import org.geocrew.core.project.LayerColors
import org.geocrew.core.project.Rings
import org.geocrew.core.project.Shapes
import org.geocrew.nativelib.GeoCrewNative
import org.geocrew.nativelib.VectorDataset

/**
 * The formats an export can be in (ADR 0004): [extension] of its file, and
 * whether one file holds several layers ([layers]); a project's layers in a
 * format that holds one go in a zip, a file each. GDAL writes most; KML, KMZ
 * and GPX are written by the app, with names and photos as GeoCrew keeps them.
 */
enum class ExportFormat(val id: String, val extension: String, val layers: Boolean) {
    GPKG("gpkg", "gpkg", true),

    /** GeoPackage with the features' photos and other files in it (ADR 0004). */
    GPKG_PHOTOS("gpkg-photos", "gpkg", true),
    SHP("shp", "zip", true),

    /** Shapefile with its text in GBK, for older Chinese programs that do not read the code page file (backlog). */
    SHP_GBK("shp-gbk", "zip", true),
    KML("kml", "kml", true),
    KMZ("kmz", "kmz", true),
    GEOJSON("geojson", "geojson", false),
    CSV("csv", "csv", false),
    XLSX("xlsx", "xlsx", true),
    GPX("gpx", "gpx", true),
    DXF("dxf", "dxf", false),
    ;

    companion object {
        fun of(id: String): ExportFormat = entries.first { it.id == id }
    }
}

/**
 * Copies of a project for other people and other programs (ADR 0004). Only
 * saved edits are exported. Each export is a new file in [dir], named after the
 * project (and the layer) and the time.
 */
internal class Exports(private val dir: File) {
    /** The project's GeoPackage as it is saved, in rollback-journal mode, which every reader handles. */
    fun gpkg(project: Project): File = gpkg(project) {}

    // As [gpkg], once [more] is done to the copy.
    private fun gpkg(project: Project, more: (VectorDataset) -> Unit): File {
        project.checkpoint()
        val out = next(project, "gpkg")
        // Copied under another name first: a copy cut short never looks like a finished export.
        val part = File(out.path + ".part")
        project.file.copyTo(part, overwrite = true)
        try {
            VectorDataset.open(part.path, update = true).use {
                it.sql("PRAGMA journal_mode=DELETE")
                // SQLite leaves what is taken out in the file's free pages.
                if (Originals.strip(it)) it.sql("VACUUM")
                more(it)
            }
            check(part.renameTo(out)) { "cannot name the export $out" }
        } finally {
            part.delete()
        }
        return out
    }

    /** The files that did not go into the GeoPackage last made with them: what the phone has not got ([missing]), and what is too big ([tooBig]). */
    data class Unpacked(val missing: Int, val tooBig: Int)

    /** Set by [export] in [ExportFormat.GPKG_PHOTOS]. */
    var unpacked: Unpacked? = null
        private set

    // [layer] as a GeoPackage at [out], with the tables of records under its features (ADR 0026) and what says whose they are.
    private fun withRecords(project: Project, layer: Project.Layer, out: File) {
        val relations = Children.of(project, layer.name)
        convert(project.file, listOf(layer.name) + relations.map { it.child }, "GPKG", out)
        if (relations.isNotEmpty()) VectorDataset.open(out.path, update = true).use { ds -> ds.transaction { Children.tell(ds, relations) } }
    }

    // [layer] as [withRecords], with what its features and their records have attached.
    private fun withPhotos(project: Project, layer: Project.Layer, out: File) {
        withRecords(project, layer, out)
        val layers = listOf(layer.name to layer.id) + Children.of(project, layer.name).map { it.child to it.childId }
        VectorDataset.open(out.path, update = true).use { ds ->
            for ((name, id) in layers) {
                val held = project.data { from -> AttachmentTables.holders(from, id).associateWith { AttachmentTables.of(from, id, it) } }
                ds.transaction { for ((fid, attachments) in held) AttachmentTables.set(ds, name, id, fid, attachments) }
            }
            unpacked = AttachmentTables.pack(ds, project.attachments)
        }
    }

    /**
     * The project's layers, or [layer] alone (ADR 0017: a layer's ⋮ menu), in
     * [format]; [language] (zh or en) names the coordinate columns of CSV and
     * Excel. GeoPackage keeps fields and CRS as they are (a whole project, its
     * styles too); Shapefile is zipped, in UTF-8 or GBK; GeoJSON is in WGS84, as RFC
     * 7946 has it; CSV and Excel give a point's coordinates in two columns, a
     * line's or area's as WKT in CSV; GPX holds points and lines.
     */
    fun export(project: Project, format: ExportFormat, layer: String? = null, language: String = "en"): File {
        val layers = if (layer == null) {
            project.layers
        } else {
            listOf(requireNotNull(project.layers.firstOrNull { it.name == layer }) { "the project has no layer $layer" })
        }
        when (format) {
            ExportFormat.GPKG -> if (layer == null) return gpkg(project)
            ExportFormat.GPKG_PHOTOS -> if (layer == null) return gpkg(project) { unpacked = AttachmentTables.pack(it, project.attachments) }
            ExportFormat.KML, ExportFormat.KMZ -> return keyhole(project, layers, format == ExportFormat.KMZ, next(project, format.extension, layer))
            ExportFormat.GPX -> return gpx(project, layers, next(project, format.extension, layer))
            else -> {}
        }
        project.checkpoint()
        val zipped = layer == null && !format.layers
        val out = next(project, if (zipped) "${format.extension}.zip" else format.extension, layer)
        // Written in a folder of its own first, so a file cut short never looks finished; its name has no extension in it,
        // as GDAL takes the first .xlsx or .zip in a path for the archive it writes into.
        val work = File(dir, ".export-${System.nanoTime()}")
        work.deleteRecursively()
        work.mkdirs()
        try {
            val names = layers.map { it.name }
            val written: File = when (format) {
                ExportFormat.GPKG -> File(work, "out.gpkg").also { withRecords(project, layers.single(), it) }
                ExportFormat.GPKG_PHOTOS -> File(work, "out.gpkg").also { withPhotos(project, layers.single(), it) }
                ExportFormat.SHP -> File(work, "shp").also { shapefiles(project, layers, it, language, work, "UTF-8") }
                ExportFormat.SHP_GBK -> File(work, "shp").also { shapefiles(project, layers, it, language, work, "GBK") }
                ExportFormat.XLSX -> File(work, "out.xlsx").also { excel(project, layers, it, language, work) }
                else -> {
                    val taken = mutableSetOf<String>()
                    val files = layers.map { l ->
                        // A file a layer, named after it; names that come out alike get a number.
                        var base = safe(l.name)
                        var n = 2
                        while (!taken.add(base.lowercase())) base = "${safe(l.name)} ${n++}"
                        val file = File(work, base + "." + format.extension)
                        when (format) {
                            ExportFormat.GEOJSON -> convert(project.file, listOf(l.name), "GeoJSON", file, "RFC7946=YES")
                            ExportFormat.DXF ->
                                if (rank(l) == 0) convert(withEdges(project, l, File(work, "$n-${taken.size}.gpkg")), listOf(WORK_LAYER), "DXF", file).also { File(work, "$n-${taken.size}.gpkg").delete() }
                                else convert(project.file, listOf(l.name), "DXF", file)
                            else -> csv(project, l, file, language, forExcel = false)
                        }
                        file
                    }
                    if (zipped) work else files.single()
                }
            }
            val part = File(dir, ".${out.name}.part")
            part.delete()
            if (written.isDirectory) zip(written, part) else check(written.renameTo(part)) { "cannot move the export into place" }
            check(part.renameTo(out)) { "cannot name the export $out" }
        } finally {
            work.deleteRecursively()
        }
        return out
    }

    /** A failure: a drawing with nothing in it, [lost] features of which its CRS cannot take. */
    class NothingDrawn(val lost: Int) : Exception("no feature is left to draw; $lost cannot be brought into the CRS")

    /** The project's layers in one DXF: its [file], and the features left out of it as PROJ cannot bring them into its CRS ([lost]) or as they have no place ([placeless]). */
    data class OneDxf(val file: File, val lost: Int, val placeless: Int)

    /**
     * The project's layers as one DXF in [srs]: a layer of the drawing for
     * each, named and coloured as it is ([Dxf]), and at each point its name,
     * in a layer of its own ("野外点_名称", in [language]) of the same colour.
     * Areas come first, then lines, then points, so nothing lies under a fill;
     * an area has its edges as lines over it. Refused ([NothingDrawn]) when no
     * feature is left to draw.
     */
    fun oneDxf(project: Project, srs: String, language: String = "en"): OneDxf {
        val layers = project.layers
        val styles = project.styles
        val (own, texts) = Dxf.namesWithTexts(layers.map { it.name }, if (language == "zh") "_名称" else "_names")
        val colors = layers.map { l -> (styles[l.id]?.get("color") as? JsonPrimitive)?.contentOrNull ?: LayerColors.of(l.made) }
        // The layers' own first, then those of their names, in the same order.
        val described = (own + texts).mapIndexed { i, name -> Dxf.Layer(name, colors[i % colors.size]) }
        val out = next(project, "dxf")
        val work = File(dir, ".export-${System.nanoTime()}")
        work.deleteRecursively()
        work.mkdirs()
        val part = File(dir, ".${out.name}.part")
        part.delete()
        var lost = 0
        var placeless = 0
        var drawn = 0
        val names = ArrayList<Name>()
        try {
            val copy = File(work, "drawing.gpkg")
            VectorDataset.create(copy.path, "GPKG").use { ds ->
                // GDAL's DXF takes a feature's layer, and how it looks, from fields so called.
                ds.createLayer("entities", "GEOMETRY Z", srs, """[{"name": "Layer", "type": "string"}, {"name": "OGR_STYLE", "type": "string"}]""")
                fun draw(geometry: JsonObject, layer: Int, style: String) = ds.add("entities", buildJsonObject {
                    put("geometry", geometry)
                    put("properties", buildJsonObject { put("Layer", Dxf.layerMark(layer)); put("OGR_STYLE", style) })
                }.toString())
                ds.begin()
                for (i in layers.indices.sortedBy { rank(layers[it]) }) {
                    val layer = layers[i]
                    val store = project.target(layer.name).store
                    val nameField = Kml.nameField(layer, store.fields.map { it.name })
                    val features = store.packed()
                    val rgb = "#" + described[i].color.removePrefix("#").take(6)
                    val moved = Crs.transform(features.map { it.geometry }, layer.srs ?: srs, srs)
                    // After the layer's fills, or the next area's would cover half of them.
                    val edges = ArrayList<JsonObject>()
                    for ((feature, geometry) in features.zip(moved)) {
                        if (Shapes.box(feature.geometry) == null) {
                            placeless++
                            continue
                        }
                        if (geometry == null) {
                            lost++
                            continue
                        }
                        drawn++
                        draw(geometry, i, "PEN(c:$rgb);BRUSH(fc:${rgb}66)")
                        if (isArea(geometry)) edges += Rings.edges(geometry) ?: continue
                        val at = Shapes.points(geometry).firstOrNull() ?: continue
                        val name = (feature.properties[nameField ?: continue] as? JsonPrimitive)?.contentOrNull?.let(Dxf::text).orEmpty()
                        if (name.isNotEmpty()) names += Name(i, at, name)
                    }
                    for (edge in edges) draw(edge, i, "PEN(c:$rgb)")
                }
                if (drawn == 0) throw NothingDrawn(lost)
                val height = Dxf.textHeight(names.map { it.at })
                for ((n, name) in names.withIndex()) {
                    val point = buildJsonObject {
                        put("type", "Point")
                        put("coordinates", buildJsonArray { add(name.at.x); add(name.at.y) })
                    }
                    // Lower left at the point, half a letter to its right. SimSun is on every Windows, and has Chinese.
                    val size = BigDecimal(height).round(MathContext(3)).stripTrailingZeros()
                    draw(point, layers.size + name.layer, "LABEL(f:\"SimSun\",t:\"${Dxf.textMark(n)}\",s:${size.toPlainString()}g,p:1,dx:${(size / BigDecimal(2)).toPlainString()}g)")
                }
                ds.commit()
            }
            val written = File(work, "drawing.dxf")
            convert(copy, listOf("entities"), "DXF", written)
            part.outputStream().buffered().use { to -> Dxf.finish({ written.bufferedReader(Charsets.ISO_8859_1) }, to, described, names.map { it.text }) }
            check(part.renameTo(out)) { "cannot name the export $out" }
        } finally {
            part.delete()
            work.deleteRecursively()
        }
        return OneDxf(out, lost, placeless)
    }

    // A point's name in the drawing: of layer [layer], next to [at].
    private class Name(val layer: Int, val at: Shapes.Xy, val text: String)

    // The shapes of [layer] in a new GeoPackage [out], and after them the edges of its areas as lines: GDAL's DXF has of an area only
    // its fill, which CAD cannot snap to, nor show where two of a colour meet. Read a page at a time.
    private fun withEdges(project: Project, layer: Project.Layer, out: File): File {
        VectorDataset.create(out.path, "GPKG").use { ds ->
            ds.createLayer(WORK_LAYER, "GEOMETRY Z", layer.srs, "[]")
            fun add(geometry: JsonObject) = ds.add(WORK_LAYER, buildJsonObject { put("geometry", geometry); put("properties", JsonObject(emptyMap())) }.toString())
            fun each(take: (JsonObject) -> Unit) = project.data { from ->
                val read = eachPage(from, layer.name, ::packedFeatures, null) { page -> page.forEach { f -> f.straight().geometry?.let(take) } }
                if (!read) project.target(layer.name).store.packed().forEach { f -> f.geometry?.let(take) }
            }
            ds.begin()
            each { add(it) }
            each { if (isArea(it)) Rings.edges(it)?.let(::add) }
            ds.commit()
        }
        return out
    }

    // Areas under lines under points; a layer of mixed geometry with the areas.
    private fun rank(layer: Project.Layer): Int {
        val kind = layer.geometry?.uppercase().orEmpty()
        return if ("POINT" in kind) 2 else if ("LINE" in kind) 1 else 0
    }

    /** Text values GBK cannot hold, as an export in GBK finds them: how many, and up to three of them. */
    data class Unencodable(val count: Int, val examples: List<String>)

    /**
     * The text values of the project's layers, or of [layer] alone, that GBK
     * cannot hold (a rare character, an emoji): an export in GBK leaves those
     * characters out.
     */
    fun unencodable(project: Project, layer: String? = null): Unencodable {
        val gbk = Charset.forName("GBK").newEncoder()
        var count = 0
        val examples = LinkedHashSet<String>()
        for (l in project.layers.filter { layer == null || it.name == layer }) {
            val store = project.target(l.name).store
            val text = store.fields.filter { it.type == FieldType.STRING }.map { it.name }
            if (text.isEmpty()) continue
            for (f in store.features()) {
                for (name in text) {
                    val value = (f.properties[name] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                    if (gbk.canEncode(value)) continue
                    count++
                    if (examples.size < 3) examples += value.take(EXAMPLE_LENGTH)
                }
            }
        }
        return Unencodable(count, examples.toList())
    }

    /**
     * How many text values of the project's layers, or of [layer] alone, are
     * longer than a Shapefile holds ([SHAPEFILE_TEXT] bytes, 84 Chinese
     * characters in UTF-8, 127 in GBK when [gbk]): only their start goes.
     */
    fun cutShort(project: Project, layer: String?, gbk: Boolean): Int = project.layers.filter { layer == null || it.name == layer }.sumOf { l ->
        project.target(l.name).store.fields.filter { it.type == FieldType.STRING }.sumOf { f ->
            // The characters GBK takes have at least as many bytes in UTF-8.
            val long = project.textOver(l.name, f.name, SHAPEFILE_TEXT)
            if (gbk) long.count { it.toByteArray(Charset.forName("GBK")).size > SHAPEFILE_TEXT } else long.size
        }
    }

    // [layers] as Shapefiles in folder [out], their text in [encoding]. Shapefile holds one kind of geometry a file, so a layer of mixed
    // geometry goes as a file for each kind it has, named for it ("断层_线"), through a GeoPackage made for them in [work].
    private fun shapefiles(project: Project, layers: List<Project.Layer>, out: File, language: String, work: File, encoding: String) {
        val (mixed, plain) = layers.partition { it.geometry?.uppercase()?.startsWith("GEOMETRY") == true }
        if (plain.isNotEmpty()) convert(project.file, plain.map { it.name }, "ESRI Shapefile", out, "ENCODING=$encoding")
        for (l in plain) nameFields(File(out, "${dbfOf(l.name)}.dbf"), project.target(l.name).store.fields.filter { it.type != FieldType.OTHER }.map { it.name }, encoding)
        if (mixed.isEmpty()) return
        val fieldsOf = HashMap<String, List<String>>()
        val split = File(work, "split.gpkg")
        val taken = plain.map { it.name.lowercase() }.toMutableSet()
        val parts = mutableListOf<String>()
        VectorDataset.create(split.path, "GPKG").use { ds ->
            for (layer in mixed) {
                val store = project.target(layer.name).store
                val fields = store.fields.filter { it.type != FieldType.OTHER }
                val described = buildJsonArray {
                    for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
                }.toString()
                val kept = fields.map { it.name }.toSet()
                // With nothing in it, a file of points under its own name, as an empty layer of one kind gives.
                val kinds = shapefileParts(store.features().map { it.geometry to it.properties }).ifEmpty { listOf(ShapefilePart("", "POINT", emptyList())) }
                for (part in kinds) {
                    val base = if (part.kind.isEmpty()) layer.name else "${layer.name}_${partName(part.kind, language)}"
                    var name = base
                    var n = 2
                    while (!taken.add(name.lowercase())) name = "$base ${n++}"
                    ds.createLayer(name, part.geometry, layer.srs, described)
                    // One transaction a file, as an import copies a layer: a row at a time would be slow.
                    ds.begin()
                    for ((geometry, properties) in part.features) {
                        ds.add(name, buildJsonObject {
                            put("geometry", geometry ?: JsonNull)
                            put("properties", JsonObject(properties.filterKeys { it in kept }))
                        }.toString())
                    }
                    ds.commit()
                    parts += name
                    fieldsOf[name] = fields.map { it.name }
                }
            }
        }
        if (parts.isEmpty()) return
        // GDAL writes into a folder of its own; the files then join the others.
        val more = File(work, "shp-mixed")
        convert(split, parts, "ESRI Shapefile", more, "ENCODING=$encoding")
        for (name in parts) nameFields(File(more, "${dbfOf(name)}.dbf"), fieldsOf.getValue(name), encoding)
        out.mkdirs()
        for (file in more.listFiles().orEmpty()) check(file.renameTo(File(out, file.name))) { "cannot move ${file.name} into the export" }
    }

    // What GDAL calls the files of layer [name].
    private fun dbfOf(name: String): String = name.map { if (it in "/\\:*?\"<>") '_' else it }.joinToString("")

    // Gives the fields of [dbf], those called [names] in the project, their names cut to whole characters where GDAL has cut them by bytes ([DbfNames]).
    private fun nameFields(dbf: File, names: List<String>, encoding: String) {
        val charset = Charset.forName(encoding)
        if (!dbf.isFile || DbfNames.fit(names, charset)) return
        RandomAccessFile(dbf, "rw").use { f ->
            // The header: 32 bytes, its own length in the 9th and 10th, then 32 for each field, whose first 11 are its name, and a byte to end them.
            f.seek(8)
            val length = f.read() or (f.read() shl 8)
            if ((length - 33) / 32 != names.size) return
            for ((i, name) in DbfNames.of(names, charset).withIndex()) {
                f.seek(32L + 32 * i)
                f.write(name.toByteArray(charset).copyOf(DbfNames.MOST + 1))
            }
        }
    }

    // What a mixed layer's file of [kind] is called after the layer's name.
    private fun partName(kind: String, language: String): String = when (kind) {
        "POINT" -> if (language == "zh") "点" else "points"
        "LINESTRING" -> if (language == "zh") "线" else "lines"
        else -> if (language == "zh") "面" else "areas"
    }

    // [layers] as KML at [out], or as KMZ: doc.kml first, as readers look for it, then the photos it shows under files/.
    // Written under another name first, so a file cut short never looks finished.
    private fun keyhole(project: Project, layers: List<Project.Layer>, zipped: Boolean, out: File): File {
        val part = File(out.parentFile, ".${out.name}.part")
        part.delete()
        try {
            val kml = Kml(project, photos = zipped)
            if (zipped) {
                ZipOutputStream(part.outputStream().buffered()).use { zip ->
                    zip.putNextEntry(ZipEntry("doc.kml"))
                    val writer = zip.writer(Charsets.UTF_8)
                    kml.write(writer, layers)
                    writer.flush()
                    zip.closeEntry()
                    for ((name, file) in kml.images) {
                        zip.putNextEntry(ZipEntry("files/$name"))
                        file.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            } else {
                part.bufferedWriter(Charsets.UTF_8).use { kml.write(it, layers) }
            }
            check(part.renameTo(out)) { "cannot name the export $out" }
        } finally {
            part.delete()
        }
        return out
    }

    // The points and lines of [layers] as GPX at [out]; areas GPX does not hold.
    private fun gpx(project: Project, layers: List<Project.Layer>, out: File): File {
        val gpx = Gpx(project)
        require(layers.any(gpx::holds)) { "GPX holds points and lines only" }
        val part = File(out.parentFile, ".${out.name}.part")
        part.delete()
        try {
            part.bufferedWriter(Charsets.UTF_8).use { gpx.write(it, layers) }
            check(part.renameTo(out)) { "cannot name the export $out" }
        } finally {
            part.delete()
        }
        return out
    }

    // [layer] as CSV at [file]: a point's coordinates in the first two columns, named for what they are, a line's or area's as
    // WKT (left out for Excel, whose cells are too small for long lines); with a byte order mark, so that Excel reads
    // Chinese right, or for Excel with the types of the columns beside it (.csvt).
    private fun csv(project: Project, layer: Project.Layer, file: File, language: String, forExcel: Boolean) {
        val kind = layer.geometry?.uppercase().orEmpty()
        // GDAL gives X and Y of single points only: a multipoint goes as WKT.
        val point = kind.startsWith("POINT")
        val options = buildList {
            if (point) add("GEOMETRY=AS_XY") else if (!forExcel && kind.isNotEmpty() && kind != "NONE") add("GEOMETRY=AS_WKT")
            if (forExcel) add("CREATE_CSVT=YES") else add("WRITE_BOM=YES")
        }
        convert(project.file, listOf(layer.name), "CSV", file, *options.toTypedArray())
        if (!point) return
        // GDAL names them X and Y; in China X is the north of a projected coordinate, so they say which is which.
        val projected = layer.srs?.let { runCatching { (Crs.describe(it)["projected"] as? JsonPrimitive)?.booleanOrNull }.getOrNull() } == true
        val (east, north) = when {
            projected && language == "zh" -> "Y（东）" to "X（北）"
            projected -> "Easting" to "Northing"
            language == "zh" -> "经度" to "纬度"
            else -> "Longitude" to "Latitude"
        }
        val text = file.readText(Charsets.UTF_8)
        val bom = if (text.startsWith(BOM)) BOM else ""
        val body = text.removePrefix(bom)
        val header = body.substringBefore('\n')
        require(header.startsWith("X,Y")) { "unexpected CSV header: $header" }
        file.writeText(bom + "$east,$north" + body.removePrefix("X,Y"), Charsets.UTF_8)
    }

    // [layers] as an Excel workbook at [out], a sheet each, made from CSV that keeps the columns' types.
    private fun excel(project: Project, layers: List<Project.Layer>, out: File, language: String, work: File) {
        val taken = mutableSetOf<String>()
        for ((i, layer) in layers.withIndex()) {
            val csv = File(work, "sheet$i.csv")
            csv(project, layer, csv, language, forExcel = true)
            // A sheet's name: at most 31 characters, none of : \ / ? * [ ], one of its own.
            val base = layer.name.replace(Regex("""[:\\/?*\[\]]"""), "_").take(31).ifBlank { "Sheet" }
            var sheet = base
            var n = 2
            while (!taken.add(sheet.lowercase())) sheet = base.take(31 - " $n".length) + " ${n++}"
            val update = if (i > 0) arrayOf("--update") else emptyArray()
            GeoCrewNative.run(arrayOf("vector", "convert", "--output-format", "XLSX", "--output-layer", sheet) + update + arrayOf(csv.path, out.path))
        }
    }

    private fun convert(source: File, layers: List<String>, driver: String, out: File, vararg options: String) {
        val inputs = layers.flatMap { listOf("--input-layer", it) }
        val creation = options.flatMap { listOf("--lco", it) }
        GeoCrewNative.run(arrayOf("vector", "convert", "--oo", "LIST_ALL_TABLES=NO") + inputs + creation + arrayOf("--output-format", driver, source.path, out.path))
    }

    // The files in [folder] as a zip at [out], by their paths in it.
    private fun zip(folder: File, out: File) {
        ZipOutputStream(out.outputStream().buffered()).use { zip ->
            for (file in folder.walkTopDown().filter { it.isFile }.sortedBy { it.path }) {
                zip.putNextEntry(ZipEntry(file.relativeTo(folder).invariantSeparatorsPath))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    // A new file named after the project (and the layer), and the time.
    private fun next(project: Project, extension: String, layer: String? = null): File {
        dir.mkdirs()
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val base = listOfNotNull(project.name, layer?.let(::safe)).let { names -> if (names.sumOf(::bytes) <= NAME_BYTES) names else names.map { cut(it, NAME_BYTES / names.size) } }.joinToString("-")
        var out = File(dir, "$base-$stamp.$extension")
        var n = 2
        while (out.exists()) out = File(dir, "$base-$stamp-${n++}.$extension")
        return out
    }

    private fun bytes(name: String) = name.toByteArray(Charsets.UTF_8).size

    // As much of the start of [name] as fits in [limit] bytes, no character halved.
    private fun cut(name: String, limit: Int): String {
        var end = name.length
        while (bytes(name.substring(0, end)) > limit) end = name.offsetByCodePoints(end, -1)
        return name.substring(0, end).trim()
    }

    private companion object {
        // How long the project's and the layer's names may be in a file's name together: it takes 255 bytes, a Chinese
        // character three of them, and the time, the ending and the mark of one still being written come after.
        const val NAME_BYTES = 200

        // The byte order mark CSV starts with, for Excel.
        const val BOM = "\uFEFF"

        /** The most bytes a text value has in a Shapefile. */
        const val SHAPEFILE_TEXT = 254

        // How much of a value an example of one GBK cannot hold shows.
        const val EXAMPLE_LENGTH = 20
    }

    // [name] with the characters no file name takes as "_".
    private fun safe(name: String): String = name.replace(Regex("""[\\/:*?"<>|]"""), "_")
}
