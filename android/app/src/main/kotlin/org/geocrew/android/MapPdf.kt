package org.geocrew.android

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.File
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.MapDrawing
import org.geocrew.core.project.MapSheet
import org.geocrew.core.project.Paper
import org.geocrew.core.project.PrintFeature
import org.geocrew.core.project.PrintLook
import org.geocrew.core.project.PrintWords
import org.geocrew.core.geology.FigurePaper
import org.geocrew.core.geology.RockPatterns
import org.geocrew.core.geology.fill
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Shapes.Box
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.style.LayerStyle
import org.geocrew.core.style.LineMark
import org.geocrew.core.style.PointShape
import org.geocrew.core.style.StyleRange
import org.geocrew.core.style.StyleRule
import org.geocrew.core.style.boundText
import org.geocrew.core.style.rangeOf
import org.geocrew.core.style.ruleOf
import org.geocrew.storage.Crs
import org.geocrew.storage.Projects
import org.geocrew.storage.Workspace
import org.maplibre.android.maps.MapView

// The map as a PDF (ADR 0006): the layers it shows, drawn again on a sheet of A4 at a scale, in a projection for the
// place, by MapDrawing.

/**
 * The CRS a map of the place at [longitude] and [latitude] is drawn in: in
 * China the 3-degree Gauss-Kruger zone of CGCS2000, without the zone's number
 * in the eastings; elsewhere the UTM zone. Null near the poles, where UTM ends.
 */
internal fun paperCrs(longitude: Double, latitude: Double): String? {
    if (latitude < -80 || latitude > 84 || longitude < -180 || longitude > 180) return null
    if (latitude in 3.0..54.0) gaussKruger3(longitude, false)?.let { return "EPSG:${it.first}" }
    val zone = (floor((longitude + 180) / 6).toInt() + 1).coerceIn(1, 60)
    return "EPSG:${(if (latitude >= 0) 32600 else 32700) + zone}"
}

/** What a PDF of the map would hold: [sheet] with all that the phone shows, in [srs], where true north is [north] degrees clockwise of the grid's. */
internal class PdfPlan(val srs: String, val srsName: String, val sheet: MapSheet, val north: Double, val zoom: Double)

/** The plan for what the map shows, between [corners] (longitude and latitude) at [zoom]; or, in its place, what is in the way. */
internal suspend fun planPdf(corners: List<Pair<Double, Double>>, zoom: Double, nameOf: suspend (String) -> String?, move: suspend (Position, String) -> Position?): Pair<PdfPlan?, Int?> {
    val longitude = (corners.minOf { it.first } + corners.maxOf { it.first }) / 2
    val latitude = (corners.minOf { it.second } + corners.maxOf { it.second }) / 2
    // Wider than any sheet, and maybe than the projection can take.
    if (corners.maxOf { it.first } - corners.minOf { it.first } > MOST_DEGREES || corners.maxOf { it.second } - corners.minOf { it.second } > MOST_DEGREES) return null to R.string.pdf_too_wide
    val srs = paperCrs(longitude, latitude) ?: return null to R.string.pdf_outside
    suspend fun xy(at: Pair<Double, Double>) = move(Position(at.first, at.second, Crs.LONGITUDE_LATITUDE), srs)?.let { Xy(it.x, it.y) }
    val placed = corners.map { xy(it) ?: return null to R.string.pdf_outside }
    val sheet = MapSheet.of(checkNotNull(Shapes.box(placed))) ?: return null to R.string.pdf_too_wide
    val here = xy(longitude to latitude) ?: return null to R.string.pdf_outside
    val above = xy(longitude to latitude + 0.01) ?: return null to R.string.pdf_outside
    return PdfPlan(srs, nameOf(srs) ?: srs, sheet, Math.toDegrees(atan2(above.x - here.x, above.y - here.y)), zoom) to null
}

private const val MOST_DEGREES = 12.0

/** A layer as a map for paper shows it: its features, and what of its style they show, for the legend. */
internal class PrintedLayer(val features: List<PrintFeature>, val legend: List<Pair<String, PrintLook>>)

/**
 * What of [layer] (as project.current lists it), with its features in
 * [collection] in the map's metres, shows in [ground], drawn as on the phone
 * at [zoom]: colours, sizes, names and attitudes by its style, sizes in dp
 * as the millimetres they are. White names, made for imagery, are dark on
 * paper. [range] words a range of a graduated style, and [rule] a rule of a
 * style by rules; [look] is asked now and then whether to go on.
 */
