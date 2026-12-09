package org.geocrew.storage

import kotlin.math.hypot
import kotlin.math.round
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * How much of [line] ((x, y) in one plane) lies within the area of [area]
 * (GeoJSON in the same plane): each segment cut where it crosses an edge of
 * the area, each piece counted when its middle is within ([inArea]).
 */
fun lengthWithin(line: List<DoubleArray>, area: JsonObject?): Double {
    val edges = linesOf(area).flatMap { it.zipWithNext() }
    var total = 0.0
    for ((a, b) in line.zipWithNext()) {
        val dx = b[0] - a[0]
        val dy = b[1] - a[1]
        val length = hypot(dx, dy)
        if (length == 0.0) continue
        val cuts = mutableListOf(0.0, 1.0)
        for ((c, d) in edges) {
            val ex = d[0] - c[0]
            val ey = d[1] - c[1]
            val across = dx * ey - dy * ex
            if (across == 0.0) continue
            val t = ((c[0] - a[0]) * ey - (c[1] - a[1]) * ex) / across
            val u = ((c[0] - a[0]) * dy - (c[1] - a[1]) * dx) / across
            if (t > 0 && t < 1 && u >= 0 && u <= 1) cuts += t
        }
        cuts.sort()
        for ((from, to) in cuts.zipWithNext()) {
            if (to <= from) continue
            val middle = (from + to) / 2
            if (inArea(doubleArrayOf(a[0] + middle * dx, a[1] + middle * dy), area)) total += (to - from) * length
        }
    }
    return total
}

/** The name of the field of lengths in [language], numbered when [taken] has it. */
fun lineLengthField(language: String, taken: Collection<String>): String = freeField(if (language == "zh") "线长_米" else "line_m", taken)

/**
 * Adds to [project] a new layer [name] of areas: each saved area of [layer],
 * with its values and a field of how many metres (to the centimetre) of the
 * saved lines of [lines] lie within it ([lengthWithin], an area's edges
 * counted too where a layer of areas is given), named in [language]
 * ([lineLengthField]). Measured in a projection in metres centred on the two
 * layers; in the layer's CRS. Like an imported layer it is saved at once and
 * not undone. Throws [NotAreas] for a [layer] of no areas, [NotLines] for a
 * [lines] layer of points and [NothingToBuffer] for a layer with no area with
 * a position.
 */
fun lineLengthLayer(project: Project, layer: String, lines: String, name: String, language: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val by = project.layers.firstOrNull { it.name == lines } ?: throw IllegalArgumentException("there is no layer $lines")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val lineSrs = by.srs ?: throw NoCrs("$lines does not say its CRS")
    if ("POLYGON" !in own.geometry?.uppercase().orEmpty()) throw NotAreas("$layer holds no areas")
    if ("POINT" in by.geometry?.uppercase().orEmpty() || by.geometry.isNullOrBlank()) throw NotLines("$lines holds no lines")
    val store = project.target(layer).store
    val areas = store.features().filter { it.geometry != null }
    if (areas.isEmpty()) throw NothingToBuffer("$layer has no area with a position")
    val lineGeometries = project.target(lines).store.features().map { it.geometry }.filterNotNull()
    val inDegrees = Crs.transform(areas.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE) +
        Crs.transform(lineGeometries, lineSrs, Crs.LONGITUDE_LATITUDE)
    val (longitude, latitude) = middleOf(inDegrees) ?: throw NothingToBuffer("$layer has no area with a position")
    val metric = localMetres(longitude, latitude)
    val inMetres = Crs.transform(areas.map { it.geometry }, srs, metric)
    val measured = Crs.transform(lineGeometries, lineSrs, metric).flatMap { linesOf(it) }
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val length = lineLengthField(language, kept)
    val rows = areas.mapIndexed { i, f ->
        val metres = measured.sumOf { lengthWithin(it, inMetres[i]) }
        f.geometry to (f.properties.filterKeys { it in kept } + mapOf<String, JsonElement>(length to JsonPrimitive(round(metres * 100) / 100)))
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", length); put("type", "real") })
    }.toString()
    return importRows(project, own.geometry ?: "MULTIPOLYGON", srs, described, rows, name)
}
