package org.geocrew.android.walk

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.nativelib.GeoCrewNative
import org.geocrew.storage.ImportActions
import org.geocrew.storage.Projects
import org.geocrew.storage.RasterActions
import org.geocrew.storage.Workspace

/**
 * A project with something of everything in it, made up, for walks that need more than an empty one: 24 outcrops with
 * attitudes, a fault and a road that bend, three units of rock (one with a hole, one in two parts), and a DEM. Two of the
 * outcrops are awkward: one has a very long name and no attitude, one has no place at all.
 */
class Sample(val chinese: Boolean) {
    val project = if (chinese) "北坡测区" else "North slope"
    val points = if (chinese) "露头" else "Outcrops"
    val lines = if (chinese) "断层和路" else "Faults and roads"
    val areas = if (chinese) "地层" else "Units"
    val dem = "DEM"

    /** The first outcrop, by name; tap it on the map at [LONGITUDE], [LATITUDE]. */
    val firstPoint = "D001"

    private val name = if (chinese) "点名" else "Name"
    private val rock = if (chinese) "岩性" else "Rock"
    private val direction = if (chinese) "倾向" else "Dip direction"
    private val dip = if (chinese) "倾角" else "Dip"
    private val note = if (chinese) "描述" else "Description"
    private val rocks = if (chinese) listOf("花岗岩", "片麻岩", "灰岩") else listOf("Granite", "Gneiss", "Limestone")

    /** Makes the project with [walk]'s actions, and closes it again: it is on a card at home. */
    fun make(walk: Walk) {
        val language = if (chinese) "zh" else "en"
        walk.act(Workspace.CREATE, """{"name": "$project", "language": "$language"}""")
        val folder = File(walk.projects, Projects.IMPORTS).apply { mkdirs() }
        // The last imported is drawn over the others.
        val ground = File(folder, "$dem.tif")
        writeDem(ground)
        walk.act(RasterActions.ADD, buildJsonObject { put("path", ground.path); put("name", dem) }.toString())
        walk.act(RasterActions.DISPLAY, """{"name": "$dem", "render": "hillshade"}""")
        for ((layer, features) in listOf(areas to unitsOfRock(), lines to faultAndRoad(), points to outcrops())) {
            val file = File(folder, "$layer.geojson").apply { writeText(collection(features)) }
            walk.act(ImportActions.IMPORT, buildJsonObject { put("path", file.path) }.toString())
        }
        walk.act(
            Workspace.LAYER_STYLE,
            """{"layer": "$areas", "style": {"field": "$rock", "fill": 0.35, "classes": [{"value": "${rocks[0]}", "color": "#e57373"},
                {"value": "${rocks[1]}", "color": "#9575cd"}, {"value": "${rocks[2]}", "color": "#4fc3f7"}]}}""",
        )
        walk.act(Workspace.LAYER_STYLE, """{"layer": "$points", "style": {"color": "#fdd835", "size": 7, "label": "$name", "attitude": true}}""")
        walk.act(Workspace.CLOSE)
    }

    private fun outcrops(): List<JsonElement> = List(24) { i ->
        val (row, column) = i / 6 to i % 6
        val place: JsonElement = if (i == 23) JsonNull else point(LONGITUDE + column * 0.006 + 0.001 * sin(i * 2.0), LATITUDE + row * 0.006 + 0.001 * cos(i * 3.0) - 0.001)
        feature(
            place,
            name to JsonPrimitive(
                when (i) {
                    22 -> if (chinese) "北坡三号沟口公路转弯处的大露头，雨后重新看过一遍" else "The big outcrop where the road bends at the mouth of gully three, seen again after rain"
                    else -> "D%03d".format(i + 1)
                },
            ),
            rock to JsonPrimitive(rocks[i % 3]),
            direction to if (i == 22) JsonNull else JsonPrimitive((i * 37) % 360),
            dip to if (i == 22) JsonNull else JsonPrimitive(15 + (i * 11) % 70),
            note to if (i % 4 == 0) JsonNull else JsonPrimitive(if (chinese) "层理清楚，节理两组" else "Clear bedding, two sets of joints"),
        )
    }

    private fun faultAndRoad(): List<JsonElement> = listOf(
        feature(
            line(List(14) { LONGITUDE - 0.004 + it * 0.003 to LATITUDE + 0.004 + 0.002 * sin(it.toDouble()) + it * 0.0009 }),
            name to JsonPrimitive(if (chinese) "北坡断层" else "North slope fault"),
        ),
        feature(
            line(List(20) { LONGITUDE - 0.002 + it * 0.0018 + 0.0012 * cos(it * 0.9) to LATITUDE - 0.003 + it * 0.0013 }),
            name to JsonPrimitive(if (chinese) "上山路" else "Road up"),
        ),
    )

