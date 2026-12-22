package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Areas
import org.geocrew.core.project.FieldStats
import org.geocrew.core.project.Geodesic
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.mapCounted

/**
 * What field [field] of the saved features of [layer] comes to
 * ([FieldStats], with the [top] most common values). Refused ([MissingField]) for a field the layer lacks.
 */
fun fieldStatsOf(project: Project, layer: String, field: String, top: Int = FieldStats.COMMON): FieldStats {
    project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val store = project.target(layer).store
    if (store.fields.none { it.name == field }) throw MissingField("$layer has no field $field")
    return FieldStats.of(savedFeatures(project, layer).map { it.properties[field] }, top)
}

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] with
 * their values and shapes, and new fields for what each measures (names in
 * the phone's language, numbered past any the layer has): a point's x and y
 * in the layer's own coordinates (a multipoint gets none); a line's length;
 * an area's area (holes taken off) and perimeter (holes' edges too). Lengths
 * are geodesic on WGS84 ([Geodesic]), areas on the sphere of the same area
 * by authalic latitude ([Areas]), whatever the layer's CRS. A feature with no
 * shape (why: empty) or one PROJ cannot take to longitude and latitude (why:
 * not_transformed) is copied with the new fields empty and counted.
 */
fun measureLayer(project: Project, layer: String, name: String): Made {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    val features = savedFeatures(project, layer)
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val declared = own.geometry?.uppercase().orEmpty()
    val any = "POINT" !in declared && "LINE" !in declared && "POLYGON" !in declared
    val zh = chinese()
    val taken = fields.map { it.name }.toMutableSet()
    fun field(english: String, chinese: String) = Shapes.freeName(if (zh) chinese else english, taken).also { taken += it }
    val point = "POINT" in declared || any
    val line = "LINE" in declared || any
    val area = "POLYGON" in declared || any
    val x = if (point) field("x", "X") else null
    val y = if (point) field("y", "Y") else null
    val length = if (line) field("length_m", "长度_米") else null
    val areaField = if (area) field("area_m2", "面积_平方米") else null
    val perimeter = if (area) field("perimeter_m", "周长_米") else null
    val lonLat = Crs.transform(features.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE)
    var empty = 0
    var lost = 0
    val names = fields.map { it.name }.toSet()
    val rows = features.mapCounted { i, f ->
        val values = LinkedHashMap<String, JsonElement>(f.properties.filterKeys { it in names })
        val g = lonLat[i]
        when {
            f.geometry == null || Shapes.points(f.geometry).isEmpty() && Shapes.lines(f.geometry).isEmpty() && Shapes.areas(f.geometry).isEmpty() -> empty++
            g == null -> lost++
            else -> {
                // x and y are the layer's own, so a point in a projected layer reads as the layer does.
                val here = Shapes.points(f.geometry)
                if (x != null && here.size == 1 && (f.geometry!!["type"] as? JsonPrimitive)?.content == "Point") {
                    values[x] = JsonPrimitive(Across180.written(here[0].x, srs))
                    values[y!!] = JsonPrimitive(here[0].y)
                }
                val lines = Shapes.lines(g)
                if (length != null && lines.isNotEmpty()) values[length] = JsonPrimitive(lines.sumOf { Geodesic.length(it) })
                val areas = Shapes.areas(g)
                if (areaField != null && areas.isNotEmpty()) {
                    values[areaField] = JsonPrimitive(areas.sumOf { Areas.area(it) })
                    values[perimeter!!] = JsonPrimitive(areas.sumOf { rings -> rings.sumOf { Geodesic.length(it) } })
                }
            }
        }
        for (k in listOfNotNull(x, y, length, areaField, perimeter)) values.putIfAbsent(k, JsonNull)
        f.geometry to values
    }
    val added = listOfNotNull(x, y, length, areaField, perimeter).map { Field(it, FieldType.REAL) }
    val why = if (empty > 0) ToolResult.EMPTY else if (lost > 0) ToolResult.NOT_TRANSFORMED else null
    return Made(importRows(project, own.geometry ?: "GEOMETRY", srs, fields + added, rows, name), empty + lost, why)
}
