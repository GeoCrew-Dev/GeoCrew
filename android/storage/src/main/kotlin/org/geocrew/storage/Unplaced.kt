package org.geocrew.storage

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.packedFeatures
import org.geocrew.core.project.CrsGuess
import org.geocrew.nativelib.VectorDataset

/**
 * The layers of a file that do not say where on the earth they are, as a
 * Shapefile without its .prj or a drawing: what their coordinates look like
 * ([CrsGuess]), and enough of their shapes to see on a small map where a
 * coordinate system would put them.
 */
internal object Unplaced {
    // So many features show where a layer lies; more are not looked at.
    private const val SHAPES = 400
    private const val CORNERS = 40

    /** One layer: a position in the middle of its features', and its [shapes], each a part of a feature as x, y, x, y, .... */
    private class Look(val layer: String, val x: Double, val y: Double, val guess: CrsGuess, val shapes: List<DoubleArray>)

    /**
     * Whether layer [about], as file.probe gives it, says where on the earth it
     * is: not one of a place's own coordinates, tied to nothing, as MapInfo's
     * NonEarth and a drawing's are. The probe misses some that do (a MapInfo
     * file's, now and then): [srsOf] asks the layer itself.
     */
    fun placed(about: JsonObject): Boolean = (about["crs"] as? JsonObject)?.let { it.text("projected") == "true" || it.text("geographic") == "true" } == true

    /** The CRS layer [layer] of [source] says it is in; null when it says none, or one that is nowhere on the earth. */
    fun srsOf(source: VectorDataset, layer: String): String? {
        val info = Json.parseToJsonElement(source.layerInfo(layer)).jsonObject
        // A GeoPackage has these for a layer without any, as the copy of a Shapefile without one gets.
        return info.text("srs")?.takeIf { srs -> srs.isNotBlank() && "\"Undefined " !in srs && Crs.onEarth(srs) }
    }

    /**
     * What layers [layers] of [file], as [read] by the probe, may be in: {"groups": [{"layers", "x", "y", "kind", "zone",
     * "width", "wide", "swapped", "mercator_too", "guesses": [srs], "shapes": [[x, y, x, y, ...]]}], "project": [longitude, latitude]}, the last
     * where [project]'s own data lie. Those alike are one group:
     * they are asked about once.
     */
    fun look(file: File, read: JsonObject, layers: List<String>, project: Project?): JsonObject {
        val folders = if (ImportActions.isZip(file)) ZippedShapefiles.folders(file).associateBy { it.path } else emptyMap()
        val about = (read["layers"] as? JsonArray).orEmpty().map { it.jsonObject }.associateBy { it.text("name") }
        val looks = ArrayList<Look>()
        for ((path, there) in layers.mapNotNull(about::get).groupBy { l -> l.text("folder")?.let { folders[it]?.gdalPath(file) } ?: ImportActions.gdalPath(file) }) {
            VectorDataset.open(path, update = false, wal = false).use { source ->
                for (l in there) {
                    val own = l.text("in_zip") ?: l.text("name").orEmpty()
                    if (srsOf(source, own) == null) looks += lookAt(source, l.text("name").orEmpty(), own, l.text("features")?.toLongOrNull(), read.text("driver"))
                }
            }
        }
        return buildJsonObject {
            runCatching { project?.middle() }.getOrNull()?.let { (longitude, latitude) -> putJsonArray("project") { add(longitude); add(latitude) } }
            putJsonArray("groups") {
                // Those whose features go so far that their zones must be wide, and those whose do not, may be of one survey.
                val (lying, empty) = looks.partition { it.shapes.isNotEmpty() }
                val groups = lying.groupBy { it.guess.copy(wide = false, mercatorToo = false) }.toList().ifEmpty { if (empty.isEmpty()) emptyList() else listOf(empty.first().guess to emptyList()) }
                // Those with nothing in them go with the first: there is nothing to ask of them.
                for ((guess, alike) in groups.mapIndexed { i, (guess, alike) -> guess to if (i == 0) alike + empty else alike }) addJsonObject {
                    val wide = alike.any { it.guess.wide }
                    val mercator = alike.any { it.guess.mercatorToo }
                    putJsonArray("layers") { alike.forEach { add(it.layer) } }
                    // The first with anything in it says how they look.
                    val first = alike.first()
                    put("x", JsonPrimitive(first.x.takeIf { it.isFinite() }))
                    put("y", JsonPrimitive(first.y.takeIf { it.isFinite() }))
                    put("kind", guess.kind.name.lowercase())
                    put("zone", guess.zone)
                    put("width", guess.width)
                    put("wide", wide)
                    put("swapped", guess.swapped)
                    put("mercator_too", mercator)
                    putJsonArray("guesses") { guessed(guess.copy(wide = wide, mercatorToo = mercator)).forEach { add(it) } }
                    putJsonArray("shapes") {
                        val most = SHAPES / alike.size
                        for (l in alike) for (s in thinned(l.shapes, maxOf(most, 1))) addJsonArray { s.forEach { add(it) } }
                    }
                }
            }
        }
    }

