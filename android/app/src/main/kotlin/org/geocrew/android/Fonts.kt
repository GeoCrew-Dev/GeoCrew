package org.geocrew.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import org.geocrew.core.project.maps.Glyphs

/**
 * The letters for the names on vector tiles ([Glyphs]), made from the phone's
 * own fonts as MapLibre asks for them, through [RasterTiles]' interceptor.
 */
internal object Fonts {
    const val PATH = "font"

    /** The only font there is, as the map's layers name it. */
    const val NAME = "phone"
    const val URL = "https://geocrew.tiles/$PATH/{fontstack}/{range}.pbf"

    // Each set takes some tens of milliseconds; a Chinese map asks for a hundred of them.
    private val made = ConcurrentHashMap<Int, ByteArray>()

    /** Answers font/<name>/<first>-<last>.pbf; null for what is no set of letters. */
    fun answer(parts: List<String>): ByteArray? {
        val first = parts.getOrNull(2)?.substringBefore('-')?.toIntOrNull()?.takeIf { it in 0..0xFF00 && it % 256 == 0 } ?: return null
        return made.getOrPut(first) { Glyphs.encode(NAME, first, (first until first + 256).mapNotNull(letter(first))) }
    }

    private fun letter(first: Int): (Int) -> Glyphs.Letter? {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = Glyphs.SIZE.toFloat()
            typeface = Typeface.DEFAULT
            color = Color.BLACK
        }
        val box = Rect()
        // Halves of the pairs that write rarer characters are no letters by themselves.
        if (first in 0xD800..0xDFFF) return { null }
        return letter@{ code ->
            val text = String(Character.toChars(code))
            if (Character.isISOControl(code) || !paint.hasGlyph(text)) return@letter null
            paint.getTextBounds(text, 0, text.length, box)
            val advance = paint.measureText(text).roundToInt()
            if (box.isEmpty) return@letter Glyphs.Letter(code, ByteArray(0), 0, 0, 0, 0, advance)
            // A pixel more each way: the box is rounded, and soft edges run over it.
            box.inset(-1, -1)
            val bitmap = Bitmap.createBitmap(box.width(), box.height(), Bitmap.Config.ALPHA_8)
            Canvas(bitmap).drawText(text, -box.left.toFloat(), -box.top.toFloat(), paint)
            val rows = ByteBuffer.allocate(bitmap.rowBytes * bitmap.height).also(bitmap::copyPixelsToBuffer).array()
            val alpha = ByteArray(box.width() * box.height()) { rows[it / box.width() * bitmap.rowBytes + it % box.width()] }
            Glyphs.Letter(code, alpha, box.width(), box.height(), box.left, -box.top, advance).also { bitmap.recycle() }
        }
    }
}
