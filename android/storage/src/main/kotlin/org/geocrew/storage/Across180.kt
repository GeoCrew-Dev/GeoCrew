package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import org.geocrew.core.edit.Positions
import org.geocrew.core.project.Places
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.ProjectFormat.quote

/**
 * Longitudes while a tool works on layers that lie across the 180th meridian.
 * There 179.999 and -179.999 are next to each other, and to whatever
 * calculates with them as plain numbers they are the width of the world
 * apart: a line would go the long way round, a point lie in no area. So for
 * the length of the tool ([within]) every longitude west of Greenwich goes on
 * from 180 instead (-179.999 is 180.001), in all that it reads ([savedFeatures])
 * or takes into longitude and latitude ([Crs.transform]); in what it makes it
 * is written as people write it again ([back], in [takeMade]).
 */
internal object Across180 {
    private val on = ThreadLocal<Boolean>()

    /** Runs [work], a tool on [layers] of [project], with longitudes going on past 180 when the layers lie across it. */
    fun <T> within(project: Project, layers: List<String>, work: () -> T): T {
        if (!across(project, layers)) return work()
        on.set(true)
        try {
            return work()
        } finally {
            on.remove()
        }
    }

    /** Whether the tool at work has longitudes going on past 180. */
    val isOn: Boolean get() = on.get() == true

    /** [geometries], in [srs]: their longitudes going on past 180 when they do ([within]) and [srs] is one of longitude and latitude. */
    fun east(geometries: List<JsonObject?>, srs: String): List<JsonObject?> =
        if (!isOn || !geographic(srs)) geometries else geometries.map { g -> g?.let { moved(it, ::east) } }

    /** As [east], for [xy] (x0, y0, x1, y1, ...), which it changes. */
    fun east(xy: DoubleArray, srs: String): DoubleArray {
        if (isOn && geographic(srs)) for (i in xy.indices step 2) xy[i] = east(xy[i])
        return xy
    }

    /** What a tool made in [srs] as it is to be kept: longitudes past 180 written from -180 on. Null when nothing is to change. */
    fun back(srs: String): ((JsonObject) -> JsonObject)? =
        if (!isOn || !geographic(srs)) null else { g -> moved(g, ::back) }

    /** Longitude [x], of a tool that works in [srs], as people write it. */
    fun written(x: Double, srs: String): Double = if (isOn && geographic(srs)) back(x) else x

    private fun east(x: Double) = if (x < 0) x + 360 else x

    // To a trillionth of a degree, as it was before 360 was added: that costs its last digits.
    private fun back(x: Double) = if (x > 180) Math.round((x - 360) * 1e12) / 1e12 else x

    /** The whole turns, in degrees, that bring longitude [x] nearest to [near]; 0 for one that is no number. */
    fun turn(x: Double, near: Double): Double = if (x.isFinite()) 360 * Math.rint((near - x) / 360) else 0.0

    /** [geometry] with [turn] ([turn]) added to its longitudes. */
    fun turned(geometry: JsonObject, turn: Double): JsonObject = if (turn == 0.0) geometry else moved(geometry) { it + turn }

    /** Whether [srs] is one of longitude and latitude. */
    fun geographic(srs: String): Boolean =
        (runCatching { Crs.describe(srs) }.getOrNull()?.get("geographic") as? JsonPrimitive)?.booleanOrNull == true

    /**
     * Whether [layers] lie across the 180th meridian: some of their features
     * are west of Greenwich, some east, and round Greenwich, between them, more
     * than half the world is empty.
     */
    private fun across(project: Project, layers: List<String>): Boolean {
        var east = Double.POSITIVE_INFINITY // the least longitude from 0 on
        var west = Double.NEGATIVE_INFINITY // the greatest below 0
        for (name in layers.distinct()) {
            val layer = project.layers.firstOrNull { it.name == name } ?: continue
            for (x in longitudes(project, layer)) if (x < 0) west = maxOf(west, x) else east = minOf(east, x)
        }
        return east - west > 180 && east.isFinite() && west.isFinite()
    }

