package org.geocrew.storage

import java.io.File
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.project.Contours
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.ScreenContours
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.nativelib.VectorDataset

/** A contour [line] in longitude and latitude, at [height] metres. */
class ContourLine(val height: Double, val line: List<Xy>)

/** The contours of what a map shows, [interval] metres apart; none where the ground is flatter than that. */
class ContoursInView(val interval: Double, val lines: List<ContourLine>) {
    companion object {
        /** About how many cells the heights are read in along the screen's longer side: a contour is smooth to the eye, and a phone has them at once. */
        private const val CELLS = 400

        /**
         * Draws those of [raster], a single band of heights (what the probe said of it is [info]), in [view] (west,
         * south, east, north in degrees) at map zoom [zoom], working in [folder]; null where the two do not meet. It reads
         * only that part, no finer than the screen shows it, and leaves nothing behind. Can be stopped ([LongWork]) between its steps.
         */
        fun of(raster: File, info: JsonObject, view: List<Double>, zoom: Double, folder: File): ContoursInView? {
            val extent = (info["extent"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }?.takeIf { it.size == 4 } ?: return null
            val low = ScreenContours.toMercator(maxOf(view[0], extent[0]), maxOf(view[1], extent[1]))
            val high = ScreenContours.toMercator(minOf(view[2], extent[2]), minOf(view[3], extent[3]))
            if (high.x - low.x < 1 || high.y - low.y < 1) return null
            val work = File(folder, "contours-" + UUID.randomUUID()).apply { mkdirs() }
            try {
                val part = File(work, "part.tif")
                val (columns, lines) = ScreenContours.size(high.x - low.x, high.y - low.y, CELLS)
                // As numbers with decimals first, so that whatever the file keeps there is one that means no data.
                gdal(arrayOf(
                    "raster", "pipeline", "read", raster.path, "!", "set-type", "--output-data-type", "Float32",
                    "!", "reproject", "--dst-crs", "EPSG:3857", "--bbox", listOf(low.x, low.y, high.x, high.y).joinToString(",", transform = ::plainArg),
                    "--size", "$columns,$lines", "--resampling", "bilinear", "--dst-nodata", NOTHING,
                    "!", "write", "--output-format", "GTiff", part.path,
                ))
                // Said of the source: whether the part still says so depends on GDAL.
                val band = band(raster, false) ?: return null
                val scale = number(band, "scale")?.takeIf { it != 0.0 } ?: 1.0
                val offset = number(band, "offset") ?: 0.0
                val found = band(part, true) ?: return null
                // All of it without data: nothing to draw there.
                val (min, max) = (number(found, "computedMin") ?: return null) to (number(found, "computedMax") ?: return null)
                val (lowest, highest) = Contours.heights(min, max, scale, offset)
                val interval = ScreenContours.interval(zoom, lowest, highest)
                if (Contours.levels(lowest, highest, interval) == 0L) return ContoursInView(interval, emptyList())
                val (every, from) = Contours.stored(interval, scale, offset)
                val made = File(work, "contours.gpkg")
                gdal(contourArgs(part, every, from, "height", made, "contour"))
                val drawn = VectorDataset.open(made.path).use { Json.parseToJsonElement(it.features("contour")).jsonArray }
                LongWork.check()
                return ContoursInView(interval, drawn.flatMap { f ->
                    val stored = ((f.jsonObject["properties"] as? JsonObject)?.get("height") as? JsonPrimitive)?.doubleOrNull ?: return@flatMap emptyList()
                    val height = Math.round((stored * scale + offset) / interval) * interval
                    Shapes.lines(f.jsonObject["geometry"] as? JsonObject).filter { it.size > 1 }.map { line -> ContourLine(height, line.map { ScreenContours.fromMercator(it.x, it.y) }) }
                })
            } finally {
                work.deleteRecursively()
            }
        }

        private fun band(file: File, look: Boolean): JsonObject? {
            val args = listOfNotNull("raster", "info", "--format", "json", "--mm".takeIf { look }, file.path).toTypedArray()
            return (Json.parseToJsonElement(gdal(args)).jsonObject["bands"] as? JsonArray)?.firstOrNull() as? JsonObject
        }

        private fun number(o: JsonObject, key: String): Double? = (o[key] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.takeIf(Double::isFinite)

        // No height anywhere, stored or not.
        private const val NOTHING = "-3.0e38"
    }
}
