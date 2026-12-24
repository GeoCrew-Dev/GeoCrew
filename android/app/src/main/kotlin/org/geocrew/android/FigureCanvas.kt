package org.geocrew.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.compose.foundation.Canvas as DrawCanvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Polyline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.geocrew.core.geology.Figure
import org.geocrew.core.geology.FigurePaper
import org.geocrew.core.geology.Inks
import org.geocrew.core.geology.SvgPaper
import org.geocrew.core.geology.TextWidth
import org.geocrew.core.project.Shapes.Xy

// Figures (ADR 0027) on Android: on the screen, as a picture, as a page of a PDF; as SVG by core:geology itself.

/** [FigurePaper] as a canvas with [unit] pixels, or a PDF's points, to a millimetre. */
internal class CanvasFigurePaper(canvas: Canvas, unit: Double) : CanvasPaper(canvas, unit), FigurePaper {
    override fun circle(centre: Xy, radius: Double, fill: Int?, rim: Int?, width: Double) {
        if (fill != null) canvas.drawCircle(px(centre.x), px(centre.y), px(radius), this.fill.apply { color = fill })
        if (rim != null) canvas.drawCircle(px(centre.x), px(centre.y), px(radius), stroke.apply { color = rim; strokeWidth = px(width); pathEffect = null })
    }

    override fun inside(rings: List<List<Xy>>, draw: () -> Unit) {
        val path = Path().apply { fillType = Path.FillType.EVEN_ODD }
        for (ring in rings) {
            trace(path, ring)
            path.close()
        }
        canvas.save()
        canvas.clipPath(path)
        draw()
        canvas.restore()
    }
}

/** How wide the phone's own font sets a text; one to a thread, as a figure is worked out on one. */
internal fun textWidth(): TextWidth {
    val type = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG)
    return { text, size, bold ->
        type.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        // Measured large and taken down, as a size of a few pixels is rounded.
        type.textSize = MEASURED
        type.measureText(text) / MEASURED * size
    }
}

private const val MEASURED = 100f

