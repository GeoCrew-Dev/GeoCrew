package org.geocrew.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas as PictureCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.ProfileChart
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapView
import org.maplibre.android.style.sources.GeoJsonSource

/** A layer's profile (ADR 0017): its parts, each a chart of its own, and where its points lie on the map, by [ProfileChart.Point.index]. */
internal class LayerProfile(val sections: List<List<ProfileChart.Point>>, val places: List<Pair<Double, Double>?>)

/** The fields of a layer that a profile is drawn from, its chainages and its heights; null for a layer that is none (see [ProfileChart.fields]). */
internal fun profileFields(fields: List<FormField>): Pair<String, String>? = ProfileChart.fields(fields.map { it.name to (it.type in NUMBER_TYPES) })

/** The profile in [collection] (a layer as layer.features gives it); null when it holds none. */
internal fun profileOf(collection: JsonObject?): LayerProfile? {
    val (along, height) = profileFields(formFields(collection)) ?: return null
    val features = (collection?.get("features") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    val points = features.mapIndexedNotNull { i, f ->
        val values = f["properties"] as? JsonObject ?: return@mapIndexedNotNull null
        fun number(field: String) = (values[field] as? JsonPrimitive)?.doubleOrNull
        ProfileChart.Point(number(along) ?: return@mapIndexedNotNull null, number(height), i)
    }
    return LayerProfile(ProfileChart.sections(points), features.map(::coordinatesOf))
}

/** What a profile's chart says, as patterns the numbers go into. */
internal class ProfileWords(
    val metres: String, val noData: String, val start: String, val end: String, val highest: String, val lowest: String, val times: String,
    val along: String, val alongKilometres: String, val height: String, val at: String,
) {
    private fun number(x: Double, decimals: Int) = String.format(Locale.ROOT, "%.${decimals}f", x)
    private fun height(h: Double?) = h?.let { metres.format(number(it, 1)) } ?: noData

    /** Its ends, its highest and lowest heights and how many times larger they are drawn. */
    fun summary(section: List<ProfileChart.Point>, times: Double): String {
        val heights = section.mapNotNull { it.height }
        return listOf(
            start.format(height(section.first().height)), end.format(height(section.last().height)),
            highest.format(height(heights.maxOrNull())), lowest.format(height(heights.minOrNull())),
            this.times.format(plainNumber(Math.round(times * 10) / 10.0)),
        ).joinToString("  ")
    }

    /** What stands at [point]. */
    fun reading(point: ProfileChart.Point): String = at.format(metres.format(number(point.chainage, 1)), height(point.height))
}

@Composable
internal fun profileWords() = ProfileWords(
    metres = stringResource(R.string.files_metres),
    noData = stringResource(R.string.profile_no_data),
    start = stringResource(R.string.profile_start),
    end = stringResource(R.string.profile_end),
    highest = stringResource(R.string.profile_highest),
    lowest = stringResource(R.string.profile_lowest),
    times = stringResource(R.string.profile_times),
    along = stringResource(R.string.profile_along),
    alongKilometres = stringResource(R.string.profile_along_km),
    height = stringResource(R.string.profile_height),
    at = stringResource(R.string.profile_at),
)

/** The colours a chart is drawn in. */
internal class ProfileLook(val ink: Color, val faint: Color, val line: Color)

/** A chart laid out for its size: the texts, measured, and the [plot] in between, with [frame] saying where in it each place falls. */
internal class ProfileLayout(
    val section: List<ProfileChart.Point>,
    val frame: ProfileChart.Frame,
    val plot: Rect,
    val title: TextLayoutResult?,
    val summary: TextLayoutResult,
    val summaryTop: Float,
    val heightName: TextLayoutResult,
    val alongName: TextLayoutResult,
    val heights: List<Pair<Double, TextLayoutResult>>,
    val along: List<Pair<Double, TextLayoutResult>>,
    val measure: (String) -> TextLayoutResult,
) {
    fun place(p: ProfileChart.Point): Offset? = p.height?.let { Offset(plot.left + frame.x(p.chainage).toFloat(), plot.top + frame.y(it).toFloat()) }

    /** The point of the section nearest to [x] pixels from the chart's left. */
    fun at(x: Float): ProfileChart.Point? = section.getOrNull(ProfileChart.nearest(section, frame.start + (x - plot.left) / frame.across))
}

/** Lays out the chart of [section] in [size]; null when it has no heights or there is no room for it. */
internal fun layOut(
    section: List<ProfileChart.Point>, exaggeration: Double?, size: Size, density: Density, measurer: TextMeasurer, words: ProfileWords, title: String? = null,
): ProfileLayout? {
    if (section.isEmpty() || size.width <= 0 || size.height <= 0) return null
    val gap = with(density) { 6.dp.toPx() }
    val small = TextStyle(fontSize = 11.sp)
    val wide = Constraints(maxWidth = size.width.toInt())
    fun text(s: String, style: TextStyle = small) = measurer.measure(s, style, constraints = wide, density = density)
    val heading = title?.let { text(it, TextStyle(fontSize = 16.sp)) }
    // As long as any it may turn into, so that the plot stays where it is when the times change.
    val summaryTop = heading?.let { it.size.height + gap } ?: 0f
    val summaryHeight = text(words.summary(section, 100.0)).size.height
    val heightName = text(words.height)
    val top = summaryTop + summaryHeight + gap + heightName.size.height + gap
    val heights = section.mapNotNull { it.height }
    if (heights.isEmpty()) return null
    val left = listOf(heights.min(), heights.max()).maxOf { text(String.format(Locale.ROOT, "%.1f", it)).size.width } + gap
    val line = heightName.size.height
    val plot = Rect(left, top, size.width - gap, size.height - 2 * line - gap)
    val frame = ProfileChart.frame(section, plot.width.toDouble(), plot.height.toDouble(), exaggeration) ?: return null
    fun marks(from: Double, to: Double, room: Float, each: Float, scale: Double): List<Pair<Double, TextLayoutResult>> {
        val most = (room / each).toInt().coerceIn(2, 8)
        val decimals = ProfileChart.decimals(from, to, most)
        return ProfileChart.ticks(from, to, most).map { it * scale to text(String.format(Locale.ROOT, "%.${decimals}f", it)) }
    }
    val kilometres = frame.end - frame.start >= 10_000
    val unit = if (kilometres) 1000.0 else 1.0
    return ProfileLayout(
        section, frame, plot, heading,
        text(words.summary(section, frame.exaggeration)), summaryTop, heightName,
        text(if (kilometres) words.alongKilometres else words.along),
        marks(frame.base, frame.top, plot.height, 3f * line, 1.0),
        marks(frame.start / unit, frame.end / unit, (frame.end - frame.start).times(frame.across).toFloat(), 5f * line, unit),
    ) { text(it) }
}

/** Draws the chart [layout] in the colours of [look], with what stands at [finger], where the user holds a finger, in place of its summary. */
internal fun DrawScope.drawProfile(layout: ProfileLayout, look: ProfileLook, reading: Pair<ProfileChart.Point, String>? = null) {
    val plot = layout.plot
    val frame = layout.frame
    val gap = 6.dp.toPx()
    val hair = 1.dp.toPx()
    layout.title?.let { drawText(it, look.ink) }
    drawText(reading?.let { layout.measure(it.second) } ?: layout.summary, look.ink, Offset(0f, layout.summaryTop))
    drawText(layout.heightName, look.ink, Offset(0f, plot.top - gap - layout.heightName.size.height))
    for ((h, text) in layout.heights) {
        val y = plot.top + frame.y(h).toFloat()
        drawLine(look.faint, Offset(plot.left, y), Offset(plot.right, y), hair)
        drawText(text, look.ink, Offset(plot.left - gap - text.size.width, y - text.size.height / 2f))
    }
    for ((d, text) in layout.along) {
        val x = plot.left + frame.x(d).toFloat()
        drawLine(look.faint, Offset(x, plot.top), Offset(x, plot.bottom), hair)
        drawText(text, look.ink, Offset((x - text.size.width / 2f).coerceIn(0f, maxOf(0f, size.width - text.size.width)), plot.bottom + gap / 2))
    }
    drawText(layout.alongName, look.ink, Offset(plot.right - layout.alongName.size.width, plot.bottom + gap / 2 + layout.alongName.size.height))
    drawLine(look.ink, plot.topLeft, plot.bottomLeft, hair)
    drawLine(look.ink, plot.bottomLeft, plot.bottomRight, hair)

    val stroke = 2.dp.toPx()
    for (piece in ProfileChart.pieces(layout.section)) {
        val places = ProfileChart.thin(piece, frame.across).mapNotNull(layout::place)
        if (places.size == 1) {
            drawCircle(look.line, stroke * 1.5f, places.single())
            continue
        }
        val line = Path().apply {
            moveTo(places.first().x, places.first().y)
            for (p in places.drop(1)) lineTo(p.x, p.y)
        }
        val under = Path().apply {
            addPath(line)
            lineTo(places.last().x, plot.bottom)
            lineTo(places.first().x, plot.bottom)
            close()
        }
        drawPath(under, look.line.copy(alpha = 0.15f))
        drawPath(line, look.line, style = Stroke(stroke))
    }
    // The highest and the lowest, each with its height where it stands.
    val withHeight = layout.section.filter { it.height != null }
    val highest = withHeight.maxBy { it.height!! }
    val lowest = withHeight.minBy { it.height!! }
    for ((p, above) in listOf(highest to true, lowest to false).distinctBy { it.first }) {
        val at = layout.place(p) ?: continue
        drawCircle(look.line, stroke * 2, at)
        val text = layout.measure(String.format(Locale.ROOT, "%.1f", p.height))
        val y = if (above) at.y - gap - text.size.height else at.y + gap
        val x = (at.x - text.size.width / 2f).coerceIn(plot.left, maxOf(plot.left, plot.right - text.size.width))
        drawText(text, look.ink, Offset(x, y.coerceIn(plot.top, maxOf(plot.top, plot.bottom - text.size.height))))
    }
    reading?.let { (p, _) ->
        val x = plot.left + frame.x(p.chainage).toFloat()
        drawLine(look.ink, Offset(x, plot.top), Offset(x, plot.bottom), hair)
        layout.place(p)?.let { drawCircle(look.ink, stroke * 2.5f, it) }
    }
}

// The picture that is saved: its size in pixels, and how many make a dp.
private const val PICTURE_WIDTH = 1800
private const val PICTURE_HEIGHT = 1000
private const val PICTURE_DENSITY = 2.5f

/** The chart of [section] as a picture of its own under [title], dark on white whatever the app's colours; null when it cannot be drawn. */
internal fun profilePicture(section: List<ProfileChart.Point>, exaggeration: Double?, measurer: TextMeasurer, words: ProfileWords, title: String): ImageBitmap? {
    val density = Density(PICTURE_DENSITY)
    val margin = 40f
    val inner = Size(PICTURE_WIDTH - 2 * margin, PICTURE_HEIGHT - 2 * margin)
    val layout = layOut(section, exaggeration, inner, density, measurer, words, title) ?: return null
    val image = ImageBitmap(PICTURE_WIDTH, PICTURE_HEIGHT)
    val canvas = PictureCanvas(image)
    CanvasDrawScope().draw(density, LayoutDirection.Ltr, canvas, Size(PICTURE_WIDTH.toFloat(), PICTURE_HEIGHT.toFloat())) { drawRect(Color.White) }
    canvas.translate(margin, margin)
    CanvasDrawScope().draw(density, LayoutDirection.Ltr, canvas, inner) {
        drawProfile(layout, ProfileLook(Color.Black, Color(0xffd0d0d0), Color(0xff8d4b00)))
    }
    return image
}

/**
 * The profile that layer [layer] holds ([collection], in longitude and
 * latitude), drawn over the lower part of the map, or its right side in
 * landscape: one part of it at a time, with heights drawn larger as picked.
 * While a finger is held on the chart it says what stands there, and the
 * same place is marked on the map. With [folder] the chart can be saved there
 * as a picture; [onSaved] gets the file, null when it could not be written.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProfilePanel(mapView: MapView, layer: String, collection: JsonObject?, folder: File?, onSaved: (File?) -> Unit, onDismiss: () -> Unit) {
    BackHandler(onBack = onDismiss)
    val scope = rememberCoroutineScope()
    val measurer = rememberTextMeasurer()
    val words = profileWords()
    val profile = remember(collection) { profileOf(collection) }
    var part by remember(layer) { mutableIntStateOf(0) }
    var times by remember(layer) { mutableStateOf<Double?>(null) }
    var finger by remember(layer, part) { mutableStateOf<ProfileChart.Point?>(null) }
    val section = profile?.sections?.let { it.getOrNull(part) ?: it.firstOrNull() }.orEmpty()

    // The same place on the map as under the finger.
    LaunchedEffect(finger) {
        val at = finger?.let { profile?.places?.getOrNull(it.index) }
        mapView.awaitMap().style?.getSourceAs<GeoJsonSource>(PROFILE_MARK)?.setGeoJson(profileMark(at))
    }
    DisposableEffect(mapView) {
        onDispose { mapView.getMapAsync { it.style?.getSourceAs<GeoJsonSource>(PROFILE_MARK)?.setGeoJson(profileMark(null)) } }
    }

    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        val wide = maxWidth > maxHeight
        val whole = IntSize(constraints.maxWidth, constraints.maxHeight)
        var panel by remember { mutableStateOf(IntSize.Zero) }
        val clear = with(LocalDensity.current) { 48.dp.roundToPx() }
        // The part shown stands clear of the panel, where its places can be seen marked.
        LaunchedEffect(layer, part, wide, panel != IntSize.Zero) {
            if (panel == IntSize.Zero) return@LaunchedEffect
            val places = section.mapNotNull { profile?.places?.getOrNull(it.index) }
            if (places.isEmpty()) return@LaunchedEffect
            val (west, east) = places.minOf { it.first } to places.maxOf { it.first }
            val (south, north) = places.minOf { it.second } to places.maxOf { it.second }
            // Not where there is no room left for the map, as on a small window.
            val right = if (wide) panel.width else 0
            val bottom = if (wide) 0 else panel.height
            if (north - south + east - west < 1e-6 || right + 2 * clear >= whole.width || bottom + 2 * clear >= whole.height) return@LaunchedEffect
            mapView.awaitMap().animateCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(north, east, south, west), clear, clear, right + clear, bottom + clear))
        }
        Surface(
            Modifier.align(if (wide) Alignment.CenterEnd else Alignment.BottomCenter)
                .then(if (wide) Modifier.fillMaxHeight().fillMaxWidth(0.55f) else Modifier.widthIn(max = 640.dp).fillMaxWidth())
                .onSizeChanged { panel = it },
            shape = if (wide) RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp) else RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            shadowElevation = 6.dp,
        ) {
            Column(Modifier.padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(layer, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (folder != null) {
                        IconButton(
                            enabled = section.any { it.height != null },
                            onClick = {
                                val picture = profilePicture(section, times, measurer, words, layer)?.asAndroidBitmap()
                                scope.launch {
                                    onSaved(picture?.let { withContext(Dispatchers.IO) { runCatching { writePicture(it, folder, layer) }.getOrNull() } })
                                }
                            },
                        ) { Icon(Icons.Rounded.Image, stringResource(R.string.profile_save)) }
                    }
                    HelpButton(Help.PROFILE)
                    IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) }
                }
                val parts = profile?.sections.orEmpty()
                if (parts.size > 1) {
                    val names = parts.mapIndexed { i, s -> stringResource(R.string.profile_part_name, i + 1, Math.round(s.last().chainage - s.first().chainage)) }
                    PickList(stringResource(R.string.profile_part), names, names[part.coerceIn(names.indices)], required = true, empty = "") { part = names.indexOf(it) }
                }
                if (section.none { it.height != null }) {
                    Text(stringResource(R.string.profile_empty), Modifier.padding(vertical = 16.dp))
                } else {
                    val room = if (wide) Modifier.weight(1f) else Modifier.height(240.dp)
                    BoxWithConstraints(room.fillMaxWidth()) {
                        val density = LocalDensity.current
                        val size = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
                        val layout = remember(section, times, size, density, words.summary(section, 1.0)) { layOut(section, times, size, density, measurer, words) } ?: return@BoxWithConstraints
                        val look = ProfileLook(MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.colorScheme.primary)
                        val said = words.summary(section, layout.frame.exaggeration)
                        Canvas(
                            Modifier.fillMaxSize().semantics { contentDescription = said }.pointerInput(layout) {
                                awaitEachGesture {
                                    val down = awaitFirstDown()
                                    try {
                                        finger = layout.at(down.position.x)
                                        down.consume()
                                        while (true) {
                                            val held = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                                            if (held == null || !held.pressed) break
                                            finger = layout.at(held.position.x)
                                            held.consume()
                                        }
                                    } finally {
                                        finger = null
                                    }
                                }
                            },
                        ) { drawProfile(layout, look, finger?.let { it to words.reading(it) }) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.profile_exaggeration), Modifier.padding(end = 8.dp), style = MaterialTheme.typography.labelLarge)
                        Box(Modifier.weight(1f)) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(selected = times == null, onClick = { times = null }, label = { Text(stringResource(R.string.profile_auto)) })
                                for (n in ProfileChart.EXAGGERATIONS) {
                                    FilterChip(selected = times == n.toDouble(), onClick = { times = n.toDouble() }, label = { Text(stringResource(R.string.profile_times_option, n)) })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The mark on the map at [place] (longitude and latitude), as GeoJSON; none for null. */
internal fun profileMark(place: Pair<Double, Double>?): String = buildJsonObject {
    put("type", "FeatureCollection")
    putJsonArray("features") {
        if (place != null) {
            add(
                buildJsonObject {
                    put("type", "Feature")
                    putJsonObject("geometry") {
                        put("type", "Point")
                        putJsonArray("coordinates") { add(place.first); add(place.second) }
                    }
                    putJsonObject("properties") {}
                },
            )
        }
    }
}.toString()
