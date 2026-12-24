package org.geocrew.storage

import java.io.File
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.files.ZipReader
import org.geocrew.core.project.Datums
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.OwnShifts
import org.geocrew.nativelib.GeoCrewNative
import org.geocrew.nativelib.VectorDataset

/**
 * Vector data brought into the open project (ADR 0002's import): the layers
 * of a GeoPackage, Shapefile (also zipped), GeoJSON, KML, GPX and the other
 * formats GDAL reads become project layers, copied with their fields and
 * features. The file is probed in a process of its own first ([probe], ADR
 * 0003). The AI, plugins and MCP only import files in the GeoCrew folder
 * ([geocrew], ADR 0011). The action gives the project as project.current
 * describes it.
 */
class ImportActions(private val workspace: Workspace, private val geocrew: File, private val probe: suspend (File) -> JsonObject) {
    val actions: List<Action> = listOf(
        object : Action {
            override val spec = ActionSpec(
                IMPORT, "Import layers",
                "Copies the layers of the vector file at [path] (GeoPackage, Shapefile or a zip of one, GeoJSON, KML, GPX, CSV with " +
                    "geometry and others GDAL reads) into the open project as new layers: those named in [layers], or all. A file with " +
                    "one layer gives a layer named after the file, others keep their layers' names; a name taken gets a number. " +
                    "Fields GeoCrew cannot edit stay behind; a layer without a CRS is refused, and off_map counts features whose place is nowhere on the earth, as when the file says the wrong CRS. A KMZ's pictures, shown in a placemark's " +
                    "description or named in its ExtendedData, become the feature's attachments; pictures on the web are not fetched. A description that is a web page (a table, as Google Earth shows it) comes in as text, a line for each row. Files a GeoPackage has in it, tied to its features (Related Tables Extension, media), become their attachments. " +
                    "A zip's Shapefiles are found in whatever folder of it they are. The KMLs a KMZ's KML links to are read too when the KMZ holds them; links to the web are not followed",
                PARAMS, Risk.EDIT, Stability.PREVIEW,
                examples = listOf(Json.parseToJsonElement("""{"path": "/storage/emulated/0/Download/WeiXin/路线.kml"}""").jsonObject),
            )

            override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
                workspace.current ?: return ActionResult.Failed(NO_PROJECT, "no project is open")
                val path = (params["path"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: return ActionResult.Failed(NOT_FOUND, "no path given")
                val file = File(path).canonicalFile
                if (caller != Caller.USER && !within(file, geocrew.canonicalFile)) {
                    return ActionResult.Failed(OUTSIDE, "${file.path} is outside ${geocrew.path}")
                }
                if (!file.exists()) return ActionResult.Failed(NOT_FOUND, "${file.path} is not there")
                val project = workspace.current ?: return ActionResult.Failed(NO_PROJECT, "no project is open")
                val read = try {
                    if (KmzPhotos.isKmz(file) && !KmzPhotos.holdsKml(file)) return ActionResult.Failed(NOT_VECTOR, "${file.name} holds no KML")
                    probe(file)
                } catch (e: Exception) {
                    return ActionResult.Failed(UNREADABLE, e.message ?: "the file cannot be read")
                }
                if (!KmzPhotos.isKmz(file)) return importFrom(file, read, params, project, null)
                // A KMZ is read through its KMLs; its pictures come from the KMZ after.
                return try {
                    KmzPhotos.withKmls(file) { zip, kmls, scratch -> importFrom(file, read, params, project, Kmz(zip, kmls, scratch)) }
                } catch (e: KmzPhotos.NoKml) {
                    ActionResult.Failed(NOT_VECTOR, e.message ?: "the file holds no KML")
                } catch (e: IOException) {
                    ActionResult.Failed(UNREADABLE, e.message ?: "the file cannot be read")
                }
            }

            private fun importFrom(file: File, read: JsonObject, params: JsonObject, project: Project, kmz: Kmz?): ActionResult {
                if ((read["kind"] as? JsonPrimitive)?.contentOrNull != "vector") return ActionResult.Failed(NOT_VECTOR, "${file.name} holds no vector data")
                fun text(o: JsonObject, key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
                val found = (read["layers"] as? JsonArray).orEmpty().mapNotNull { e -> (e as? JsonObject)?.let { o -> text(o, "name")?.let { it to o } } }.toMap()
                // Tables beside the layers, which have no geometry, like the styles QGIS keeps in a GeoPackage, are not what the
                // file is imported for: they are only taken when asked for by name, or when there is nothing else.
                val there = found.filterValues { text(it, "geometry") != "None" }.ifEmpty { found }.keys.toList()
                // How many links to other KMLs a KMZ has that were not followed.
                val onWeb = text(read, "links_on_web")?.toIntOrNull() ?: 0
                val linksLeftOut = text(read, "links_left_out")?.toIntOrNull() ?: 0
                if (there.isEmpty() && onWeb + linksLeftOut > 0) return ActionResult.Failed(ONLY_LINKS, "${file.name} holds only links to KMLs that are not in it")
                val wanted = (params["layers"] as? JsonArray)?.map { it.jsonPrimitive.content } ?: there
                val unknown = wanted - found.keys
                if (unknown.isNotEmpty()) return ActionResult.Failed(NOT_FOUND, "${file.name} has no layer ${unknown.joinToString()}")
                if (wanted.isEmpty()) return ActionResult.Failed(NOT_VECTOR, "${file.name} has no layers")
                // A Shapefile in GBK that does not say so (review finding 43) is read through a GeoPackage made with GBK
                // given, as GDAL would read its Chinese wrong; its layers keep their names. Of a zip, only the layers in
                // GBK are taken from there: the others are read as they are.
                val folders = if (isZip(file)) ZippedShapefiles.folders(file).associateBy { it.path } else emptyMap()
                val inGbk = HashMap<String, Set<String>>()
                val recoded = HashMap<String, File>()
                // A MapInfo file in GBK that does not say so is read from a copy that does.
                val saying = File.createTempFile("geocrew-import", "").also { it.delete() }
                // A KML whose placemarks have values of their own is read from a copy that says which is which.
                val marking = File.createTempFile("geocrew-import", "").also { it.delete() }
                val marked = HashMap<File, KmlFields.Marked?>()
                val marks = HashMap<File, KmzPhotos.Marks>()
                val kept = HashMap<String, AttachmentFiles.Stored?>()
                var taken = 0
                var leftOut = 0
                // How many features have a place that is nowhere on the map: the file says a CRS that is not theirs.
                var offMap = 0
                // What this import has put in the project, to go again should the user stop it: the layers, and the files that were not there before.
                val made = ArrayList<String>()
                val files = ArrayList<File>()
                // A GeoPackage may have its features' photos and other files in it.
                val packs = text(read, "driver") == "GPKG"
                try {
                    // What the layers come from, open: of a KMZ, one of its KMLs after the other, of a zip, its folders.
                    var open: Pair<String, VectorDataset>? = null
                    val mapInfo = MapInfoText.saidToBeGbk(file, saying)
                    // A KML or GPX in GBK, which GDAL cannot read at all, is read from a copy in UTF-8.
                    val readable = XmlText.inUtf8(file, File(marking, "utf-8")) ?: file
                    fun opened(source: String): VectorDataset {
                        open?.let { (from, ds) -> if (from == source) return ds else ds.close() }
                        open = null
                        return VectorDataset.open(source, update = false, wal = false).also { open = source to it }
                    }
                    // [layer] is in the Shapefiles at [path]; those in GBK through the GeoPackage made of them, once.
                    fun shapefile(path: String, layer: String, folder: ZippedShapefiles.Folder?): VectorDataset {
                        val gbk = inGbk.getOrPut(path) { if (folder != null) ZippedShapefiles.inGbk(file, folder) else setOfNotNull(layer.takeIf { ShapefileText.undeclared(file) != null }) }
                        if (layer !in gbk) return opened(path)
                        val made = recoded.getOrPut(path) {
                            File.createTempFile("geocrew-import", ".gpkg").also { tmp ->
                                tmp.delete()
                                GeoCrewNative.run(arrayOf("vector", "convert", "--oo", "ENCODING=CP936", "--output-format", "GPKG", path, tmp.path))
                            }
                        }
                        return opened(made.path)
                    }
                    try {
                        for (layer in wanted) {
                            val about = found.getValue(layer)
                            val kml = if (kmz == null) null else {
                                kmz.kmls.all.firstOrNull { it.entry.name == text(about, "kml") } ?: return ActionResult.Failed(UNREADABLE, "$layer's KML cannot be read")
                            }
                            // One layer is named after its file (路线.kml gives 路线), several keep their own names.
                            val name = project.freeLayerName(if (there.size == 1) file.nameWithoutExtension else layer)
                            val fids = HashMap<Long, Long>()
                            try {
                                val own = text(about, "in_kml") ?: text(about, "in_zip") ?: layer
                                val folder = text(about, "folder")?.let(folders::get)
                                val kmlFile = kml?.file ?: readable.takeIf { it.extension.equals("kml", ignoreCase = true) }
                                if (kmlFile != null && kmlFile !in marked) marked[kmlFile] = KmlFields.marked(kmlFile, File(marking, "${marked.size}"))
                                val values = marked[kmlFile]
                                val source = if (kmlFile != null) opened((values?.file ?: kmlFile).path) else if (mapInfo != null) opened(mapInfo.path) else if (readable != file) opened(readable.path) else shapefile(folder?.gdalPath(file) ?: gdalPath(file), own, folder)
                                project.importLayer(source, own, name, if (there.size == 1) file.name else "${file.name}: $layer", added = { was, now -> fids[was] = now }, at = { i, of -> LongWork.at(i, of) }, offMap = { offMap += it }, dress = if (kmlFile == null) null else { fields, features -> KmlFields.readable(values?.dressed(fields, features) ?: (fields to features)) })
                                made += name
                                if (packs) {
                                    val counts = PackedFiles.attach(source, own, project, name, fids, files)
                                    taken += counts.taken
                                    leftOut += counts.leftOut
                                }
                            } catch (e: NoCrs) {
                                // All that was asked for or nothing: what came before it would be left there, with a failure said.
                                project.takeBack(made)
                                files.forEach { it.delete() }
                                return ActionResult.Failed(NO_CRS, e.message ?: "$layer does not say its CRS")
                            }
                            if (kmz != null && kml != null) {
                                val counts = KmzPhotos.attach(project, name, kmz.zip, kml.entry.name, marks.getOrPut(kml.file) { KmzPhotos.Marks(KmzPhotos.marksOf(kml.file)) }, kept, kmz.scratch, files)
                                taken += counts.taken
                                leftOut += counts.leftOut
                            }
                        }
                        LongWork.last()
                    } catch (e: Throwable) {
                        // Stopped by the user, or gone wrong half-way: nothing of it stays. What went wrong is what is said, not that this did too.
                        runCatching { project.takeBack(made) }.onFailure(e::addSuppressed)
                        files.forEach { it.delete() }
                        throw e
                    } finally {
                        open?.second?.close()
                    }
                } finally {
                    recoded.values.forEach { it.delete() }
                    // The links in it go, not what they lead to.
                    saying.listFiles()?.forEach { it.delete() }
                    saying.delete()
                    marking.deleteRecursively()
                }
                // Layers on a datum that comes onto the map by estimate only.
                val rough = project.layers.count { it.name in made && it.srs?.let { s -> Datums.rough(Crs.nameOf(s)) != null && !OwnShifts.has(s) } == true }
                val placed = mapOf(OFF_MAP to JsonPrimitive(offMap), ROUGH to JsonPrimitive(rough))
                if (packs) return ActionResult.Done(JsonObject(workspace.about() + placed + mapOf("attached" to JsonPrimitive(taken), "attached_left_out" to JsonPrimitive(leftOut))))
                if (kmz == null) return ActionResult.Done(JsonObject(workspace.about() + placed))
                // How many pictures came along, and how many the KMZ named but did not hold or could not give; its links not followed.
                val counts = mapOf("photos" to taken, "photos_left_out" to leftOut, "links_on_web" to onWeb, "links_left_out" to linksLeftOut)
                return ActionResult.Done(JsonObject(workspace.about() + placed + counts.mapValues { JsonPrimitive(it.value) }))
            }
        },
    )

    // A KMZ being imported: open, with its KMLs taken out, and the folder they and its pictures are unpacked in.
    private class Kmz(val zip: ZipReader, val kmls: KmzPhotos.Kmls, val scratch: File)

    private fun within(file: File, folder: File) = file == folder || file.path.startsWith(folder.path.trimEnd(File.separatorChar) + File.separator)

    companion object {
        const val IMPORT = "layer.import"

        /** Failure codes: no project open, a file outside the GeoCrew folder (for the AI), and what is wrong with the file. */
        const val NO_PROJECT = "no_project"
        const val OUTSIDE = "outside"
        const val NOT_FOUND = "not_found"
        const val UNREADABLE = "unreadable"
        const val NOT_VECTOR = "not_vector"
        const val NO_CRS = "no_crs"
        const val ONLY_LINKS = "only_links"

        /** In the result: how many features have a place the map cannot show, as in a file that says the wrong CRS. */
        const val OFF_MAP = "off_map"

        /** In the result: how many layers are on a datum PROJ takes onto the map only by estimate ([Datums.rough]), tens of metres off at worst. */
        const val ROUGH = "rough_datum"

        /** How GDAL is to open [file]: a zip from inside, as the Shapefile it holds. */
        fun gdalPath(file: File): String = if (isZip(file)) "/vsizip/${file.path}" else file.path

        internal fun isZip(file: File): Boolean = file.extension.equals("zip", ignoreCase = true)

        private val PARAMS = Json.parseToJsonElement(
            """{"type": "object", "additionalProperties": false, "required": ["path"],
                "properties": {"path": {"type": "string"}, "layers": {"type": "array", "items": {"type": "string"}}}}""",
        ).jsonObject
    }
}
