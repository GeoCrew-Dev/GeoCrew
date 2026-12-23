package org.geocrew.storage

import java.io.File
import java.nio.charset.Charset
import org.geocrew.core.files.ZipReader

/**
 * Where the Shapefiles in a zip are: GDAL opens one folder of it at a time,
 * and sees none when a folder was zipped rather than the files in it. And
 * what they are called: a zip made by older Chinese software has its names in
 * GBK without saying so, some others' are in UTF-8 as quietly, and GDAL reads
 * both as the DOS characters (CP437) a zip that says nothing would have.
 */
internal object ZippedShapefiles {
    /** Folder [path] of a zip, as GDAL is to be asked for it ("" for the zip itself), [label] its own name; and its Shapefiles: GDAL's name of each, to what it is called. */
    class Folder(val path: String, val label: String, val layers: Map<String, String>) {
        /** This folder of [zip] as GDAL opens it. */
        fun gdalPath(zip: File): String = "/vsizip/${zip.path}" + if (path.isEmpty()) "" else "/$path"
    }

    /** The folders of zip [file] with Shapefiles in them, in the zip's order; none when it has no Shapefile, or cannot be read as a zip. */
    fun folders(file: File): List<Folder> = names(file)
        .filter { it.gdal.endsWith(".shp", ignoreCase = true) && it.plain }
        .groupBy({ it.gdal.substringBeforeLast('/', "") }) { it }
        .map { (path, shapefiles) ->
            Folder(
                path,
                shapefiles.first().shown.substringBeforeLast('/', "").substringAfterLast('/').ifEmpty { file.nameWithoutExtension },
                shapefiles.associate { base(it.gdal) to base(it.shown) },
            )
        }.take(MOST_FOLDERS)

    /** Of the Shapefiles in [folder] of zip [file], by GDAL's names, those to read as GBK: they have such text and do not say so ([ShapefileText]). */
    fun inGbk(file: File, folder: Folder): Set<String> = ZipReader(file).use { zip ->
        val own = zip.entries.associateBy { asGdalHasIt(inDos(it)) }.filterKeys { it.substringBeforeLast('/', "") == folder.path }
        val declared = own.keys.filter { it.endsWith(".cpg", ignoreCase = true) }.mapTo(HashSet()) { base(it).lowercase() }
        folder.layers.keys.filterTo(HashSet()) { layer ->
            layer.lowercase() !in declared &&
                own.entries.firstOrNull { (name, _) -> name.endsWith(".dbf", ignoreCase = true) && base(name).equals(layer, ignoreCase = true) }
                    ?.let { zip.open(it.value).use(ShapefileText::inGbk) } == true
        }
    }

    private fun base(path: String) = path.substringAfterLast('/').dropLast(4)

    // An entry's name as GDAL gives it, and as it was meant.
    private class Name(val gdal: String, val shown: String) {
        // Not a Mac's note beside each file (__MACOSX/._点.shp), nor one that leads out of the zip.
        val plain = gdal.split('/').let { parts -> !parts.last().startsWith("._") && parts.none { it == "__MACOSX" || it == ".." } && !gdal.startsWith("/") }
    }

    private fun names(file: File): List<Name> = runCatching {
        ZipReader(file).use { zip ->
            zip.entries.map { e -> Name(asGdalHasIt(inDos(e)), asGdalHasIt(if (zip.namesRead) e.name else inDos(e))) }
        }
    }.getOrDefault(emptyList())

    // As GDAL reads a name: what the zip says it is, or in the DOS characters, which any bytes are.
    private fun inDos(entry: ZipReader.Entry) = entry.nameIn(DOS) ?: entry.name

    // An entry's name as GDAL looks for it: "/" where Windows software wrote "\", without the "./" some put first.
    private fun asGdalHasIt(name: String) = name.replace('\\', '/').removePrefix("./")

    private val DOS = Charset.forName("IBM437")

    // More folders than anyone zips together: the rest is left out of a zip made to take for ever.
    private const val MOST_FOLDERS = 100
}
