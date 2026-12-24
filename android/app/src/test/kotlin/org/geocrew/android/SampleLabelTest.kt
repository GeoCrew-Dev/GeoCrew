package org.geocrew.android

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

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
}
