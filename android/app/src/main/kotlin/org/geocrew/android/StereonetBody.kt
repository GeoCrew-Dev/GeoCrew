package org.geocrew.android

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.geocrew.core.geology.AngleFields
import org.geocrew.core.geology.NetData
import org.geocrew.core.geology.NetDrawn
import org.geocrew.core.geology.NetGroup
import org.geocrew.core.geology.NetOptions
import org.geocrew.core.geology.NetWords
import org.geocrew.core.geology.Reading
import org.geocrew.core.geology.Readings
import org.geocrew.core.geology.Stereonet
import org.geocrew.core.geology.StereonetFigure
import org.geocrew.core.project.Attitudes
import org.geocrew.core.project.Planes

/** What a stereonet's page and its notes say, as patterns the numbers go into. */
internal class NetTexts(
    val net: Map<Stereonet.Net, String>, val counts: String, val plane: String, val level: String, val line: String, val meanPlane: String, val meanLine: String,
    val spread: String, val axis: String, val noAxisFew: String, val noAxisLimb: String, val group: String, val rest: String, val density: Map<Stereonet.Density, String>, val scattered: String, val few: String,
) {
    /** A direction to a tenth of a degree, whole ones without: 118.3, 45; never 360. */
    private fun degrees(v: Double): String = (Math.round(v * 10) / 10.0).let { if (it % 1.0 == 0.0) String.format(Locale.ROOT, "%.0f", it) else String.format(Locale.ROOT, "%.1f", it) }
    private fun direction(v: Double): String = degrees((Math.round(v * 10) / 10.0) % 360)

    fun of(p: Planes.Plane): String = p.dipDirection?.let { plane.format(direction(it), degrees(p.dip)) } ?: level

    fun of(l: Planes.Line): String = line.format(direction(l.trend), degrees(l.plunge))

    fun of(r: Reading): String = r.plane?.let(::of) ?: of(r.line!!)

    // How a mean is spread; nothing for planes all alike.
    private fun spread(m: Planes.Mean): String {
        val k = m.k ?: return ""
        val cone = m.alpha95 ?: return ""
        return spread.format(String.format(Locale.ROOT, "%.1f", k), String.format(Locale.ROOT, "%.1f", cone))
    }

    private fun named(g: NetGroup, grouped: Boolean, text: String) = if (grouped) group.format(g.name ?: rest, text) else text

    /** What goes under the figure: the net and how many directions it holds, then what each group comes to of what is shown. */
    fun notes(data: NetData, options: NetOptions): List<String> {
        val items = data.readings.items
        val grouped = data.groups.size > 1 || data.groups.any { it.name != null }
        return buildList {
            add(net.getValue(options.net) + counts.format(items.count { it.plane != null }, items.count { it.line != null }))
            if (options.density != null && items.size < 20) add(few)
            for (g in data.groups) {
                if (options.means) {
                    g.meanPlane?.takeIf { g.planes.size > 1 }?.let {
                        add(named(g, grouped, meanPlane.format(of(it.plane)) + spread(it)))
                        // Of two limbs or more together the mean is a plane none of them has.
                        if (g.planes.size > 2 && (it.k ?: Double.MAX_VALUE) < 5) add(named(g, grouped, scattered))
                    }
                    val m = g.meanLine
                    val l = g.line
                    if (m != null && l != null && g.lines.size > 1) add(named(g, grouped, meanLine.format(of(l)) + spread(m)))
                }
                if (options.axes && g.planes.isNotEmpty()) {
                    val (found, why) = g.axis
                    add(named(g, grouped, if (found != null) axis.format(of(found)) else if (why == Planes.NoAxis.TOO_FEW) noAxisFew else noAxisLimb))
                }
            }
        }
    }
}

