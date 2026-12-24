package org.geocrew.storage

import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.edit.Positions
import org.geocrew.core.project.Beijing54
import org.geocrew.core.project.Datums
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.OwnShifts
import org.geocrew.core.project.Places
import org.geocrew.core.project.Shapes
import org.geocrew.nativelib.Coordinates

/**
 * CRSs and coordinates between them (ADR 0015), through GeoCrew-Native's PROJ.
 * A CRS is named as GDAL reads it (EPSG:4549, WKT, a PROJ string); x is the
 * longitude or easting. Call [NativeData.setup] first.
 */
object Crs {
    /** What the map and GNSS give: CGCS2000 longitude and latitude. */
    const val LONGITUDE_LATITUDE = "EPSG:4490"

    private const val WGS84 = "EPSG:4326"

    /** Whether [a] and [b] name the same CRS as written; different spellings of one CRS count as different. */
    fun same(a: String?, b: String?): Boolean = a.equals(b, ignoreCase = true)

    /**
     * Whether what is in [srs] can be put on the map: it can be turned into longitude and latitude. Not so
     * for a site's own grid that does not say where on the earth it lies (MapInfo's "NonEarth", a drawing's), nor for another planet.
     */
    fun onEarth(srs: String): Boolean = same(srs, LONGITUDE_LATITUDE) || runCatching { convert(srs, LONGITUDE_LATITUDE, doubleArrayOf(0.0, 0.0)) }.isSuccess