    // Every CRS it may be in, for one who chooses by the list.
    private fun guessed(guess: CrsGuess): List<String> =
        (if (guess.kind == CrsGuess.Kind.UNZONED) guess.datums.flatMap { d -> guess.meridians(d, null).mapNotNull { guess.srs(d, it) } } else guess.datums.mapNotNull { guess.srs(it) }.ifEmpty { listOfNotNull(guess.srs(null)) }) +
            listOfNotNull("EPSG:3857".takeIf { guess.mercatorToo })

    private fun lookAt(source: VectorDataset, name: String, own: String, count: Long?, driver: String?): Look {
        val shapes = features(source, own, count, driver).mapNotNull { it.geometry }.map(::parts).filter { it.isNotEmpty() }
        // One position of each: the middle of those is where the layer is, however far a few of them strayed.
        val firsts = shapes.map { it.first() }
        val x = median(firsts.map { it[0] })
        val y = median(firsts.map { it[1] })
        return Look(name, x, y, CrsGuess.of(x, y), shapes.flatten())
    }

    // Some of the features, from all over the layer: those of a format that finds one by its number are not all read.
    private fun features(source: VectorDataset, layer: String, count: Long?, driver: String?): List<Feature> {
        if (count != null && count > SHAPES * 5 && driver == "ESRI Shapefile") {
            val some = (0 until SHAPES).mapNotNull { i -> source.feature(layer, i * count / SHAPES) }.map { Json.decodeFromString(Feature.serializer(), it) }
            if (some.any { it.geometry != null }) return some
        }
        return thinned(packedFeatures(source.features(layer)).filter { it.geometry != null }, SHAPES)
    }

    /** The parts of [geometry], each its positions, with few enough corners to draw a small picture of. */
    private fun parts(geometry: JsonObject): List<DoubleArray> {
        val parts = ArrayList<DoubleArray>()
        fun walk(e: JsonElement?) {
            val array = e as? JsonArray ?: return
            val first = array.firstOrNull() as? JsonArray
            when {
                first == null -> at(array)?.let { parts.add(it) }
                first.firstOrNull() is JsonPrimitive -> thinned(array, CORNERS).mapNotNull { at(it) }.takeIf { it.isNotEmpty() }?.let { all -> parts.add(DoubleArray(all.size * 2) { all[it / 2][it % 2] }) }
                else -> array.forEach(::walk)
            }
        }
        if (geometry.text("type") == "MultiPoint") (geometry["coordinates"] as? JsonArray).orEmpty().take(CORNERS).mapNotNullTo(parts, ::at) else walk(geometry["coordinates"])
        (geometry["geometries"] as? JsonArray).orEmpty().forEach { g -> parts += parts(g.jsonObject) }
        return parts
    }

    private fun at(position: JsonElement): DoubleArray? {
        val p = position as? JsonArray ?: return null
        val x = (p.getOrNull(0) as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() } ?: return null
        val y = (p.getOrNull(1) as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() } ?: return null
        return doubleArrayOf(x, y)
    }

    // At most [most] of [all], spread over it, with the first and the last.
    private fun <T> thinned(all: List<T>, most: Int): List<T> = if (all.size <= most) all else if (most == 1) all.take(1) else List(most) { all[(it.toLong() * (all.size - 1) / (most - 1)).toInt()] }

    private fun median(values: List<Double>): Double = if (values.isEmpty()) Double.NaN else values.sorted()[(values.size - 1) / 2]

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
}
