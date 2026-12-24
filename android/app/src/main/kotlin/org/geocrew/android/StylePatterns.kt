package org.geocrew.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.foundation.Canvas as DrawCanvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.geology.RockPattern
import org.geocrew.core.geology.RockPatterns
import org.geocrew.core.geology.fill
import org.geocrew.core.project.MapDrawing
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.style.Drawn
import org.geocrew.core.style.LayerStyle
import org.geocrew.core.style.LineMark

// Rocks' patterns in areas, and the teeth, ticks, arrows and dots along lines, on the map, in legends and to pick: all
// from the same drawings as the sections and columns (ADR 0027).

/** The colour an area's pattern is drawn in: its edge's. */
internal fun patternColor(look: Drawn): Int = (look.stroke?.takeIf { it.alpha > 0 } ?: look.color).toArgb()

/** The pictures the map fills areas with: a tile of each pattern in each colour the layer's areas are drawn in. */
internal object PatternPictures {
    /** The property that names an area's picture. */
    const val PROPERTY = "_pattern"

    fun name(look: Drawn): String? = RockPatterns.byId(look.pattern)?.let { "pattern:${it.id}:${Integer.toHexString(patternColor(look))}" }

    fun add(layer: JsonObject, style: LayerStyle, pictures: Pictures, density: Float) {
        if (!holdsAreas((layer["geometry"] as? JsonPrimitive)?.contentOrNull)) return
        for (look in style.looks()) name(look)?.let { pictures.add(it) { tile(RockPatterns.byId(look.pattern)!!, patternColor(look), density) } }
    }

    // One tile, whole pixels each way so that they join without a seam; what neighbours reach in with is drawn too.
    private fun tile(pattern: RockPattern, color: Int, density: Float): Bitmap {
        val unit = density / MapDrawing.MM_PER_DP
        val wide = (pattern.width * unit).roundToInt().coerceAtLeast(2)
        val high = (pattern.height * unit).roundToInt().coerceAtLeast(2)
        val bitmap = createBitmap(wide, high)
        val canvas = Canvas(bitmap)
        canvas.scale((wide / (pattern.width * unit)).toFloat(), (high / (pattern.height * unit)).toFloat())
        val all = listOf(Xy(-1.0, -1.0), Xy(pattern.width + 1, -1.0), Xy(pattern.width + 1, pattern.height + 1), Xy(-1.0, pattern.height + 1))
        CanvasFigurePaper(canvas, unit).fill(listOf(all), pattern, color)
        return bitmap
    }
}

/**
 * The pictures the map draws marks along lines with: one round of them, on a
 * strip as wide as they reach to both sides of the line, repeated along it
 * by a line of its own over the line itself.
 */
internal object MarkPictures {
    /** The property that names the picture, and how wide the strip is, in dp. */
    const val PROPERTY = "_marks"
    const val WIDTH = "_marks_width"

    /** The marks' height in dp on a line [look]. */
    private fun high(look: Drawn): Double = LineMark.height(look.width.toDouble(), LEAST)

    fun name(look: Drawn): String? = look.mark?.let { "mark:${it.key}:${look.markLeft}:${look.width}:${Integer.toHexString(look.color.toArgb())}" }

    fun strip(look: Drawn): Double = 2 * high(look) * REACH

    fun add(layer: JsonObject, style: LayerStyle, pictures: Pictures, density: Float) {
        if ((layer["geometry"] as? JsonPrimitive)?.contentOrNull == "POINT") return
        for (look in style.looks()) name(look)?.let { pictures.add(it) { round(look, density) } }
    }

    private fun round(look: Drawn, density: Float): Bitmap {
        val mark = look.mark!!
        val high = high(look) * density
        val tall = (strip(look) * density).roundToInt().coerceAtLeast(2)
        val wide = (mark.every * high).roundToInt().coerceAtLeast(2)
        val bitmap = createBitmap(wide, tall)
        val canvas = Canvas(bitmap)
        // MapLibre lays a picture's top on the right of a line: upside down for one that goes to the picture's right.
        canvas.scale(1f, -1f, 0f, tall / 2f)
        drawMarks(canvas, listOf(Xy(0.0, tall / 2.0), Xy(wide.toDouble(), tall / 2.0)), mark, look.markLeft, high, look.color.toArgb(), look.width * density)
        return bitmap
    }

    // What the highest marks, arrows at a slip, reach to from the middle, as times how high marks are, and a little clear.
    private const val REACH = 1.15
}

/** The least height of marks, in dp and, on paper, mm. */
private const val LEAST = 7.0
internal const val LEAST_MARK_MM = 1.4