    // Longitudes of [layer] that tell where it lies, the nearest to Greenwich on either side among them.
    private fun longitudes(project: Project, layer: Project.Layer): List<Double> {
        val srs = layer.srs ?: return emptyList()
        // From each shape's box, which its row begins with: the shapes themselves are not read.
        fun boxes(what: String, where: String = ""): Map<String, Double?> = project.data { ds ->
            val column = rows(ds, "SELECT column_name FROM gpkg_geometry_columns WHERE table_name = ${quote(layer.name)}").firstNotNullOfOrNull { it["column_name"] } ?: return@data emptyMap()
            val g = ProjectFormat.identifier(column)
            val box = "SELECT ST_MinX($g) AS a, ST_MaxX($g) AS b, ST_MinY($g) AS c, ST_MaxY($g) AS d FROM ${ProjectFormat.identifier(layer.name)} WHERE $g IS NOT NULL"
            rows(ds, "SELECT $what FROM ($box) $where").firstOrNull().orEmpty().mapValues { (_, v) -> v?.toDoubleOrNull() }
        }
        if (!geographic(srs)) {
            // Taken to longitude and latitude, the corners of the box round them all.
            val all = boxes("MIN(a) AS a, MAX(b) AS b, MIN(c) AS c, MAX(d) AS d")
            val (a, b, c, d) = listOf("a", "b", "c", "d").map { all[it] ?: return emptyList() }
            val corners = runCatching { Crs.transform(srs, Crs.LONGITUDE_LATITUDE, doubleArrayOf(a, c, a, d, b, c, b, d)) }.getOrNull() ?: return emptyList()
            // Of a box as wide as the world, as Web Mercator has across the 180th meridian, they do not tell.
            val across = Places.metresBetween(corners[0], corners[1], corners[6], corners[7])
            return if (across < 2 * Places.MAX_FROM_CENTRE) corners.filterIndexed { i, _ -> i % 2 == 0 } else emptyList()
        }
        val sides = boxes("MIN(CASE WHEN a >= 0 THEN a END) AS east, MAX(CASE WHEN b < 0 THEN b END) AS west, SUM(a < 0 AND b >= 0) AS both")
        val both = (sides["both"] ?: 0.0) > 0
        val found = listOfNotNull(sides["east"], sides["west"])
        // A shape on both sides of Greenwich, or of the 180th meridian: its box does not say which.
        return if (!both) found else found + project.target(layer.name).store.features().flatMap { f -> Places.positions(f.geometry).map { it.first } }
    }

    // [geometry] with each longitude as [change] makes it.
    private fun moved(geometry: JsonObject, change: (Double) -> Double): JsonObject {
        fun positions(e: JsonElement): JsonElement {
            val array = e as? JsonArray ?: return e
            val first = array.firstOrNull()
            if (first is JsonPrimitive && first !is JsonNull) {
                val x = first.doubleOrNull ?: return array
                val now = change(x)
                return if (now == x) array else JsonArray(listOf(JsonPrimitive(now)) + array.drop(1))
            }
            val packed = Positions.of(array) ?: return JsonArray(array.map(::positions))
            val xy = DoubleArray(packed.size * 2) { if (it % 2 == 0) change(packed.x(it / 2)) else packed.y(it / 2) }
            return JsonArray(packed.movedTo(xy, 0))
        }
        var out: Map<String, JsonElement> = geometry
        geometry["coordinates"]?.let { out = out + ("coordinates" to positions(it)) }
        (geometry["geometries"] as? JsonArray)?.let { parts -> out = out + ("geometries" to JsonArray(parts.map { (it as? JsonObject)?.let { g -> moved(g, change) } ?: it })) }
        return JsonObject(out)
    }
}
