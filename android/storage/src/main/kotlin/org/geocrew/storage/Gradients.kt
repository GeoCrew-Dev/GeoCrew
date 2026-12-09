package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType
import kotlin.math.round

/**
 * The names, in [language], of the fields of a line's gradient: the height at
 * its start and at its end, the rise from one to the other, its length in
 * metres and its mean grade in percent; numbered against [taken] and each other.
 */
fun gradientFields(language: String, taken: Collection<String>): List<String> {
    val names = if (language == "zh") {
        listOf("起点高程", "终点高程", "高差", "长度_米", "平均坡度_百分比")
    } else {
        listOf("start_height", "end_height", "rise", "length_m", "grade_pct")
    }
    val used = taken.toMutableSet()
    return names.map { freeField(it, used).also { used += it } }
}

/**
 * Adds to [project] a new layer [name]: a copy of each saved line of [layer],
 * with its values and the heights of raster [raster] (a single band of
 * heights in metres, such as a DEM) at its start and its end (the first point
 * of its first part, the last of its last; the pixel each lies in), the rise
 * from start to end (below 0 when it falls), its length in metres and its
 * mean grade (the rise over the length, in percent), in fields named in
 * [language]. A height off the raster or where it has no data is empty, and
 * so are the rise and grade then. The length is measured in a projection
 * centred on the layer. Like an imported layer it is saved at once and not
 * undone; the raster's file is only read. Gives the layer and how many lines
 * got no rise. Throws [NotLines] for a layer that holds no lines,
 * [NotHeights] for a raster of colours, [NoCrs] when either does not say
 * where it is and [NothingToBuffer] for a layer with no line.
 */
fun gradientLayer(project: Project, layer: String, raster: String, name: String, language: String): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val found = project.rasters.firstOrNull { it.name == raster } ?: throw IllegalArgumentException("there is no raster $raster")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("LINE" !in own.geometry?.uppercase().orEmpty()) throw NotLines("$layer holds no lines")
    if (!heights(found.info)) throw NotHeights("$raster is not a single band of heights")
    val store = project.target(layer).store
    val features = store.features()
    val placed = features.filter { it.geometry != null }
    val (longitude, latitude) = middleOf(Crs.transform(placed.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no line")
    val metric = localMetres(longitude, latitude)
    val lengths = Crs.transform(features.map { it.geometry }, srs, metric).map { g ->
        linesOf(g).filter { it.size >= 2 }.takeIf { it.isNotEmpty() }?.sumOf { planeLength(it) }
    }

    // The start and the end of each line, as drawn, and the heights there.
    val parts = features.map { f -> linesOf(f.geometry).filter { it.isNotEmpty() } }
    val ends = parts.flatMap { p ->
        listOf(p.firstOrNull()?.first()?.let { it[0] to it[1] }, p.lastOrNull()?.last()?.let { it[0] to it[1] })
    }
    val heightsAt = rasterValues(found, srs, ends)

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val (startField, endField, riseField, lengthField, gradeField) = gradientFields(language, kept)
    var leftOut = 0
    val rows = features.mapIndexed { i, f ->
        val start = heightsAt[2 * i]
        val end = heightsAt[2 * i + 1]
        val length = lengths[i]
        val rise = if (start != null && end != null) end - start else null
        if (rise == null) leftOut++
        val grade = if (rise != null && length != null && length > 0) rise / length * 100 else null
        fun number(v: Double?): JsonElement = v?.let { JsonPrimitive(it) } ?: JsonNull
        f.geometry to (
            f.properties.filterKeys { it in kept } + mapOf(
                startField to number(start),
                endField to number(end),
                riseField to number(rise),
                lengthField to number(length?.let { round(it * 100) / 100 }),
                gradeField to number(grade?.let { round(it * 100) / 100 }),
            )
            )
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        for (n in listOf(startField, endField, riseField, lengthField, gradeField)) add(buildJsonObject { put("name", n); put("type", "real") })
    }.toString()
    return importRows(project, own.geometry ?: "MULTILINESTRING", srs, described, rows, name) to leftOut
}
