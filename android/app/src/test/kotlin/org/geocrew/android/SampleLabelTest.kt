package org.geocrew.android

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** A label's code read back the way a scanner does. */
class SampleLabelTest {
    private fun read(code: List<BooleanArray>): String {
        // Four pixels a square, four squares clear about it.
        val side = (code.size + 8) * 4
        val pixels = IntArray(side * side) { i ->
            val row = i / side / 4 - 4
            val column = i % side / 4 - 4
            if (code.getOrNull(row)?.getOrNull(column) == true) 0xff191919.toInt() else -1
        }
        return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, pixels)))).text
    }

    @Test
    fun aLabelsCodeIsTheNumberAndNothingElse() {
        for (number in listOf("YP001", "24TY-009", "2026-土壤-平行样 3")) assertEquals(number, read(qrSquares(number)!!))
        assertNull(qrSquares("样".repeat(2000)), "too long for any code: the label goes without")
    }

    // A camera's picture: [code] drawn [size] points a square, turned by [degrees], on grey paper with a shadow across it, each
    // row [stride] after the one before, as cameras give them.
    private fun picture(code: List<BooleanArray>, size: Double, degrees: Double, stride: Int): ByteArray {
        val turn = Math.toRadians(degrees)
        val made = ByteArray(stride * (HEIGHT - 1) + WIDTH) { 77 }
        for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
            val dx = x - WIDTH / 2.0
            val dy = y - HEIGHT / 2.0
            val column = Math.floor((dx * Math.cos(turn) + dy * Math.sin(turn)) / size + code.size / 2.0).toInt()
            val row = Math.floor((-dx * Math.sin(turn) + dy * Math.cos(turn)) / size + code.size / 2.0).toInt()
            val light = 215 - 90 * x / WIDTH
            made[y * stride + x] = (if (code.getOrNull(row)?.getOrNull(column) == true) light / 4 else light).toByte()
        }
        return made
    }

    @Test
    fun aLabelIsReadOutOfTheCamerasPicture() {
        val code = qrSquares("24TY-009")!!
        for (degrees in listOf(0.0, 17.0, 90.0, 200.0)) assertEquals("24TY-009", qrIn(picture(code, 9.0, degrees, WIDTH + 24), WIDTH + 24, WIDTH, HEIGHT), "turned $degrees")
        assertEquals("土壤 3", qrIn(picture(qrSquares("土壤 3")!!, 6.0, 5.0, WIDTH), WIDTH, WIDTH, HEIGHT), "rows with nothing between them")
        assertNull(qrIn(ByteArray(WIDTH * HEIGHT) { (it % 251).toByte() }, WIDTH, WIDTH, HEIGHT), "no code in it")
        assertNull(qrIn(ByteArray(WIDTH * HEIGHT) { -1 }, WIDTH, WIDTH, HEIGHT), "blank paper")
    }

    @Test
    fun whatIsFoundIsALayerAndAFid() {
        val said = Json.parseToJsonElement("""{"number": "YP001", "found": [{"layer": "样品", "fid": 3}, {"layer": "野外点", "fid": -1}, {"layer": "坏的"}]}""")
        assertEquals(listOf("样品" to 3L, "野外点" to -1L), foundSamples(said as JsonObject))
        assertEquals(emptyList(), foundSamples(null))
    }

    private companion object {
        const val WIDTH = 640
        const val HEIGHT = 360
    }
}