internal fun printedLayer(layer: JsonObject, collection: JsonObject, ground: Box, zoom: Double, range: (StyleRange) -> String, rule: (StyleRule) -> String, look: () -> Unit = {}): PrintedLayer {
    val name = (layer["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    val style = styleOf(layer, layerColor(madeIndex(layer)))
    val opacity = (layer["opacity"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 1.0
    val label = labelWords(style, collection)?.takeIf { style.labelZoom <= zoom }
    val ownColor = style.labelColor.toArgb()
    // Letters and what is round them as the style says, or as they read best on paper.
    val halo = style.labelHalo?.toArgb()?.takeIf { it ushr 24 != 0 }
    val labelColor = if (halo != null || MapLabels.haloFor(ownColor) == android.graphics.Color.WHITE) ownColor else MapDrawing.INK
    val labelHalo = if (style.labelHalo == null) MapDrawing.WHITE else halo
    val offset = Xy(style.labelOffset.first * MapDrawing.MM_PER_DP, style.labelOffset.second * MapDrawing.MM_PER_DP)
    val attitude = if (style.attitude && (layer["geometry"] as? JsonPrimitive)?.contentOrNull == "POINT") attitudeFields(formFields(collection)) else null
    val outlines = PointShape.entries.associateWith { s -> s.outline.map { (x, y) -> Xy(x.toDouble(), y.toDouble()) } }
    val seen = HashMap<Any?, PrintLook>()
    val features = (collection["features"] as? JsonArray).orEmpty().mapNotNull { f ->
        look()
        val geometry = (f as? JsonObject)?.get("geometry") as? JsonObject ?: return@mapNotNull null
        if (Shapes.box(geometry)?.meets(ground) != true) return@mapNotNull null
        val properties = f["properties"] as? JsonObject
        val by = ruleOf(f)
        val own = style.drawnFor(properties, by)
        val drawn = PrintLook(
            Shapes.kind(geometry) ?: Shapes.AREA, MapDrawing.faded(own.color.toArgb(), opacity),
            own.size * MapDrawing.MM_PER_DP, own.width * MapDrawing.MM_PER_DP, style.fill.toDouble(), outlines.getValue(own.shape),
            own.stroke?.let { MapDrawing.faded(it.toArgb(), opacity) }, own.line.pattern.map { it * own.width * MapDrawing.MM_PER_DP },
            over = RockPatterns.byId(own.pattern)?.let { pattern -> { on, rings -> (on as? FigurePaper)?.fill(rings, pattern, MapDrawing.faded(patternColor(own), opacity)) } },
            beside = own.mark?.let { mark ->
                { on, line ->
                    val color = MapDrawing.faded(own.color.toArgb(), opacity)
                    val high = LineMark.height(own.width * MapDrawing.MM_PER_DP, LEAST_MARK_MM)
                    for (s in mark.along(line, high, own.markLeft)) if (s.filled) on.area(listOf(s.ring), color) else on.line(s.ring, high * 0.15, color)
                }
            },
        )
        seen.putIfAbsent(classOf(style, properties, by), drawn)
        val mark = attitude?.let { MapLabels.attitudeOf(properties, it.dipDirection.name, it.dip.name) }
        PrintFeature(
            geometry, drawn,
            label = label?.invoke(f)?.let(MapLabels::shown),
            labelSize = style.labelSize * MapDrawing.MM_PER_DP, labelColor = labelColor,
            attitude = mark, reach = if (mark == null) 0.0 else MapLabels.attitudeReach(mark.first) * MapDrawing.MM_PER_DP,
            labelHalo = labelHalo, labelOffset = offset,
        )
    }
    // In the style's order, only what shows; the layer's own colour last where it has classes, for all the rest.
    val classes = style.classes.map { it to "$name · ${it.value}" } + style.ranges.orEmpty().map { it to "$name · ${range(it)}" } +
        style.rules.orEmpty().map { it to "$name · ${rule(it)}" }
    val legend = (classes + (null to name)).mapNotNull { (of, text) -> seen[of]?.let { text to it } }
    return PrintedLayer(features, legend)
}

// The class, range or rule of [style] a feature with [properties], by rule [rule] ([ruleOf]), is drawn by; null for the layer's own colour.
private fun classOf(style: LayerStyle, properties: JsonObject?, rule: Int?): Any? {
    style.rules?.let { rules -> return rule?.let(rules::getOrNull) }
    val field = style.field ?: return null
    val value = (properties?.get(field) as? JsonPrimitive)?.contentOrNull ?: return null
    val ranges = style.ranges ?: return style.classes.firstOrNull { it.value == value }
    return rangeOf(ranges, value.toDoubleOrNull() ?: return null)?.let(ranges::get)
}

/** [Paper] as a canvas with [unit] pixels, or a PDF's points, to a millimetre. */
internal open class CanvasPaper(protected val canvas: Canvas, private val unit: Double) : Paper {
    protected val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    // Widths by the outlines themselves, not rounded for a screen.
    private val type = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG)

    protected fun px(mm: Double) = (mm * unit).toFloat()

    protected fun trace(path: Path, points: List<Xy>) = points.forEachIndexed { i, p -> if (i == 0) path.moveTo(px(p.x), px(p.y)) else path.lineTo(px(p.x), px(p.y)) }

    override fun area(rings: List<List<Xy>>, color: Int) {
        val path = Path().apply { fillType = Path.FillType.EVEN_ODD }
        for (ring in rings) {
            trace(path, ring)
            path.close()
        }
        canvas.drawPath(path, fill.apply { this.color = color })
    }

    override fun line(points: List<Xy>, width: Double, color: Int, dashes: List<Double>) {
        canvas.drawPath(
            Path().also { trace(it, points) },
            stroke.apply {
                this.color = color
                strokeWidth = px(width)
                strokeCap = if (dashes.isEmpty()) Paint.Cap.ROUND else Paint.Cap.BUTT
                pathEffect = if (dashes.isEmpty()) null else DashPathEffect(FloatArray(dashes.size) { px(dashes[it]) }, 0f)
            },
        )
    }

    private fun typed(size: Double, bold: Boolean) = type.apply {
        textSize = px(size)
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        style = Paint.Style.FILL
    }

    override fun text(text: String, at: Xy, size: Double, color: Int, bold: Boolean, turn: Double, halo: Int?) {
        canvas.save()
        canvas.translate(px(at.x), px(at.y))
        canvas.rotate(turn.toFloat())
        if (halo != null) {
            canvas.drawText(text, 0f, 0f, typed(size, bold).apply {
                this.color = halo
                style = Paint.Style.STROKE
                strokeWidth = px(size / 4)
                strokeJoin = Paint.Join.ROUND
            })
        }
        canvas.drawText(text, 0f, 0f, typed(size, bold).apply { this.color = color })
        canvas.restore()
    }

    override fun width(text: String, size: Double, bold: Boolean): Double = typed(size, bold).measureText(text) / unit

    override fun within(box: Box, draw: () -> Unit) {
        canvas.save()
        canvas.clipRect(px(box.minX), px(box.minY), px(box.maxX), px(box.maxY))
        draw()
        canvas.restore()
    }
}

/** Writes the map of [layers] (bottom first) on [sheet] into [dir] as a PDF named after [name]; null when it could not be renamed into place. */
private fun writePdf(sheet: MapSheet, north: Double, words: PrintWords, layers: List<PrintedLayer>, dir: File, name: String, look: () -> Unit): File? {
    val points = 72 / 25.4
    val document = PdfDocument()
    try {
        val page = document.startPage(PdfDocument.PageInfo.Builder(Math.round(sheet.width * points).toInt(), Math.round(sheet.height * points).toInt(), 1).create())
        MapDrawing(CanvasFigurePaper(page.canvas, points), sheet, words, north).draw(layers.map { it.features.asSequence() }, look = look)
        document.finishPage(page)
        return writeExport(dir, name, "pdf") { out -> document.writeTo(out) }
    } finally {
        document.close()
    }
}

/** What came of a PDF: the [file], the layers it is without and whether there are things the team lets nobody take away ([withheld]); or [problem], a sentence, in the way of it. */
internal class PdfMade(val file: File? = null, val without: List<String> = emptyList(), val problem: Int? = null, val withheld: Boolean = false)

/** Makes the PDF of [plan] at [scale], in [dir]: each of [layers] that shows, read in its CRS one after the other, only what is on the sheet kept. */
internal suspend fun makePdf(graph: AppGraph, plan: PdfPlan, scale: Int, title: String, project: String, layers: List<JsonObject>, range: (StyleRange) -> String, rule: (StyleRule) -> String, more: (Int) -> String, dir: File = File(graph.root, Projects.EXPORTS)): PdfMade {
    val sheet = MapSheet(plan.sheet.landscape, scale, plan.sheet.centre)
    // A point just off the sheet still shows a little.
    val near = scale / 100.0
    val ground = sheet.ground.let { Box(it.minX - near, it.minY - near, it.maxX + near, it.maxY + near) }
    val without = ArrayList<String>()
    var withheld = false
    val printed = atZoom(layers, plan.zoom.toInt()).filter { (it["visible"] as? JsonPrimitive)?.contentOrNull != "false" }.mapNotNull { layer ->
        val name = (layer["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
        val read = graph.invoke(Workspace.FEATURES, buildJsonObject { put("layer", name); put("srs", plan.srs); put("filtered", true); put("leaving", true) })
        if (read !is Outcome.Done) {
            if ((read as? Outcome.Failed)?.code == Workspace.ONLINE_PROJECT) withheld = true else without.add(name)
            return@mapNotNull null
        }
        if ("stays" in read.output.jsonObject) withheld = true
        withContext(Dispatchers.Default) { printedLayer(layer, read.output.jsonObject, ground, plan.zoom, range, rule) { ensureActive() } }
    }
    if (printed.all { it.features.isEmpty() }) return PdfMade(without = without, problem = if (withheld) R.string.pdf_all_withheld else R.string.pdf_empty)
    val words = PrintWords(title.trim(), listOf(plan.srsName, LocalDate.now().toString()), printed.flatMap { it.legend }, more = more)
    val file = withContext(Dispatchers.IO) {
        try {
            writePdf(sheet, plan.north, words, printed.reversed(), dir, title.trim().ifEmpty { project }) { ensureActive() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
    return PdfMade(file, without, if (file == null) R.string.pdf_failed else null, withheld)
}

/** 1:10 000, as a scale is written. */
internal fun ratioText(scale: Int): String = "1:" + "%,d".format(Locale.ROOT, scale).replace(',', ' ')

/** The scales offered round [fits], the one that holds the whole view: a few bigger, whose sheet holds its middle, and a few smaller. */
internal fun scalesNear(fits: Int): List<Int> = MapSheet.SCALES.indexOf(fits).let { at -> MapSheet.SCALES.filterIndexed { i, _ -> abs(i - at) <= 4 } }

/**
 * What the map shows now as a PDF on A4: its title and its scale to choose,
 * what is not printed said. While it is made, it can be stopped.
 */
@Composable
internal fun PdfDialog(graph: AppGraph, project: String, mapView: MapView, layers: List<JsonObject>, onDismiss: () -> Unit, onMade: (PdfMade) -> Unit) {
    val rangeText = stringResource(R.string.style_range)
    val moreText = stringResource(R.string.pdf_more)
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf(project) }
    var plan by remember { mutableStateOf<PdfPlan?>(null) }
    var scale by remember { mutableStateOf(0) }
    var problem by remember { mutableStateOf<Int?>(null) }
    var making by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(Unit) {
        val map = mapView.awaitMap()
        val region = map.projection.visibleRegion
        val corners = listOfNotNull(region.farLeft, region.farRight, region.nearLeft, region.nearRight).map { it.longitude to it.latitude }
        if (corners.isEmpty()) {
            problem = R.string.pdf_outside
            return@LaunchedEffect
        }
        val (made, wrong) = planPdf(corners, map.cameraPosition.zoom, { crsName(graph, it) }) { at, to -> convertPosition(graph, at, to) }
        plan = made
        problem = wrong
        made?.let { scale = it.sheet.scale }
    }
    val ready = plan
    // What the legend calls the rules of styles by rules, in words only a screen has.
    val rules = layers.flatMap { styleOf(it, Color.Black).rules.orEmpty() }.distinct().map { it to ruleText(it) }.toMap()
    AppDialog(
        onDismissRequest = { if (making == null) onDismiss() },
        twoPane = true,
        title = { TitleWithHelp(stringResource(R.string.tool_pdf), Help.PDF) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (making != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        CircularProgressIndicator(Modifier.size(32.dp))
                        Text(stringResource(R.string.pdf_making))
                    }
                } else if (ready != null) {
                    OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.pdf_title)) }, singleLine = true)
                    val offered = scalesNear(ready.sheet.scale)
                    PickList(stringResource(R.string.pdf_scale), offered.map(::ratioText), ratioText(scale), required = true, empty = "") { text ->
                        offered.firstOrNull { ratioText(it) == text }?.let { scale = it }
                    }
                    Text(
                        if (scale < ready.sheet.scale) stringResource(R.string.pdf_middle, ratioText(ready.sheet.scale)) else stringResource(R.string.pdf_whole),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(stringResource(R.string.pdf_about), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                if (ready == null && problem == null) CircularProgressIndicator(Modifier.size(32.dp))
            }
        },
        confirmButton = {
            TextButton(
                enabled = ready != null && making == null,
                onClick = {
                    val chosen = ready ?: return@TextButton
                    problem = null
                    making = scope.launch {
                        try {
                            val made = makePdf(
                                graph, chosen, scale, title, project, layers,
                                range = { rangeText.format(boundText(it.from), boundText(it.to)) },
                                rule = { rules[it] ?: it.name ?: it.where }, more = { moreText.format(it) },
                            )
                            if (made.file != null) onMade(made) else problem = made.problem
                        } catch (e: OutOfMemoryError) {
                            problem = R.string.failure_out_of_memory
                        } finally {
                            making = null
                        }
                    }
                },
            ) { Text(stringResource(R.string.pdf_make)) }
        },
        dismissButton = { TextButton(onClick = { making?.cancel() ?: onDismiss() }) { Text(stringResource(R.string.cancel)) } },
    )
}