    private fun unitsOfRock(): List<JsonElement> {
        val (x, y) = LONGITUDE - 0.005 to LATITUDE - 0.005
        val hole = box(x + 0.006, y + 0.004, 0.004, 0.003).reversed()
        return listOf(
            feature(polygons(listOf(listOf(box(x, y, 0.018, 0.012), hole))), rock to JsonPrimitive(rocks[0])),
            feature(polygons(listOf(listOf(box(x + 0.018, y, 0.02, 0.012)))), rock to JsonPrimitive(rocks[1])),
            feature(polygons(listOf(listOf(box(x, y + 0.012, 0.015, 0.014)), listOf(box(x + 0.022, y + 0.014, 0.014, 0.012)))), rock to JsonPrimitive(rocks[2])),
        )
    }

    private fun collection(features: List<JsonElement>): String = buildJsonObject {
        put("type", "FeatureCollection")
        putJsonArray("features") { features.forEach { add(it) } }
    }.toString()

    private fun feature(geometry: JsonElement, vararg values: Pair<String, JsonElement>): JsonElement = buildJsonObject {
        put("type", "Feature")
        put("geometry", geometry)
        putJsonObject("properties") { values.forEach { (k, v) -> put(k, v) } }
    }

    private fun point(x: Double, y: Double): JsonElement = buildJsonObject {
        put("type", "Point")
        putJsonArray("coordinates") { add(x); add(y) }
    }

    private fun line(places: List<Pair<Double, Double>>): JsonElement = buildJsonObject {
        put("type", "LineString")
        put("coordinates", places(places))
    }

    private fun polygons(parts: List<List<List<Pair<Double, Double>>>>): JsonElement = buildJsonObject {
        put("type", "MultiPolygon")
        putJsonArray("coordinates") {
            for (rings in parts) add(buildJsonArray { for (ring in rings) add(places(ring)) })
        }
    }

    private fun places(places: List<Pair<Double, Double>>): JsonElement = buildJsonArray {
        for ((x, y) in places) add(buildJsonArray { add(x); add(y) })
    }

    private fun box(x: Double, y: Double, w: Double, h: Double) = listOf(x to y, x + w to y, x + w to y + h, x to y + h, x to y)

    // 200 by 160 pixels of heights: a ridge, a hill and a gully, 600 to 1200 m.
    private fun writeDem(file: File) {
        val (width, height) = 200 to 160
        val bytes = ByteBuffer.allocate(4 * width * height).order(ByteOrder.LITTLE_ENDIAN)
        for (l in 0 until height) for (c in 0 until width) {
            val hill = 260 * exp(-(hypot(c - 130.0, l - 60.0) / 38).let { it * it })
            val ridge = 180 * exp(-((l - 40 - 14 * sin(c / 22.0)) / 26).let { it * it })
            val gully = -90 * exp(-((c - 70 - 9 * sin(l / 13.0)) / 9).let { it * it })
            bytes.putFloat(((700 + (height - l) * 1.4 + hill + ridge + gully) * 10).roundToInt() / 10f)
        }
        val raw = File(file.parentFile, "heights.raw").apply { writeBytes(bytes.array()) }
        val vrt = File(file.parentFile, "heights.vrt").apply {
            writeText(
                """<VRTDataset rasterXSize="$width" rasterYSize="$height"><SRS>EPSG:4326</SRS><GeoTransform>${LONGITUDE - 0.012}, 0.0003, 0, ${LATITUDE + 0.036}, 0, -0.0003</GeoTransform>""" +
                    """<VRTRasterBand dataType="Float32" band="1" subClass="VRTRawRasterBand"><SourceFilename relativeToVRT="1">${raw.name}</SourceFilename>""" +
                    """<ImageOffset>0</ImageOffset><PixelOffset>4</PixelOffset><LineOffset>${4 * width}</LineOffset><ByteOrder>LSB</ByteOrder></VRTRasterBand></VRTDataset>""",
            )
        }
        GeoCrewNative.run(arrayOf("raster", "convert", "--of", "GTiff", vrt.path, file.path))
        raw.delete()
        vrt.delete()
    }

    companion object {
        /** Where the first outcrop is. */
        const val LONGITUDE = 108.75
        const val LATITUDE = 34.0
    }
}
