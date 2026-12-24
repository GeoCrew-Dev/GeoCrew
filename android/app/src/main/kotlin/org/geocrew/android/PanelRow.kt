package org.geocrew.android

import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp

/**
 * A panel over the map in one row: an [icon], what it says ([words]), the [buttons] about that and the one that puts it
 * away ([close]). Beside the toolbar of a narrow phone, or with big letters, the words would be left a column of a few
 * letters: the buttons then go to a row of their own under them, and only [close] stays beside.
 */
@Composable
fun PanelRow(
    icon: @Composable () -> Unit,
    words: @Composable () -> Unit,
    buttons: @Composable () -> Unit,
    close: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Layout(
        contents = listOf(icon, words, { Row(verticalAlignment = Alignment.CenterVertically) { buttons() } }, close),
        modifier = modifier,
    ) { (iconPart, wordsPart, buttonsPart, closePart), constraints ->
        val free = Constraints(maxWidth = constraints.maxWidth)
        val i = iconPart.map { it.measure(free) }
        val b = buttonsPart.map { it.measure(free) }
        val c = closePart.map { it.measure(free) }
        val besideWords = i.sumOf { it.width } + c.sumOf { it.width }
        // All they want on one line, or a good few words of it.
        val wanted = minOf(wordsPart.maxOfOrNull { it.maxIntrinsicWidth(Constraints.Infinity) } ?: 0, ROOM_FOR_WORDS.roundToPx())
        val under = constraints.maxWidth - besideWords - b.sumOf { it.width } < wanted
        val room = (constraints.maxWidth - besideWords - if (under) 0 else b.sumOf { it.width }).coerceAtLeast(0)
        val w = wordsPart.map { it.measure(Constraints(minWidth = room, maxWidth = room)) }
        val height = (i + w + c + if (under) emptyList() else b).maxOf { it.height }
        val lower = if (under) b.maxOfOrNull { it.height } ?: 0 else 0
        layout(constraints.maxWidth, height + lower) {
            var x = 0
            for (part in i + w + (if (under) emptyList() else b) + c) {
                part.placeRelative(x, (height - part.height) / 2)
                x += part.width
            }
            if (under) {
                var left = constraints.maxWidth - b.sumOf { it.width }
                for (part in b) {
                    part.placeRelative(left, height)
                    left += part.width
                }
            }
        }
    }
}

// With letters of the usual size, as wide as "Distance 12.345 km".
private val ROOM_FOR_WORDS = 144.sp
