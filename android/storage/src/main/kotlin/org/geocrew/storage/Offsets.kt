package org.geocrew.storage

import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * [line] ((x, y) in one plane) moved [by] to its left (as it is drawn; to its
 * right below 0): each segment moved that far square to itself, the moved
 * segments joined where they meet, cut across instead where they would meet
 * more than four times [by] from the bend (a sharp bend) or not at all (the
 * line turning straight back). A place given twice in a row counts once; a
 * line of no length gives none. Bends tighter than [by] may make the line
 * cross itself; a closed line stays open at its start.
 */
fun offsetLine(line: List<DoubleArray>, by: Double): List<DoubleArray> {
    val points = line.fold(mutableListOf<DoubleArray>()) { kept, p ->
        if (kept.isEmpty() || hypot(p[0] - kept.last()[0], p[1] - kept.last()[1]) > 0) kept += p
        kept
    }
    if (points.size < 2) return emptyList()
    val moved = points.zipWithNext { a, b ->
        val length = hypot(b[0] - a[0], b[1] - a[1])
        val nx = -(b[1] - a[1]) / length * by
        val ny = (b[0] - a[0]) / length * by
        doubleArrayOf(a[0] + nx, a[1] + ny) to doubleArrayOf(b[0] + nx, b[1] + ny)
    }
    val out = mutableListOf(moved.first().first)
    for (i in 1 until moved.size) {
        val (a1, b1) = moved[i - 1]
        val (a2, b2) = moved[i]
        val dx1 = b1[0] - a1[0]
        val dy1 = b1[1] - a1[1]
        val dx2 = b2[0] - a2[0]
        val dy2 = b2[1] - a2[1]
        val cross = dx1 * dy2 - dy1 * dx2
        val scale = hypot(dx1, dy1) * hypot(dx2, dy2)
        if (abs(cross) <= 1e-12 * scale) {
            // Straight on, or straight back: the moved segments meet at the bend or not at all.
            out += b1
            if (hypot(a2[0] - b1[0], a2[1] - b1[1]) > 1e-9 * abs(by)) out += a2
            continue
        }
        val t = ((a2[0] - a1[0]) * dy2 - (a2[1] - a1[1]) * dx2) / cross
        val meet = doubleArrayOf(a1[0] + t * dx1, a1[1] + t * dy1)
        val bend = points[i]
        if (hypot(meet[0] - bend[0], meet[1] - bend[1]) > 4 * abs(by)) {
            out += b1
            out += a2
        } else {
            out += meet
        }
    }
    out += moved.last().second
    return out
}

/**
 * Adds to [project] a new layer [name] of lines: each line of each saved line
 * of [layer] (each part on its own) moved [metres] to its left as drawn (to
 * its right below 0; at most [MAX_SHIFT_METRES] either way), such as a line
 * parallel to a traverse or a fault, with the feature's values. Moved in a
 * projection in metres centred on the layer and taken back into its CRS; a
 * third coordinate is not kept. Like an imported layer it is saved at once
 * and not undone. Throws [NotLines] for a layer that holds no lines and
 * [NothingToBuffer] for one with no line of any length.
 */
fun offsetLayer(project: Project, layer: String, metres: Double, name: String): Project.Layer {
    require(metres.isFinite() && metres != 0.0 && abs(metres) <= MAX_SHIFT_METRES) { "move the lines by 0 to $MAX_SHIFT_METRES m, not 0" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("LINE" !in own.geometry?.uppercase().orEmpty()) throw NotLines("$layer holds no lines")
    val store = project.target(layer).store
    val features = store.features().filter { it.geometry != null }
    val (longitude, latitude) = middleOf(Crs.transform(features.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no line")
    val metric = localMetres(longitude, latitude)
    val lines = Crs.transform(features.map { it.geometry }, srs, metric).map { g -> linesOf(g).map { offsetLine(it, metres) }.filter { it.size >= 2 } }
    val made = features.indices.filter { lines[it].isNotEmpty() }
    if (made.isEmpty()) throw NothingToBuffer("$layer has no line of any length")
    val shapes: List<JsonObject?> = made.map { i ->
        buildJsonObject {
            put("type", "MultiLineString")
            put(
                "coordinates",
                buildJsonArray {
                    for (part in lines[i]) add(buildJsonArray { for (p in part) add(buildJsonArray { add(JsonPrimitive(p[0])); add(JsonPrimitive(p[1])) }) })
                },
            )
        }
    }
    val back = Crs.transform(shapes, metric, srs)
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val rows = made.mapIndexed { j, i -> back[j] to features[i].properties.filterKeys { it in kept } }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    return importRows(project, "MULTILINESTRING", srs, described, rows, name)
}
