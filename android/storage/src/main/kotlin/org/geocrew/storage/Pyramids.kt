package org.geocrew.storage

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import org.geocrew.core.project.LongWork
import org.geocrew.nativelib.GeoCrewNative

/**
 * Smaller copies of a big raster (GDAL's overviews, a pyramid), so the map
 * zoomed out need not read all of it for each tile. They are a file of their
 * own beside the raster, its name with ".ovr" after it, where GDAL, QGIS and
 * ArcGIS look for them; the raster's own file is only read.
 */
object Pyramids {
    /** The key in a raster's info of the version of the pyramid the app made for it ([fileVersion]): one it may take away again. */
    const val MADE = "pyramid"

    // From how many pixels a raster is slow to draw zoomed out: 4000 by 4000 without a pyramid drew well (M1).
    private const val PIXELS = 25_000_000L

    // Those being made, by the raster's path.
    private val making = ConcurrentHashMap.newKeySet<String>()

    /** Where the pyramid of raster [file] goes. */
    fun fileOf(file: File) = File(file.path + ".ovr")

    /** Whether raster [file], as the probe's [info] has it, is slow to draw for want of a pyramid. */
    fun wanted(info: JsonObject, file: File): Boolean =
        pixels(info) >= PIXELS && number(info, "overviews") == 0L && file.exists() && !fileOf(file).exists()

    /** How many bytes the pyramid of a raster with the probe's [info] takes at most: a quarter of its pixels, a quarter of those, and on, and a little for the edges of tiles. */
    fun bytes(info: JsonObject): Long {
        val pixel = (info["bands"] as? JsonArray).orEmpty().sumOf { band ->
            when (((band as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull) {
                "Byte", "Int8", "UInt8" -> 1L
                "Int16", "UInt16", "Float16" -> 2L
                "Int32", "UInt32", "Float32", "CInt16", "CFloat16" -> 4L
                else -> 8L
            }
        }
        return pixels(info) * pixel * 11 / 30
    }

    /**
     * Makes the pyramid of raster [file] and gives where it is so far, not yet
     * where GDAL looks for it: whoever asked puts it there, or away. A raster
     * of colours by number ([palette]) keeps to its numbers; others are
     * averaged, no data left out. Null while another run is making it. What it
     * leaves when stopped or refused is nothing.
     */
    fun make(file: File, palette: Boolean): File? {
        if (!making.add(file.path)) return null
        // Made through a VRT beside it, so half a pyramid never has the name GDAL looks for, even when the app is killed;
        // what such a run left has the same name, and goes first.
        val stand = File(file.parentFile, ".${file.name}.geocrew.vrt")
        val part = fileOf(stand)
        var whole = false
        try {
            stand.delete()
            part.delete()
            GeoCrewNative.run(arrayOf("raster", "convert", "--of", "VRT", file.path, stand.path))
            LongWork.check()
            GeoCrewNative.run(arrayOf("raster", "overview", "add", "--external", "--resampling", if (palette) "nearest" else "average", stand.path))
            LongWork.check()
            whole = part.exists()
            check(whole) { "GDAL made no pyramid of ${file.name}" }
            return part
        } finally {
            stand.delete()
            if (!whole) part.delete()
            making -= file.path
        }
    }

    /** Takes the pyramid the app made for [file] away again, when [info] says it made the one there and it is as it was. */
    fun forget(info: JsonObject, file: File) {
        val pyramid = fileOf(file)
        val made = (info[MADE] as? JsonPrimitive)?.contentOrNull ?: return
        if (pyramid.exists() && fileVersion(pyramid) == made) pyramid.delete()
    }

    private fun number(info: JsonObject, key: String) = (info[key] as? JsonPrimitive)?.longOrNull

    private fun pixels(info: JsonObject): Long = (number(info, "width") ?: 0L) * (number(info, "height") ?: 0L)
}
