package org.geocrew.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.geocrew.core.geology.Bearings
import org.geocrew.core.geology.Figure
import org.geocrew.core.geology.Rose
import org.geocrew.core.geology.RoseFigure
import org.geocrew.core.geology.RoseWords
import org.geocrew.core.project.Attitudes

/** What a rose diagram counts: the strikes or the dip directions of planes, the numbers of a field of directions, or the bearings of lines as drawn. */
internal enum class RoseOf(val label: Int) { STRIKE(R.string.geo_rose_strike), DIP(R.string.geo_rose_dip), FIELD(R.string.geo_rose_field), LINES(R.string.geo_rose_lines) }

/** What goes under a rose diagram, as patterns the numbers go into. */
internal class RoseTexts(
    private val counted: String, private val metres: String, private val each: String, private val meanAxis: String, private val meanWay: String,
    private val strength: String, private val even: String, private val petal: String,
) {
    private fun number(v: Double, decimals: Int = 1) = String.format(Locale.ROOT, "%.${decimals}f", v)
    private fun direction(v: Double, whole: Int) = number((Math.round(v * 10) / 10.0) % whole)

    fun notes(rose: Rose, bearings: Bearings, of: String): List<String> = buildList {
        val many = if (rose.byLength) metres.format(number(bearings.items.sumOf { it.metres } / 1000, 2)) else ""
        add(counted.format(of, rose.count) + many + each.format(rose.width))
        val mean = rose.mean
        if (mean != null) {
            add((if (rose.axial) meanAxis.format(direction(mean, 180), direction(mean + 180, 360)) else meanWay.format(direction(mean, 360))) + strength.format(number(rose.strength, 2)))
        }
        // Rayleigh's test at the usual 5%.
        rose.chance?.takeIf { rose.count > 1 && it > 0.05 }?.let { add(even.format(number(it, 2))) }
    }

    /** What the petal of class [k] stands for. */
    fun petal(rose: Rose, k: Int): String = petal.format(k * rose.width, (k + 1) * rose.width, number(rose.share(k)))
}

@Composable
internal fun roseTexts() = RoseTexts(
    counted = stringResource(R.string.geo_rose_counted),
    metres = stringResource(R.string.geo_rose_metres),
    each = stringResource(R.string.geo_rose_each),
    meanAxis = stringResource(R.string.geo_rose_mean_axis),
    meanWay = stringResource(R.string.geo_rose_mean_way),
    strength = stringResource(R.string.geo_rose_strength),
    even = stringResource(R.string.geo_rose_even),
    petal = stringResource(R.string.geo_rose_petal),
)

