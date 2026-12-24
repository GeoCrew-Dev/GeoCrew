package org.geocrew.core.project.sample

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * What the sample project holds, for someone who opens GeoCrew for the first time and has nothing of their own to look at:
 * a small made-up valley with outcrops and their attitudes, springs, a fault and a path, three units of rock, and its
 * heights. None of it was measured anywhere. In Chinese or in English.
 */
class SampleData(private val chinese: Boolean) {
    /** A layer of it: its [name] and its features as GeoJSON in longitude and latitude. */
    data class Layer(val name: String, val geoJson: JsonObject)

    private fun say(zh: String, en: String) = if (chinese) zh else en

    val project = say("示例工程", "Sample project")
    val name = say("点名", "Name")
    val rock = say("岩性", "Rock")
    private val dipDirection = say("倾向", "Dip direction")
    private val dip = say("倾角", "Dip")
    private val note = say("描述", "Description")
    private val flow = say("流量", "Flow (L/s)")

    /** The kinds of rock, oldest first, as the units and the outcrops name them. */
    val rocks = listOf(say("花岗岩", "Granite"), say("砂岩", "Sandstone"), say("灰岩", "Limestone"))

    val outcrops: Layer = Layer(
        say("露头", "Outcrops"),
        collection(
            List(12) { i ->
                val (row, column) = i / 4 to i % 4
                val y = 0.003 + row * 0.0065 + 0.0008 * cos(i * 3.0)
                feature(
                    point(0.003 + column * 0.0065 + 0.0009 * sin(i * 2.0), y),
                    name to JsonPrimitive("D%03d".format(i + 1)),
                    // As the unit it stands in.
                    rock to JsonPrimitive(rocks[if (y < SANDSTONE) 0 else if (y < LIMESTONE) 1 else 2]),
                    // Beds that dip to the north-east, steeper by the fault.
                    dipDirection to JsonPrimitive(38 + (i * 7) % 19),
                    dip to JsonPrimitive(24 + (i * 11) % 31),
                    note to JsonPrimitive(if (i % 3 == 0) say("层理清楚，节理两组", "Clear bedding, two sets of joints") else say("风化较强", "Much weathered")),
                )
            },
        ),
    )

    val springs: Layer = Layer(
        say("泉点", "Springs"),
        collection(
            listOf(
                feature(point(0.0125, SANDSTONE + 0.0002), name to JsonPrimitive("Q1"), flow to JsonPrimitive(0.8), note to JsonPrimitive(say("沿接触带出水", "Comes out along the contact"))),
                feature(point(0.0208, LIMESTONE - 0.0003), name to JsonPrimitive("Q2"), flow to JsonPrimitive(2.4), note to JsonPrimitive(say("断层旁，常年有水", "By the fault, all the year round"))),
            ),
        ),
    )

    val lines: Layer = Layer(
        say("断层和路", "Fault and path"),
        collection(
            listOf(
                feature(line(List(12) { 0.017 + it * 0.0006 + 0.0004 * sin(it * 1.3) to it * 0.0019 }), name to JsonPrimitive(say("沟口断层", "Gully fault"))),
                feature(line(List(16) { 0.001 + it * 0.0016 to 0.0015 + it * 0.001 + 0.0015 * sin(it * 0.8) }), name to JsonPrimitive(say("上山路", "Path up"))),
            ),
        ),
    )

    val units: Layer = Layer(
        say("地层", "Units"),
        collection(
            listOf(0.0 to SANDSTONE, SANDSTONE to LIMESTONE, LIMESTONE to TOP).mapIndexed { i, (from, to) ->
                // The contacts wave; the outer edge is straight. Both units have the same points along a contact, so no gap opens.
                val below = contact(from)
                val above = contact(to).reversed()
                feature(polygon(below + above + below.first()), rock to JsonPrimitive(rocks[i]))
            },
        ),
    )

    private fun contact(y: Double): List<Pair<Double, Double>> = List(14) { val x = it * EAST / 13; x to if (y == 0.0 || y == TOP) y else y + 0.0007 * sin(x / EAST * 2 * PI) }

    private fun collection(features: List<JsonElement>) = buildJsonObject {
        put("type", "FeatureCollection")
        putJsonArray("features") { features.forEach { add(it) } }
    }

