package org.geocrew.core.project

import java.io.BufferedReader
import java.io.OutputStream
import java.nio.charset.Charset
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import org.geocrew.core.project.Shapes.Xy

/**
 * A project's layers as one DXF (ADR 0004: exports). GDAL writes the
 * drawing, but knows neither a layer's colour nor how old CAD programs read
 * Chinese: it puts every layer in white, and layer names in UTF-8 in a file
 * that says it is not. So it is given stand-ins for the layers' names and the
 * texts ([layerMark], [textMark]), and [finish] puts in the real ones.
 */
object Dxf {
    /** A layer of the drawing: its [name] there and its [color], #rrggbb. */
    data class Layer(val name: String, val color: String)

    /** What stands for layer [i], and for text [i], in the file GDAL writes. */
    fun layerMark(i: Int): String = "GEOCREW-L$i"
    fun textMark(i: Int): String = "GEOCREW-T$i"

    /**
     * What layers called [names] are called in the drawing: without the
     * characters DXF takes in no layer's name, and with a number when that, or
     * the letters' case, makes two alike. "0" is every drawing's own first layer.
     */
    fun layerNames(names: List<String>): List<String> {
        val taken = hashSetOf("0", "defpoints")
        return names.map { name ->
            val base = name.filter { it >= ' ' && it !in FORBIDDEN }.trim().take(MAX_NAME).trim().ifEmpty { "layer" }
            generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { taken.add(it.lowercase()) }
        }
    }

    /**
     * What a drawing of the project's layers [names] calls each ([first]) and
     * the layer that holds its points' names ([second]), [suffix] after its own
     * name: apart, so that CAD turns the names off by themselves.
     */
    fun namesWithTexts(names: List<String>, suffix: String): Pair<List<String>, List<String>> {
        val all = layerNames(names + names.map { it.filter { c -> c >= ' ' && c !in FORBIDDEN }.trim().take(MAX_NAME - suffix.length) + suffix })
        return all.take(names.size) to all.drop(names.size)
    }

    private const val FORBIDDEN = "<>/\\\":;?*|=,`"

    // DXF takes 255; the number of one named alike needs room too.
    private const val MAX_NAME = 240

    /**
     * How high to write the names of the points at [positions], in the
     * drawing's own unit: a hundred and fiftieth of the drawing or so, as 1, 2
     * or 5 with zeros. Measured on the middle nine tenths of the points each
     * way, or one gone astray would make every name huge.
     */
    fun textHeight(positions: List<Xy>): Double {
        fun span(values: List<Double>): Double {
            val sorted = values.filter { it.isFinite() }.sorted()
            if (sorted.size < 2) return 0.0
            // Of a few points all count: the nearest rank, rounded outwards.
            val last = sorted.size - 1
            return sorted[ceil(last * 0.95).toInt()] - sorted[floor(last * 0.05).toInt()]
        }
        val across = max(span(positions.map { it.x }), span(positions.map { it.y }))
        // One point, or all in one place: 2.5, as CAD starts with.
        if (across <= 0) return 2.5
        val wanted = across / 150
        val ten = 10.0.pow(floor(log10(wanted)))
        val lead = wanted / ten
        return (if (lead < 1.5) 1 else if (lead < 3.5) 2 else if (lead < 7.5) 5 else 10) * ten
    }

    /**
     * [s] as an MTEXT has it: on one line, its own \, { and } written so that
     * they show, and its ^, as in a bed called J3^2, with the space that says
     * it is one: without it, it makes another character of the next.
     */
    fun text(s: String): String = s.trim().replace(Regex("\\s+"), " ").filter { it >= ' ' }.take(MAX_TEXT)
        .replace("\\", "\\\\").replace("{", "\\{").replace("}", "\\}").replace("^", "^ ")

    // A line of text in a DXF holds 250 characters.
    private const val MAX_TEXT = 100