/** The rose diagram of [layer] (ADR 0027). A tap on a petal says what it holds, and [onMarked] marks those features on the map. */
@Composable
internal fun RoseBody(layer: ChartLayer, output: ChartOutput, source: @Composable () -> Unit, onMarked: (Set<Long>) -> Unit) {
    val lined = layer.geometry.orEmpty().let { "LINE" in it || it == "GEOMETRY" }
    val plain = remember(layer.name) { attitudeFields(layer.fields) }
    // What it is of is plain only with a dip direction, or lines and no numbers of directions; else it is asked.
    var of by rememberSaveable(layer.name) { mutableStateOf(if (plain != null) RoseOf.STRIKE else if (lined) RoseOf.LINES else null) }
    var dipDirection by rememberSaveable(layer.name) { mutableStateOf(plain?.dipDirection?.name ?: layer.numbers.firstOrNull { it.trim().lowercase() in Attitudes.DIP_DIRECTION_NAMES } ?: layer.numbers.firstOrNull { it.trim().lowercase() in Attitudes.STRIKE_NAMES }.orEmpty()) }
    // Whether that field holds strikes: as its name says when it is picked, or as the user says. Taken for the other, every direction would be 90° off.
    var strikes by rememberSaveable(layer.name) { mutableStateOf(Attitudes.isStrike(dipDirection)) }
    var field by rememberSaveable(layer.name) { mutableStateOf("") }
    var axial by rememberSaveable { mutableStateOf(true) }
    var byLength by rememberSaveable { mutableStateOf(true) }
    var classes by rememberSaveable { mutableStateOf(10) }

    val texts = roseTexts()
    // Also from which field, and what that was taken to hold.
    val ofText = of?.let { o ->
        stringResource(o.label) + if ((o == RoseOf.STRIKE || o == RoseOf.DIP) && dipDirection.isNotEmpty()) stringResource(if (strikes) R.string.geo_rose_from_strikes else R.string.geo_rose_from_dips, dipDirection) else ""
    }.orEmpty()
    val words = RoseWords(stringResource(R.string.geo_north), stringResource(R.string.geo_east), stringResource(R.string.geo_south), stringResource(R.string.geo_west))
    var read by remember(layer) { mutableStateOf<Bearings?>(null) }
    var drawn by remember(layer) { mutableStateOf<Pair<Rose, Figure>?>(null) }
    var working by remember { mutableStateOf(false) }
    var petal by remember(layer) { mutableStateOf<Int?>(null) }

    val used = if (of == RoseOf.FIELD) field else if (of == RoseOf.STRIKE || of == RoseOf.DIP) dipDirection else ""
    val ready = of == RoseOf.LINES || used.isNotEmpty()
    // A strike has two ends, a dip direction one; the others as the user says.
    val two = when (of) { RoseOf.STRIKE -> true; RoseOf.DIP -> false; else -> axial }
    LaunchedEffect(layer, of, used, strikes, two, byLength, classes) {
        output.pages = null
        petal = null
        if (!ready) {
            read = null
            drawn = null
            return@LaunchedEffect
        }
        working = true
        val bearings = withContext(Dispatchers.Default) {
            when (of) {
                RoseOf.LINES -> Bearings.ofLines(layer.features) { ensureActive() }
                RoseOf.STRIKE -> Bearings.ofField(layer.features, used, turned = if (strikes) 0.0 else 90.0, dip = plain?.dip?.name)
                RoseOf.DIP -> Bearings.ofField(layer.features, used, turned = if (strikes) 90.0 else 0.0, dip = plain?.dip?.name)
                else -> Bearings.ofField(layer.features, used)
            }
        }
        val rose = Rose(bearings.items, classes, two, of == RoseOf.LINES && byLength)
        val figure = if (bearings.items.isEmpty()) null else withContext(Dispatchers.Default) { rose to RoseFigure.of(rose, words, textWidth()) }
        read = bearings
        drawn = figure
        working = false
        if (figure != null) output.pages = { listOf(RoseFigure.of(rose, words, textWidth(), title = layer.name, notes = texts.notes(rose, bearings, ofText))) }
    }

    val notes = read?.let { r -> drawn?.let { (rose, _) -> texts.notes(rose, r, ofText) } }.orEmpty()
    ChartLayout(
        source,
        ratio = drawn?.second?.let { it.width / it.height } ?: 1.0,
        figure = { modifier ->
            if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
            drawn?.let { (_, figure) -> FigureView(figure, notes.joinToString("\n"), emptySet(), {}, modifier, patch = petal, onPatch = { petal = it }) }
        },
        results = {
            drawn?.let { (rose, _) -> petal?.let { k -> PatchCard(texts.petal(rose, k), rose.ids[k], onMarked) } }
            val r = read
            when {
                of == null -> Text(stringResource(R.string.geo_rose_pick), color = MaterialTheme.colorScheme.onSurfaceVariant)
                !ready -> Text(stringResource(R.string.geo_rose_pick_field), color = MaterialTheme.colorScheme.error)
                r == null -> Unit
                r.items.isEmpty() -> Text(stringResource(if (of == RoseOf.LINES) R.string.geo_rose_no_lines else R.string.geo_rose_nothing), color = MaterialTheme.colorScheme.error)
                else -> for (note in notes) Text(note, style = MaterialTheme.typography.bodyMedium)
            }
            if (r != null && ready) {
                if (r.blank > 0) Text(pluralStringResource(R.plurals.geo_left_blank, r.blank, r.blank), style = MaterialTheme.typography.bodySmall)
                if (r.level > 0) Text(pluralStringResource(R.plurals.geo_rose_level, r.level, r.level), style = MaterialTheme.typography.bodySmall)
                if (r.wrong > 0) Text(pluralStringResource(R.plurals.geo_rose_wrong, r.wrong, r.wrong), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        },
        options = {
            Choices(stringResource(R.string.geo_rose_of), RoseOf.entries.filter { it != RoseOf.LINES || lined }.map { o -> Triple(stringResource(o.label), of == o) { of = o } })
            val noNumbers = stringResource(R.string.geo_no_numbers)
            if (of == RoseOf.STRIKE || of == RoseOf.DIP) {
                PickList(stringResource(R.string.geo_rose_dip_field), layer.numbers, dipDirection, required = true, empty = noNumbers) {
                    dipDirection = it
                    strikes = Attitudes.isStrike(it)
                }
                Row(Modifier.fillMaxWidth().toggleable(strikes, role = Role.Switch) { strikes = it }, verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.geo_is_strike), Modifier.weight(1f))
                    Switch(strikes, onCheckedChange = null)
                }
            }
            if (of == RoseOf.FIELD) PickList(stringResource(R.string.geo_rose_direction_field), layer.numbers, field, required = true, empty = noNumbers) { field = it }
            if (of == RoseOf.FIELD || of == RoseOf.LINES) {
                Choices(
                    stringResource(R.string.geo_rose_ends),
                    listOf(Triple(stringResource(R.string.geo_rose_two), axial) { axial = true }, Triple(stringResource(R.string.geo_rose_one), !axial) { axial = false }),
                )
            }
            if (of == RoseOf.LINES) {
                Choices(
                    stringResource(R.string.geo_rose_by),
                    listOf(Triple(stringResource(R.string.geo_rose_by_length), byLength) { byLength = true }, Triple(stringResource(R.string.geo_rose_by_count), !byLength) { byLength = false }),
                )
            }
            Choices(stringResource(R.string.geo_rose_classes), listOf(5, 10, 15).map { w -> Triple("$w°", classes == w) { classes = w } })
        },
    )
}

/** What a petal or a bar holds, with a button that marks its features on the map. */
@Composable
internal fun PatchCard(text: String, ids: Set<Long>, onMarked: (Set<Long>) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(text, style = MaterialTheme.typography.bodyLarge)
            Button(onClick = { onMarked(ids) }) { Text(pluralStringResource(R.plurals.geo_mark_on_map, ids.size, ids.size)) }
        }
    }
}