    /**
     * Whether [geometry], in longitude and latitude, lies on the earth. One that does not has metres where degrees
     * should be, as a file whose coordinate system was set wrong does: the map cannot go there, and ends the app if made to.
     */
    fun onEarth(geometry: JsonObject): Boolean {
        fun on(x: Double, y: Double) = y in -90.0..90.0 && x in -360.0..360.0
        fun all(e: JsonElement?): Boolean {
            val array = e as? JsonArray ?: return true
            Positions.of(array)?.let { packed -> return packed.indices.all { on(packed.x(it), packed.y(it)) } }
            val x = array.firstOrNull() as? JsonPrimitive ?: return array.all(::all)
            // What is no position is not a place off the earth either.
            return on(x.doubleOrNull ?: return true, (array.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return true)
        }
        return all(geometry["coordinates"]) && (geometry["geometries"] as? JsonArray).orEmpty().all { it !is JsonObject || onEarth(it) }
    }

    /** Where [geometries], on the map (longitude and latitude), lie of the places Beijing 1954 is known in; null when they are not in [srs] on it, or there are none. */
    fun lieOnBeijing54(srs: String, geometries: List<JsonObject?>): Beijing54.Lie? {
        if (OwnShifts.has(srs) || !Beijing54.on(nameOf(srs))) return null
        return geometries.mapNotNull { g -> Beijing54.lie(Places.positions(g).map { Shapes.Xy(it.first, it.second) }) }.reduceOrNull(Beijing54.Lie::plus)
    }

    /** What [srs] is: its name, id, whether geographic or projected, and unit. Throws for a CRS GDAL does not know. */
    fun describe(srs: String): JsonObject = Json.parseToJsonElement(Coordinates.describe(srs)).jsonObject

    /** The names of the CRSs asked about so far ([describe]); one GDAL does not know is asked about again. A project has a few. */
    private val names = ConcurrentHashMap<String, String>()

    /** The name of [srs] ("CGCS2000 / 3-degree Gauss-Kruger CM 114E"); null for one GDAL does not know. */
    fun nameOf(srs: String): String? =
        names[srs] ?: (runCatching { describe(srs)["name"] }.getOrNull() as? JsonPrimitive)?.contentOrNull?.also { names[srs] = it }

    /** [xy] through PROJ, by way of WGS 84 where PROJ would leave a datum's shifts out ([OwnShifts], [Datums.byWgs84]). */
    private fun convert(from: String, to: String, xy: DoubleArray): DoubleArray {
        val round = if (OwnShifts.has(from) || OwnShifts.has(to)) OwnShifts.byWgs84(from, to) else Datums.byWgs84(nameOf(from), nameOf(to))
        if (!round) return Coordinates.transform(from, to, xy)
        // A datum the database has nothing for comes as it does onto the map: by CGCS2000. Beijing 1954 has something, for some places.
        fun rough(srs: String) = !OwnShifts.has(srs) && Datums.rough(nameOf(srs)) != null && !Beijing54.on(nameOf(srs))
        val way = listOfNotNull(from, LONGITUDE_LATITUDE.takeIf { rough(from) }, WGS84, LONGITUDE_LATITUDE.takeIf { rough(to) }, to)
        return way.zipWithNext().fold(xy) { at, (a, b) -> if (a == WGS84) fromWgs84(b, at) else Coordinates.transform(a, b, at) }
    }

    /**
     * [xy] in longitude and latitude on WGS 84 as [to] has it, so that it comes back to the same place. PROJ turns a
     * datum's shifts round with the small angles' signs changed, some millimetres off, and a line would creep each time
     * one of its corners is moved on the map: what is left when it is taken back is made up for.
     */
    private fun fromWgs84(to: String, xy: DoubleArray): DoubleArray {
        val there = Coordinates.transform(WGS84, to, xy)
        if (!OwnShifts.has(to) && Datums.asWgs84(nameOf(to))) return there
        val back = Coordinates.transform(to, WGS84, there)
        // Farther off than about a metre it is not that: PROJ took another of the datum's shifts for the way back.
        fun left(i: Int) = (xy[i] - back[i]).takeIf { kotlin.math.abs(it) < 1e-5 } ?: 0.0
        val again = Coordinates.transform(WGS84, to, DoubleArray(xy.size) { xy[it] + left(it) })
        return DoubleArray(xy.size) { i -> again[i].takeIf { it.isFinite() } ?: there[i] }
    }

    /** [xy] (x0, y0, x1, y1, ...) from [from] to [to]; NaN for a pair PROJ cannot transform. */
    fun transform(from: String, to: String, xy: DoubleArray): DoubleArray =
        Across180.east(if (same(from, to)) xy.copyOf() else convert(from, to, xy), to)

    /**
     * [geometries] (GeoJSON of any type, or null) from [from] to [to], in one
     * batch; a third coordinate, such as elevation, stays as it was, and what
     * is packed ([Positions]) stays packed. A geometry with a position PROJ
     * cannot transform comes back as null.
     */
    fun transform(geometries: List<JsonObject?>, from: String, to: String): List<JsonObject?> {
        if (same(from, to)) return geometries
        var xy = DoubleArray(256)
        var n = 0
        fun put(x: Double, y: Double) {
            if (n + 2 > xy.size) xy = xy.copyOf(xy.size * 2)
            xy[n++] = x
            xy[n++] = y
        }
        fun collect(e: JsonElement?) {
            val array = e as? JsonArray ?: return
            if (array.firstOrNull() is JsonPrimitive) {
                put((array[0] as JsonPrimitive).doubleOrNull ?: Double.NaN, (array.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: Double.NaN)
                return
            }
            val packed = Positions.of(array) ?: return array.forEach(::collect)
            for (i in packed.indices) put(packed.x(i), packed.y(i))
        }
        // A collection's positions are in its geometries.
        fun collectGeometry(g: JsonObject?) {
            collect(g?.get("coordinates"))
            (g?.get("geometries") as? JsonArray)?.forEach { collectGeometry(it as? JsonObject) }
        }
        for (g in geometries) {
            LongWork.check()
            collectGeometry(g)
        }
        val moved = Across180.east(convert(from, to, xy.copyOf(n)), to)
        var next = 0
        var lost = false
        fun rebuild(e: JsonElement): JsonElement {
            val array = e as? JsonArray ?: return e
            if (array.firstOrNull() is JsonPrimitive) {
                val x = moved[next]
                val y = moved[next + 1]
                next += 2
                if (!x.isFinite() || !y.isFinite()) lost = true
                return JsonArray(listOf(JsonPrimitive(x), JsonPrimitive(y)) + array.drop(2))
            }
            val packed = Positions.of(array) ?: return JsonArray(array.map(::rebuild))
            val end = next + 2 * packed.size
            if ((next..<end).any { !moved[it].isFinite() }) lost = true
            return JsonArray(packed.movedTo(moved, next)).also { next = end }
        }
        fun rebuildGeometry(g: JsonObject): JsonObject {
            var out: Map<String, JsonElement> = g
            g["coordinates"]?.let { out = out + ("coordinates" to rebuild(it)) }
            (g["geometries"] as? JsonArray)?.let { parts -> out = out + ("geometries" to JsonArray(parts.map { (it as? JsonObject)?.let(::rebuildGeometry) ?: it })) }
            return JsonObject(out)
        }
        return geometries.map { g ->
            if (g == null) return@map null
            LongWork.check()
            lost = false
            val rebuilt = rebuildGeometry(g)
            if (lost) null else rebuilt
        }
    }
}