/** Draws [mark] along [line], in the canvas's own pixels, [high] high, beside a line [width] wide. */
internal fun drawMarks(canvas: Canvas, line: List<Xy>, mark: LineMark, left: Boolean, high: Double, color: Int, width: Float) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        strokeWidth = (width * 0.6f).coerceIn((high * 0.12).toFloat(), (high * 0.3).toFloat())
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    for (shape in mark.along(line, high, left)) {
        val path = Path()
        shape.ring.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x.toFloat(), p.y.toFloat()) else path.lineTo(p.x.toFloat(), p.y.toFloat()) }
        if (shape.filled) path.close()
        paint.style = if (shape.filled) Paint.Style.FILL else Paint.Style.STROKE
        canvas.drawPath(path, paint)
    }
}

/** Fills the whole of a drawing with the pattern of [look], if it has one, [scale] times as large as on paper. */
internal fun DrawScope.fillPattern(look: Drawn?, scale: Float = 1f) {
    val pattern = RockPatterns.byId(look?.pattern) ?: return
    drawIntoCanvas {
        val unit = density / MapDrawing.MM_PER_DP
        val all = listOf(Xy(0.0, 0.0), Xy(size.width / unit, 0.0), Xy(size.width / unit, size.height / unit), Xy(0.0, size.height / unit))
        CanvasFigurePaper(it.nativeCanvas, unit).fill(listOf(all), pattern, patternColor(look!!), size = scale.toDouble())
    }
}

/** Draws the marks of [look], if it has any, along [line] in pixels. */
internal fun DrawScope.lineMarks(look: Drawn?, line: List<Xy>, high: Double, width: Float) {
    val mark = look?.mark ?: return
    drawIntoCanvas { drawMarks(it.nativeCanvas, line, mark, look.markLeft, high, look.color.toArgb(), width) }
}

private val LineMark?.label: Int
    get() = when (this) {
        null -> R.string.geo_mark_none
        LineMark.THRUST -> R.string.geo_mark_thrust
        LineMark.NORMAL -> R.string.geo_mark_normal
        LineMark.LEFT_SLIP -> R.string.geo_mark_left_slip
        LineMark.RIGHT_SLIP -> R.string.geo_mark_right_slip
        LineMark.UNCONFORMITY -> R.string.geo_mark_unconformity
    }

/** What stands along a line, [mark] picked, on its left with [left]: chips, each with a piece of it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MarkChips(mark: LineMark?, left: Boolean, look: Drawn, onPick: (LineMark?, Boolean) -> Unit) {
    Text(stringResource(R.string.geo_mark), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (m in listOf(null) + LineMark.entries) FilterChip(
            selected = mark == m, onClick = { onPick(m, left) }, label = { Text(stringResource(m.label)) },
            leadingIcon = if (m == null) null else ({ MarkPiece(look.copy(mark = m, markLeft = left), Modifier.size(width = 36.dp, height = 18.dp)) }),
        )
    }
    if (mark?.sided == true) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !left, onClick = { onPick(mark, false) }, label = { Text(stringResource(R.string.geo_mark_right)) })
            FilterChip(selected = left, onClick = { onPick(mark, true) }, label = { Text(stringResource(R.string.geo_mark_left)) })
        }
        Text(stringResource(R.string.geo_mark_side_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A piece of a line with its marks, drawn from left to right. */
@Composable
internal fun MarkPiece(look: Drawn, modifier: Modifier) {
    DrawCanvas(modifier) {
        val line = listOf(Xy(0.0, size.height / 2.0), Xy(size.width.toDouble(), size.height / 2.0))
        drawLine(look.color.ui, androidx.compose.ui.geometry.Offset(0f, size.height / 2), androidx.compose.ui.geometry.Offset(size.width, size.height / 2), 1.5.dp.toPx())
        // Closer together than on the map: two of them show in so short a piece.
        lineMarks(look, line, minOf(size.height * 0.42, size.width / (2.0 * look.mark!!.every).coerceAtMost(7.0)), 1.5.dp.toPx())
    }
}

/** The pattern an area is filled with, [pattern] its id: what it is, and a page to pick another. */
@Composable
internal fun PatternRow(pattern: String?, look: Drawn, onPick: (String?) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    val zh = AppLanguage.speaking(LocalContext.current) != "en"
    Text(stringResource(R.string.geo_pattern), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
    OutlinedButton(onClick = { picking = true }) { Text(RockPatterns.byId(pattern)?.name(zh) ?: stringResource(R.string.geo_pattern_none)) }
    if (picking) {
        AppDialog(
            onDismissRequest = { picking = false },
            title = { Text(stringResource(R.string.geo_pattern)) },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { picking = false }) { Text(stringResource(R.string.cancel)) } },
            text = {
                Column {
                    for (p in listOf(null) + RockPatterns.ALL) Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) {
                            picking = false
                            onPick(p?.id)
                        },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        DrawCanvas(Modifier.size(width = 56.dp, height = 32.dp)) { fillPattern(look.copy(pattern = p?.id)) }
                        Text(p?.name(zh) ?: stringResource(R.string.geo_pattern_none), color = if (p?.id == pattern) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    }
                }
            },
        )
    }
}