    private fun feature(geometry: JsonElement, vararg values: Pair<String, JsonElement>) = buildJsonObject {
        put("type", "Feature")
        put("geometry", geometry)
        putJsonObject("properties") { values.forEach { (k, v) -> put(k, v) } }
    }

    private fun place(x: Double, y: Double): JsonArray = buildJsonArray { add(rounded(LONGITUDE + x)); add(rounded(LATITUDE + y)) }

    private fun point(x: Double, y: Double) = buildJsonObject { put("type", "Point"); put("coordinates", place(x, y)) }

    private fun line(places: List<Pair<Double, Double>>) = buildJsonObject {
        put("type", "LineString")
        putJsonArray("coordinates") { places.forEach { (x, y) -> add(place(x, y)) } }
    }

    private fun polygon(ring: List<Pair<Double, Double>>) = buildJsonObject {
        put("type", "Polygon")
        putJsonArray("coordinates") { addJsonArray { ring.forEach { (x, y) -> add(place(x, y)) } } }
    }

    // To about a centimetre.
    private fun rounded(degrees: Double) = Math.round(degrees * 1e7) / 1e7

    /** How each layer is drawn, as layer.style takes it: the rocks in colours of their own, points with their names, outcrops with their attitudes. */
    fun styles(): List<Pair<Layer, JsonObject>> = listOf(
        units to buildJsonObject {
            put("field", rock)
            put("fill", 0.35)
            putJsonArray("classes") {
                for ((rock, colour) in rocks.zip(listOf("#e57373", "#ffb74d", "#4fc3f7"))) add(buildJsonObject { put("value", rock); put("color", colour) })
            }
        },
        springs to buildJsonObject { put("color", "#1565c0"); put("size", 8); put("label", name) },
        outcrops to buildJsonObject { put("color", "#fdd835"); put("size", 7); put("label", name); put("attitude", true) },
    )

    companion object {
        /** What the picture drawn for an outcrop of [rock] is called. */
        fun picture(rock: String) = "$rock.jpg"

        /** The south-west corner of the valley. */
        const val LONGITUDE = 108.75
        const val LATITUDE = 34.0
        private const val EAST = 0.026
        private const val TOP = 0.021
        private const val SANDSTONE = 0.0075
        private const val LIMESTONE = 0.0145

        /** The heights: [COLUMNS] by [ROWS] pixels of [PIXEL] degrees, from [WEST], [NORTH]. */
        const val COLUMNS = 160
        const val ROWS = 130
        const val PIXEL = 0.0002
        const val WEST = LONGITUDE - 0.003
        const val NORTH = LATITUDE + 0.0235

        /** Heights in metres, row by row from the north-west, 32-bit little-endian: a ridge to the north, a hill, and a gully along the fault. */
        fun heights(): ByteArray {
            val bytes = ByteBuffer.allocate(4 * COLUMNS * ROWS).order(ByteOrder.LITTLE_ENDIAN)
            for (l in 0 until ROWS) for (c in 0 until COLUMNS) {
                val hill = 180 * exp(-(hypot(c - 45.0, l - 55.0) / 30).let { it * it })
                val ridge = 150 * exp(-((l - 18 - 9 * sin(c / 20.0)) / 22).let { it * it })
                val gully = -80 * exp(-((c - 118 + (l - 65) * 0.25 - 5 * sin(l / 11.0)) / 9).let { it * it })
                bytes.putFloat(((820 + (ROWS - l) * 1.6 + hill + ridge + gully) * 10).roundToInt() / 10f)
            }
            return bytes.array()
        }

        /** What tells GDAL how to read [heights] from the file [raw] beside it. */
        fun heightsVrt(raw: String): String =
            """<VRTDataset rasterXSize="$COLUMNS" rasterYSize="$ROWS"><SRS>EPSG:4326</SRS><GeoTransform>$WEST, $PIXEL, 0, $NORTH, 0, -$PIXEL</GeoTransform>""" +
                """<VRTRasterBand dataType="Float32" band="1" subClass="VRTRawRasterBand"><SourceFilename relativeToVRT="1">$raw</SourceFilename>""" +
                """<ImageOffset>0</ImageOffset><PixelOffset>4</PixelOffset><LineOffset>${4 * COLUMNS}</LineOffset><ByteOrder>LSB</ByteOrder></VRTRasterBand></VRTDataset>"""
    }
}