    /**
     * The DXF GDAL wrote, read by [open] (twice; in ISO 8859-1, a byte a
     * character), written to [out] with [layers] and [texts] for their
     * stand-ins: each layer with its colour, which its features then take from
     * it, so that CAD changes them all at once. Texts go in GBK, which the file
     * then says, and what GBK has not as \U+XXXX: both are how CAD programs from
     * before 2007 read them, and newer ones do too.
     */
    fun finish(open: () -> BufferedReader, out: OutputStream, layers: List<Layer>, texts: List<String>) {
        val layerOf = layers.indices.associateBy(::layerMark)
        val textOf = texts.indices.associateBy(::textMark)
        // The nearest of CAD's 255 colours GDAL found for each layer's features, for programs that know no others.
        val nearest = HashMap<Int, String>()
        var at: Int? = null
        read(open) { place, code, value ->
            if (place.section != "ENTITIES") return@read
            if (code == 0) at = null
            if (code == 8) at = layerOf[value]
            if (code == 62) at?.let { nearest.putIfAbsent(it, value) }
        }
        val gbk = Charset.forName("GBK")
        val encoder = gbk.newEncoder()
        fun encoded(s: String): ByteArray {
            if (encoder.canEncode(s)) return s.toByteArray(gbk)
            // One no text of a DXF can hold, an emoji, is a question mark.
            val safe = StringBuilder()
            for (cp in s.codePoints()) {
                if (cp > 0xFFFF) safe.append('?') else if (encoder.canEncode(cp.toChar())) safe.append(cp.toChar()) else safe.append("\\U+%04X".format(cp))
            }
            return safe.toString().toByteArray(gbk)
        }
        var variable = ""
        var record: Int? = null // the layer whose row of the table of layers this is
        read(open) { place, code, value ->
            fun put(c: Int, bytes: ByteArray) {
                out.write("%3d\n".format(c).toByteArray(Charsets.US_ASCII))
                out.write(bytes)
                out.write('\n'.code)
            }
            fun asIs() = put(code, value.toByteArray(Charsets.ISO_8859_1))
            if (code == 0) record = null
            if (code == 9) variable = value
            val layer = if (code == 2 || code == 8) layerOf[value] else null
            when {
                place.section == "HEADER" && variable == "\$DWGCODEPAGE" && code == 3 -> put(3, "ANSI_936".toByteArray())
                layer != null -> {
                    if (place.section == "TABLES" && place.kind == "LAYER" && code == 2) record = layer
                    put(code, encoded(layers[layer].name))
                }
                record != null && code == 62 -> {
                    put(62, (nearest[record] ?: "7").toByteArray())
                    put(420, (rgb(layers[record!!].color)).toString().toByteArray())
                }
                record != null && code == 420 -> {}
                // Taken from the layer: a feature without a colour of its own has its layer's.
                place.section == "ENTITIES" && (code == 62 || code == 420) -> {}
                place.section == "ENTITIES" && place.kind == "MTEXT" && code == 1 && value in textOf -> put(1, encoded(texts[textOf.getValue(value)]))
                else -> asIs()
            }
        }
    }

    // Where in the file a pair stands: its section, and the kind of the record or entity it is in.
    private class Place(var section: String = "", var kind: String = "")

    // A DXF is pairs of lines, a number that says what the value under it is, and the value.
    private fun read(open: () -> BufferedReader, pair: (Place, Int, String) -> Unit) {
        open().use { reader ->
            val place = Place()
            while (true) {
                val code = (reader.readLine() ?: break).trim()
                val value = reader.readLine() ?: break
                val c = requireNotNull(code.toIntOrNull()) { "not a DXF: $code" }
                if (c == 0) place.kind = value.trim()
                if (c == 2 && place.kind == "SECTION") place.section = value.trim()
                pair(place, c, value)
            }
        }
    }

    // A colour as the one number DXF has for it.
    private fun rgb(hex: String): Int = hex.removePrefix("#").take(6).toIntOrNull(16) ?: 0xFFFFFF
}