@Composable
internal fun netTexts() = NetTexts(
    net = mapOf(Stereonet.Net.EQUAL_AREA to stringResource(R.string.geo_net_area_note), Stereonet.Net.EQUAL_ANGLE to stringResource(R.string.geo_net_angle_note)),
    counts = stringResource(R.string.geo_net_counts),
    plane = stringResource(R.string.geo_plane),
    level = stringResource(R.string.geo_level),
    line = stringResource(R.string.geo_line),
    meanPlane = stringResource(R.string.geo_mean_plane),
    meanLine = stringResource(R.string.geo_mean_line),
    spread = stringResource(R.string.geo_spread),
    axis = stringResource(R.string.geo_axis_is),
    noAxisFew = stringResource(R.string.geo_no_axis_few),
    noAxisLimb = stringResource(R.string.geo_no_axis_limb),
    group = stringResource(R.string.geo_group),
    rest = stringResource(R.string.geo_rest),
    density = mapOf(Stereonet.Density.PERCENT to stringResource(R.string.geo_levels_percent), Stereonet.Density.KAMB to stringResource(R.string.geo_levels_kamb)),
    scattered = stringResource(R.string.geo_mean_scattered),
    few = stringResource(R.string.geo_density_few),
)

/** The stereonet of [layer] (ADR 0027): its planes and lines, by the fields that are plainly theirs or those picked, as the options say. */
@Composable
internal fun StereonetBody(layer: ChartLayer, output: ChartOutput, source: @Composable () -> Unit, onFeature: (Long) -> Unit) {
    val plain = remember(layer.name) { attitudeFields(layer.fields) }
    val plainLine = remember(layer.name) { lineationFields(layer.fields) }
    var direction by rememberSaveable(layer.name) { mutableStateOf(plain?.dipDirection?.name.orEmpty()) }
    var angle by rememberSaveable(layer.name) { mutableStateOf(plain?.dip?.name.orEmpty()) }
    var strike by rememberSaveable(layer.name) { mutableStateOf(false) }
    var trend by rememberSaveable(layer.name) { mutableStateOf(plainLine?.trend?.name.orEmpty()) }
    var plunge by rememberSaveable(layer.name) { mutableStateOf(plainLine?.plunge?.name.orEmpty()) }
    var by by rememberSaveable(layer.name) { mutableStateOf("") }
    var net by rememberSaveable { mutableStateOf(Stereonet.Net.EQUAL_AREA) }
    var poles by rememberSaveable { mutableStateOf(true) }
    var circles by rememberSaveable { mutableStateOf(false) }
    var means by rememberSaveable { mutableStateOf(false) }
    var axes by rememberSaveable { mutableStateOf(false) }
    var grid by rememberSaveable { mutableStateOf(false) }
    var density by rememberSaveable { mutableStateOf<Stereonet.Density?>(null) }

    val planes = if (direction.isNotEmpty() && angle.isNotEmpty()) AngleFields(direction, angle, strike) else null
    val lines = if (trend.isNotEmpty() && plunge.isNotEmpty()) AngleFields(trend, plunge) else null
    val options = NetOptions(net, poles, circles, density, means, axes, grid)
    val texts = netTexts()
    val words = NetWords(
        stringResource(R.string.geo_north), stringResource(R.string.geo_east), stringResource(R.string.geo_south), stringResource(R.string.geo_west),
        texts.rest, density?.let(texts.density::getValue).orEmpty(),
    )
    var data by remember(layer) { mutableStateOf<NetData?>(null) }
    var drawn by remember(layer) { mutableStateOf<NetDrawn?>(null) }
    var working by remember { mutableStateOf(false) }
    var picked by remember(layer) { mutableStateOf<List<Long>>(emptyList()) }

    LaunchedEffect(layer, planes?.direction, planes?.angle, planes?.strike, lines?.direction, lines?.angle, by, options) {
        output.pages = null
        working = true
        val read = withContext(Dispatchers.Default) { NetData(Readings.of(layer.features, planes, lines, by.ifEmpty { null }), by.isNotEmpty()) }
        val figure = if (read.readings.items.isEmpty()) null else withContext(Dispatchers.Default) { StereonetFigure.of(read, options, words, textWidth()) { ensureActive() } }
        data = read
        drawn = figure
        working = false
        if (figure != null) output.pages = { listOf(StereonetFigure.of(read, options, words, textWidth(), layer.name, texts.notes(read, options)).figure) }
    }

    val shown = data
    val notes = shown?.takeIf { it.readings.items.isNotEmpty() }?.let { texts.notes(it, options) }.orEmpty()
    ChartLayout(
        source,
        ratio = drawn?.figure?.let { it.width / it.height } ?: 1.0,
        figure = { modifier ->
            if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
            drawn?.let { d -> FigureView(d.figure, notes.joinToString("\n"), picked.toSet(), { picked = it }, modifier) }
        },
        results = {
            if (picked.isNotEmpty() && shown != null) {
                val at = remember(picked, shown) { shown.readings.items.filter { it.id in picked.toSet() }.map { Tapped(it.id, layer.nameOf(it.id), texts.of(it)) } }
                TappedCard(at, onFeature)
            }
            when {
                shown == null -> Unit
                planes == null && lines == null -> Text(stringResource(R.string.geo_net_no_fields), color = MaterialTheme.colorScheme.error)
                shown.readings.items.isEmpty() && layer.features.isEmpty() -> Text(stringResource(R.string.no_features))
                shown.readings.items.isEmpty() -> Text(stringResource(R.string.geo_net_nothing), color = MaterialTheme.colorScheme.error)
                else -> for (note in notes) Text(note, style = MaterialTheme.typography.bodyMedium)
            }
            shown?.readings?.takeIf { planes != null || lines != null }?.let { r ->
                if (r.blank > 0) Text(pluralStringResource(R.plurals.geo_net_blank, r.blank, r.blank), style = MaterialTheme.typography.bodySmall)
                if (r.wrong > 0) Text(pluralStringResource(R.plurals.geo_net_wrong, r.wrong, r.wrong), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        },
        options = {
            Choices(
                stringResource(R.string.geo_draw),
                listOf(
                    Triple(stringResource(R.string.geo_poles), poles) { poles = !poles },
                    Triple(stringResource(R.string.geo_circles), circles) { circles = !circles },
                    Triple(stringResource(R.string.geo_means), means) { means = !means },
                    Triple(stringResource(R.string.geo_axes), axes) { axes = !axes },
                    Triple(stringResource(R.string.geo_grid), grid) { grid = !grid },
                ),
            )
            Choices(
                stringResource(R.string.geo_density),
                listOf(
                    Triple(stringResource(R.string.geo_density_none), density == null) { density = null },
                    Triple(stringResource(R.string.geo_density_percent), density == Stereonet.Density.PERCENT) { density = Stereonet.Density.PERCENT },
                    Triple(stringResource(R.string.geo_density_kamb), density == Stereonet.Density.KAMB) { density = Stereonet.Density.KAMB },
                ),
            )
            Choices(
                stringResource(R.string.geo_net),
                listOf(
                    Triple(stringResource(R.string.geo_net_area), net == Stereonet.Net.EQUAL_AREA) { net = Stereonet.Net.EQUAL_AREA },
                    Triple(stringResource(R.string.geo_net_angle), net == Stereonet.Net.EQUAL_ANGLE) { net = Stereonet.Net.EQUAL_ANGLE },
                ),
            )
            val none = stringResource(R.string.geo_no_colour)
            PickList(stringResource(R.string.geo_colour_by), layer.fields.map { it.name }, by, required = false, empty = stringResource(R.string.geo_no_fields), none = none) { by = it }
            Text(stringResource(R.string.geo_net_fields), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            val noNumbers = stringResource(R.string.geo_no_numbers)
            PickList(stringResource(if (strike) R.string.geo_field_strike else R.string.clino_dip_direction), layer.numbers, direction, required = false, empty = noNumbers) {
                direction = it
                // As its name says: a strike taken for a dip direction would be 90° off.
                strike = Attitudes.isStrike(it)
            }
            Row(Modifier.fillMaxWidth().toggleable(strike, role = Role.Switch) { strike = it }, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.geo_is_strike), Modifier.weight(1f))
                Switch(strike, onCheckedChange = null)
            }
            PickList(stringResource(R.string.clino_dip), layer.numbers, angle, required = false, empty = noNumbers) { angle = it }
            PickList(stringResource(R.string.clino_trend), layer.numbers, trend, required = false, empty = noNumbers) { trend = it }
            PickList(stringResource(R.string.clino_plunge), layer.numbers, plunge, required = false, empty = noNumbers) { plunge = it }
        },
    )
}
