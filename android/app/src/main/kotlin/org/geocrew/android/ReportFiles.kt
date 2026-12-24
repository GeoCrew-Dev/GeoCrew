package org.geocrew.android

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import java.io.ByteArrayOutputStream
import java.io.File
import org.geocrew.core.geology.Figure
import org.geocrew.core.geology.Inks
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.report.Glyph
import org.geocrew.core.report.Glyphs
import org.geocrew.core.report.Picture
import org.geocrew.storage.ReportHands

/** What reports need of Android ([ReportHands]): its fonts' shapes, figures drawn as pictures, photos made small. */
internal object AndroidReportHands : ReportHands {
    override fun glyphs(): Glyphs {
        val type = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply { textSize = EM }
        return Glyphs { character, bold ->
            type.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            val path = Path()
            type.getTextPath(character, 0, character.length, 0f, 0f, path)
            Glyph(type.measureText(character) / EM.toDouble(), contoursOf(path))
        }
    }

    // The path's outlines as straight pieces nowhere farther from it than [FINE]: each point as how far along it is, x and y.
    private fun contoursOf(path: Path): List<List<Xy>> {
        if (path.isEmpty) return emptyList()
        val points = path.approximate(FINE)
        val found = ArrayList<MutableList<Xy>>()
        for (i in points.indices step 3) {
            val p = Xy(points[i + 1] / EM.toDouble(), points[i + 2] / EM.toDouble())
            // Two points at the same length along the path that lie apart: a new outline begins.
            val begins = i == 0 || (points[i] == points[i - 3] && (points[i + 1] != points[i - 2] || points[i + 2] != points[i - 1]))
            if (begins) found += arrayListOf(p) else found.last() += p
        }
        return found
    }

    override fun picture(figure: Figure): Picture {
        val unit = 200 / 25.4
        return Picture(Math.ceil(figure.width * unit).toInt(), Math.ceil(figure.height * unit).toInt(), png = true) {
            val picture = pictureOf(figure, unit, Inks.LIGHT)
            try {
                ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            } finally {
                picture.recycle()
            }
        }
    }

    override fun code(text: String): List<BooleanArray>? = qrSquares(text)

    override fun photo(file: File, pixels: Int): Picture? {
        // Read very small first: whether it can be read at all, and its size once turned upright.
        val small = decoded(file, 64) ?: return null
        val scale = pixels / 64.0
        val wide = Math.max(1, Math.round(small.width * scale).toInt())
        val high = Math.max(1, Math.round(small.height * scale).toInt())
        small.recycle()
        return Picture(wide, high) { jpeg(file, pixels) ?: jpeg(file, 64) ?: throw java.io.IOException("${file.name} cannot be read any more") }
    }

    private fun jpeg(file: File, pixels: Int): ByteArray? = decoded(file, pixels)?.let { photo ->
        try {
            ByteArrayOutputStream().also { photo.compress(Bitmap.CompressFormat.JPEG, 82, it) }.toByteArray()
        } finally {
            photo.recycle()
        }
    }

    // The photo upright (ImageDecoder reads how it was held), its longer side [pixels]; null for one that cannot be read.
    private fun decoded(file: File, pixels: Int): Bitmap? = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = pixels.toDouble() / maxOf(info.size.width, info.size.height)
            decoder.setTargetSize(maxOf(1, Math.round(info.size.width * scale).toInt()), maxOf(1, Math.round(info.size.height * scale).toInt()))
        }
    } catch (_: java.io.IOException) {
        null
    }

    // Shapes are taken from letters this many pixels high, and given to within this many of them: finer than print shows.
    private const val EM = 1000f
    private const val FINE = 1.5f
}