/** [figure] as a picture [unit] pixels to a millimetre. */
internal fun pictureOf(figure: Figure, unit: Double, inks: Inks): Bitmap {
    val picture = Bitmap.createBitmap(Math.ceil(figure.width * unit).toInt().coerceAtLeast(1), Math.ceil(figure.height * unit).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    figure.draw(CanvasFigurePaper(Canvas(picture), unit), inks)
    return picture
}

/** What a figure can be saved as. */
internal enum class FigureFormat(val extension: String, val label: Int, val icon: ImageVector) {
    PNG("png", R.string.geo_save_png, Icons.Rounded.Image),
    PDF("pdf", R.string.geo_save_pdf, Icons.Rounded.PictureAsPdf),
    SVG("svg", R.string.geo_save_svg, Icons.Rounded.Polyline),
}

// 300 dots to the inch, as print wants them.
private const val PRINT_UNIT = 300 / 25.4

// The most dots a picture gets, so that a long column still fits in the memory.
private const val MOST_DOTS = 24_000_000.0

/** Writes [pages] into [dir] as [format], named after [name]: a PDF holds them all, a picture or an SVG the first. Null when it could not be renamed into place. */
internal fun saveFigure(pages: List<Figure>, format: FigureFormat, dir: File, name: String): File? = when (format) {
    FigureFormat.PNG -> {
        val figure = pages.first()
        val unit = minOf(PRINT_UNIT, Math.sqrt(MOST_DOTS / (figure.width * figure.height)))
        val picture = pictureOf(figure, unit, Inks.LIGHT)
        try {
            writeExport(dir, name, format.extension) { out -> check(picture.compress(Bitmap.CompressFormat.PNG, 100, out)) { "the picture could not be written" } }
        } finally {
            picture.recycle()
        }
    }
    FigureFormat.SVG -> SvgPaper.of(pages.first(), textWidth()).let { text -> writeExport(dir, name, format.extension) { out -> out.write(text.toByteArray()) } }
    FigureFormat.PDF -> {
        val points = 72 / 25.4
        val document = PdfDocument()
        try {
            pages.forEachIndexed { i, figure ->
                val page = document.startPage(PdfDocument.PageInfo.Builder(Math.ceil(figure.width * points).toInt(), Math.ceil(figure.height * points).toInt(), i + 1).create())
                figure.draw(CanvasFigurePaper(page.canvas, points), Inks.LIGHT)
                document.finishPage(page)
            }
            writeExport(dir, name, format.extension) { out -> document.writeTo(out) }
        } finally {
            document.close()
        }
    }
}

/**
 * [figure] as wide as there is room, light or dark as the app is, [says]
 * telling a screen reader what it shows. A tap gives [onTap] the features
 * whose mark is under the finger, none for a tap beside them; the marks of
 * [picked] are ringed. A tap on a patch, a petal or a bar, gives [onPatch]
 * which, null for none, and [patch] is outlined. It is drawn off the main
 * thread; the one before stays until it is.
 */
@Composable
internal fun FigureView(figure: Figure, says: String, picked: Set<Long>, onTap: (List<Long>) -> Unit, modifier: Modifier = Modifier, patch: Int? = null, onPatch: (Int?) -> Unit = {}) {
    val inks = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) Inks.DARK else Inks.LIGHT
    var size by remember { mutableStateOf(IntSize.Zero) }
    var picture by remember { mutableStateOf<Pair<Figure, ImageBitmap>?>(null) }
    LaunchedEffect(figure, size, inks) {
        if (size.width > 0) picture = withContext(Dispatchers.Default) { figure to pictureOf(figure, size.width / figure.width, inks).asImageBitmap() }
    }
    val ring = MaterialTheme.colorScheme.onSurface
    DrawCanvas(
        modifier.fillMaxWidth().aspectRatio((figure.width / figure.height).toFloat())
            .onSizeChanged { size = it }
            .testTag(FIGURE_TAG)
            .semantics { contentDescription = says }
            .pointerInput(figure) {
                detectTapGestures { at ->
                    val unit = this.size.width / figure.width
                    val place = Xy(at.x / unit, at.y / unit)
                    onTap(figure.hit(place, FINGER.toPx() / unit))
                    onPatch(figure.patchAt(place)?.index)
                }
            },
    ) {
        val (drawn, image) = picture ?: return@DrawCanvas
        drawImage(image)
        if (drawn !== figure) return@DrawCanvas
        val unit = (this.size.width / figure.width).toFloat()
        if (patch != null) for (p in figure.patches) if (p.index == patch) {
            val edge = androidx.compose.ui.graphics.Path()
            p.ring.forEachIndexed { i, c -> if (i == 0) edge.moveTo(c.x.toFloat() * unit, c.y.toFloat() * unit) else edge.lineTo(c.x.toFloat() * unit, c.y.toFloat() * unit) }
            edge.close()
            drawPath(edge, ring, style = Stroke(2.dp.toPx()))
        }
        if (picked.isNotEmpty()) for (m in figure.marks) if (m.ids.any { it in picked }) {
            drawCircle(ring, m.reach.toFloat() * unit + 5.dp.toPx(), Offset(m.at.x.toFloat() * unit, m.at.y.toFloat() * unit), style = Stroke(2.dp.toPx()))
        }
    }
}

/** What the walks through the app find a figure by. */
internal const val FIGURE_TAG = "figure"

// How far from a mark a finger may be.
private val FINGER = 16.dp

/** What to save the figure as; one tap saves it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SaveFigureSheet(onPick: (FigureFormat) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(stringResource(R.string.geo_save), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            for (format in FigureFormat.entries) SheetItem(format.icon, stringResource(format.label)) { onPick(format) }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** Saves [figure] off the main thread; what is in the way of it otherwise, as a string resource. */
internal suspend fun trySaving(figure: List<Figure>, format: FigureFormat, dir: File, name: String): Pair<File?, Int?> = withContext(Dispatchers.IO) {
    try {
        saveFigure(figure, format, dir, name).let { it to if (it == null) R.string.geo_save_failed else null }
    } catch (e: CancellationException) {
        throw e
    } catch (e: OutOfMemoryError) {
        null to R.string.failure_out_of_memory
    } catch (e: Exception) {
        null to R.string.geo_save_failed
    }
}
